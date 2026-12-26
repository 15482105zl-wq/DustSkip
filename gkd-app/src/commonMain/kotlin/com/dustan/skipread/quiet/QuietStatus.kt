package com.dustan.skipread.quiet

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import li.gkd.app.logging.LogUtils

enum class QuietStatus {
    SILENCED,
    PARTIAL,
    NOT_SILENCED,
    UNKNOWN,
}

/**
 * One-glance status, derived from the real state read back from the
 * system. Three things count: networking denied, every requested
 * target permission off, and the process not running.
 */
fun quietStatus(state: PackageState?): QuietStatus {
    if (state == null) return QuietStatus.UNKNOWN

    val networking: Boolean? = when (state.networking) {
        NetworkingState.DENY -> true
        NetworkingState.ALLOW -> false
        NetworkingState.UNKNOWN -> null
    }
    val requested = state.permissions.filter { it.requested }
    val permissionsOff: Boolean? = when {
        requested.any { it.granted == true } -> false
        requested.any { it.granted == null } -> null
        else -> true
    }
    val stopped: Boolean? = state.runningPids?.let { it.isEmpty() }

    val criteria = listOf(networking, permissionsOff, stopped)
    val trueCount = criteria.count { it == true }
    val falseCount = criteria.count { it == false }
    return when {
        trueCount == criteria.size -> QuietStatus.SILENCED
        trueCount > 0 -> QuietStatus.PARTIAL
        falseCount == criteria.size -> QuietStatus.NOT_SILENCED
        else -> QuietStatus.UNKNOWN
    }
}

/**
 * Parses the target config file (assets/carrier_quiet_targets.json)
 * with kotlinx.serialization, ignoring unknown keys. Duplicate
 * packages keep the first entry, so the same package shows once.
 * Entries outside the validator allow-list are dropped, unknown
 * group values fall back to carrier, and an entry missing its
 * package or note is skipped. A config that does not parse at all
 * is logged and yields an empty list, never a guessed package.
 */
object QuietConfig {
    @Serializable
    private data class Entry(
        val `package`: String? = null,
        val note: String? = null,
        val unverified: Boolean = false,
        val group: String? = null,
    )

    @Serializable
    private data class ConfigFile(
        val targets: List<Entry> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): List<QuietTarget> {
        val entries = try {
            json.decodeFromString<ConfigFile>(text).targets
        } catch (error: Exception) {
            // Never silently turn a broken config into "no
            // components": log it so the cause is findable.
            runCatching {
                LogUtils.e(
                    "carrier quiet config parse failed",
                    error,
                )
            }
            println(
                "carrier quiet config parse failed: " +
                    (error.message ?: error.toString()),
            )
            return emptyList()
        }
        val result = mutableListOf<QuietTarget>()
        val seen = mutableSetOf<String>()
        for (entry in entries) {
            val pkg = entry.`package` ?: continue
            val note = entry.note ?: continue
            if (pkg.isEmpty() || pkg in seen) continue
            if (pkg !in QuietValidator.TARGET_PACKAGES) continue
            seen += pkg
            result += QuietTarget(
                packageName = pkg,
                note = note,
                unverified = entry.unverified,
                group = when (entry.group) {
                    "vendor" -> QuietGroup.VENDOR
                    else -> QuietGroup.CARRIER
                },
            )
        }
        return result
    }
}

/**
 * Parsed config targets, cached for the process once a read parses
 * to a non-empty list: the asset never changes while running, so
 * the page poll only re-checks which components are installed. A
 * failed read or parse (empty list) is never cached, so the next
 * call reads again instead of pinning "no components" for the
 * whole process.
 */
class QuietTargetsCache {
    private val cached = atomic<List<QuietTarget>?>(null)

    fun load(read: () -> String?): List<QuietTarget> {
        cached.value?.let { return it }
        val json = read() ?: return emptyList()
        val parsed = QuietConfig.parse(json)
        if (parsed.isEmpty()) return parsed
        cached.compareAndSet(expect = null, update = parsed)
        return cached.value ?: parsed
    }
}

/**
 * Serializes installed-state refreshes with operations on the same
 * [Mutex]. Non-suspending callers refresh synchronously when the
 * mutex is free and queue behind a running operation otherwise.
 * Suspending callers wait for the mutex, so the snapshot they read
 * right after refreshing is the fresh one, never the stale one a
 * queued refresh had not replaced yet. The mutex is not reentrant:
 * code already holding it must call the locked refresh directly,
 * never [refreshAwait].
 */
class QuietRefreshGate(
    private val mutex: Mutex,
    private val scope: CoroutineScope,
) {
    fun refreshQueued(refresh: () -> Unit) {
        if (mutex.tryLock()) {
            try {
                refresh()
            } finally {
                mutex.unlock()
            }
        } else {
            scope.launch {
                mutex.withLock { refresh() }
            }
        }
    }

    suspend fun refreshAwait(refresh: () -> Unit) {
        mutex.withLock { refresh() }
    }
}

/**
 * Whether a package runs under a system identity and must be skipped
 * entirely. True when the appId part of the uid is below 10000 (the
 * system range: 1000 system, 1001 phone, 2000 shell, ...), or when
 * the package shares a critical android.uid.* identity such as
 * android.uid.system or android.uid.phone. A package with its own
 * sharedUserId and a normal appId (e.g. the Unicom component) is not
 * a system identity. An unreadable uid with no critical shared
 * identity is not treated as system; the uid is read from the
 * package manager for every installed target in practice.
 */
fun isSystemIdentity(uid: Int?, sharedUserId: String?): Boolean {
    if (sharedUserId != null &&
        sharedUserId.startsWith("android.uid.")
    ) {
        return true
    }
    if (uid == null) return false
    if (uid < 0) return true
    return uid % 100_000 < 10_000
}

/** Honest per-operation counts; system-skipped packages are counted
 *  separately and never as silenced. */
data class QuietCounts(
    val silenced: Int,
    val partial: Int,
    val notSilenced: Int,
    val systemSkipped: Int,
)

fun quietCounts(states: List<PackageState>): QuietCounts {
    val skipped = states.count { it.systemSkipped }
    val silenced = states.count {
        !it.systemSkipped &&
            quietStatus(it) == QuietStatus.SILENCED
    }
    val partial = states.count {
        !it.systemSkipped &&
            quietStatus(it) == QuietStatus.PARTIAL
    }
    return QuietCounts(
        silenced = silenced,
        partial = partial,
        notSilenced = states.size - silenced - partial - skipped,
        systemSkipped = skipped,
    )
}

/**
 * Whether the feature page shows the “重新执行” button: the switch is
 * on, at least one known component is installed, and not every
 * installed component is silenced yet. Unknown (not checked yet)
 * counts as not silenced, so the button is there after a reboot
 * instead of forcing the user to toggle the switch off and on.
 */
fun quietRerunVisible(
    supported: Boolean,
    enabled: Boolean,
    installedCount: Int,
    silencedCount: Int,
    systemSkippedCount: Int = 0,
): Boolean {
    // Only executable (non-system-identity) components can be
    // re-silenced; when every installed component is skipped, the
    // button would do nothing, so it stays hidden.
    val executableCount = installedCount - systemSkippedCount
    return supported && enabled && executableCount > 0 &&
        silencedCount < executableCount
}

/**
 * Merges automatic re-run triggers (Shizuku binder received, reboot
 * polling) so they never run the silence twice at the same time:
 * the first trigger wins, later ones while it runs are dropped.
 * Manual operations stay serialized by the controller mutex.
 */
class QuietRerunGate {
    private val running = atomic(false)

    val isRunning: Boolean get() = running.value

    fun tryAcquire(): Boolean =
        running.compareAndSet(expect = false, update = true)

    fun release() {
        running.value = false
    }
}

/**
 * The master-switch state model. [enabled] is the persisted switch;
 * [restoreIncomplete] records that the user asked to turn off but
 * the restore has not been confirmed complete yet. While it is set
 * the switch displays off (the user's intent wins and nothing
 * re-silences automatically), the original-permission records are
 * kept, attention is shown, and the page offers 再次关闭恢复 so the
 * restore can be finished with another tap. Only a restore whose
 * read-back confirms everything is back writes [enabled] off and
 * clears [restoreIncomplete].
 */
data class QuietSwitchState(
    val enabled: Boolean,
    val restoreIncomplete: Boolean,
) {
    /** What the switch shows: off while a restore is unfinished. */
    val displayEnabled: Boolean
        get() = enabled && !restoreIncomplete

    /** Automatic re-silence (binder, polling, authorization) only
     *  runs while the user actually wants the switch on. */
    val shouldAutoSilence: Boolean
        get() = displayEnabled

    /** The page offers 再次关闭恢复 in this state. */
    val showRestoreRetry: Boolean
        get() = restoreIncomplete
}

/**
 * Whether the feature page shows the “再次关闭恢复” button: a
 * restore is unfinished and at least one executable component is
 * installed to retry on. Skipped-only devices get no button; the
 * master circle still retries there.
 */
fun quietRestoreRetryVisible(
    supported: Boolean,
    restoreIncomplete: Boolean,
    installedCount: Int,
    systemSkippedCount: Int = 0,
): Boolean {
    val executableCount = installedCount - systemSkippedCount
    return supported && restoreIncomplete && executableCount > 0
}
