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
 * system. Silenced means networking denied, every requested target
 * permission off, and the process not running. Partial is reserved
 * for a real restriction that is in place but incomplete: the
 * networking denial is the restriction this feature applies, so
 * only a denied package can be partial. An idle component that
 * simply is not running, or one whose permissions were never
 * granted, with networking allowed is not silenced at all — never
 * 部分成功. Unreadable networking is unknown, not a guess.
 */
fun quietStatus(
    state: PackageState?,
    chainEnabled: Boolean? = true,
): QuietStatus {
    if (state == null) return QuietStatus.UNKNOWN

    val requested = state.permissions.filter { it.requested }
    val permissionsOff: Boolean? = when {
        requested.any { it.granted == true } -> false
        requested.any { it.granted == null } -> null
        else -> true
    }
    val processStopped: Boolean? =
        state.runningPids?.let { it.isEmpty() }

    return when (state.networking) {
        NetworkingState.DENY ->
            // Chain3 off or unreadable: the deny flag restricts
            // nothing, so this is at best partial, never silenced.
            if (chainEnabled == true &&
                permissionsOff == true && processStopped == true
            ) {
                QuietStatus.SILENCED
            } else {
                QuietStatus.PARTIAL
            }
        NetworkingState.ALLOW -> QuietStatus.NOT_SILENCED
        NetworkingState.UNKNOWN -> QuietStatus.UNKNOWN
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

fun quietCounts(
    states: List<PackageState>,
    chainEnabled: Boolean? = true,
): QuietCounts {
    val skipped = states.count { it.systemSkipped }
    val silenced = states.count {
        !it.systemSkipped &&
            quietStatus(it, chainEnabled) == QuietStatus.SILENCED
    }
    val partial = states.count {
        !it.systemSkipped &&
            quietStatus(it, chainEnabled) == QuietStatus.PARTIAL
    }
    return QuietCounts(
        silenced = silenced,
        partial = partial,
        notSilenced = states.size - silenced - partial - skipped,
        systemSkipped = skipped,
    )
}

/**
 * Whether the feature page shows the “重新执行” button. Preset
 * components count only while the master switch is on: at least
 * one known component installed and not every executable one
 * silenced yet. User-added components count on their own switch
 * ([customPendingCount]: switched on, installed, executable and
 * not read back as silenced), so a phone with only a user-added
 * component — master switch off, or no preset component at all —
 * still gets the button. Unknown (not checked yet) counts as not
 * silenced, so the button is there after a reboot instead of
 * forcing the user to toggle a switch off and on.
 */
fun quietRerunVisible(
    supported: Boolean,
    enabled: Boolean,
    installedCount: Int,
    silencedCount: Int,
    systemSkippedCount: Int = 0,
    customPendingCount: Int = 0,
): Boolean {
    // Only executable (non-system-identity) components can be
    // re-silenced; when every installed component is skipped, the
    // button would do nothing, so it stays hidden.
    val executableCount = installedCount - systemSkippedCount
    val presetPending = enabled && executableCount > 0 &&
        silencedCount < executableCount
    return supported && (presetPending || customPendingCount > 0)
}

/**
 * Consumes exactly the [consumedSnapshot] of pending packages:
 * entries a concurrent install callback added after the snapshot
 * was taken are not in it and stay pending for the next refresh,
 * instead of being wiped by a clear() that would let the next
 * refresh carry the old install's read-back state over.
 */
fun quietRemoveConsumedPackages(
    pending: MutableCollection<String>,
    consumedSnapshot: Set<String>,
) {
    pending.removeAll(consumedSnapshot)
}

/**
 * Adds [listener] unless the very same instance is already
 * registered (reference identity): retrying a registration with
 * the same callback must not deliver every event twice, while
 * two distinct callbacks both stay. True when it was added.
 */
fun <T> quietAddListenerIfAbsent(
    listeners: MutableList<T>,
    listener: T,
): Boolean {
    if (listeners.any { it === listener }) return false
    listeners += listener
    return true
}

/**
 * Merges automatic re-run triggers (Shizuku binder received, reboot
 * polling, install callbacks) so they never run the silence twice
 * at the same time. A trigger that arrives while a run is going
 * is not dropped: it marks a pending flag, and the finishing run
 * takes it and runs once more — an install that lands mid-run
 * (its component may not have been installed when the running
 * pass read the list) still gets its re-silence. Manual
 * operations stay serialized by the controller mutex.
 */
class QuietRerunGate {
    private val lock = Any()
    private var running = false
    private var pending = false

    val isRunning: Boolean get() = synchronized(lock) { running }

    /** True when the caller may start a run now; false when a
     *  run is already going, in which case a pending re-run is
     *  remembered for when it finishes. */
    fun tryAcquireOrMarkPending(): Boolean = synchronized(lock) {
        if (running) {
            pending = true
            false
        } else {
            running = true
            true
        }
    }

    /** Ends the current run; true when a trigger arrived during
     *  it and one more run is owed. */
    fun releaseAndTakePending(): Boolean = synchronized(lock) {
        running = false
        val owed = pending
        pending = false
        owed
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
 * restore is unfinished. The button stays even when every
 * component was uninstalled or only system-skipped ones remain:
 * retrying then is exactly how the switch gets written off, so
 * hiding it would leave no exit.
 */
fun quietRestoreRetryVisible(
    supported: Boolean,
    restoreIncomplete: Boolean,
    installedCount: Int = 0,
    systemSkippedCount: Int = 0,
): Boolean = supported && restoreIncomplete

/**
 * Whether a backup switch restored to off still owes a real
 * restore before anything may report 关： the switch was on, a
 * restore was already unfinished, or original-permission records
 * exist (a silence happened on this phone). Only when none of
 * those hold is off already true and nothing needs to run.
 */
fun quietBackupOffNeedsRestore(
    wasEnabled: Boolean,
    restoreIncomplete: Boolean,
    hasPermissionRecords: Boolean,
): Boolean = wasEnabled || restoreIncomplete || hasPermissionRecords

/**
 * Whether an automatic re-silence may still run once it reaches
 * the operation mutex. The user turning the switch off (or a
 * restore becoming unfinished) after the trigger was queued wins:
 * a just-finished turn-off is never re-silenced by a stale trigger.
 */
fun quietAutoRerunStillWanted(state: QuietSwitchState): Boolean =
    state.shouldAutoSilence

/**
 * Whether a stored original-permission record still belongs to
 * the installed package. A changed first-install time means the
 * component was uninstalled and reinstalled since the record was
 * taken; its permissions were reset by the reinstall, so the old
 * record must be dropped instead of granting permissions the new
 * install never had. No marker yet (legacy record) keeps it.
 */
fun quietRecordBelongsToInstall(
    recordedFirstInstallTime: Long?,
    currentFirstInstallTime: Long,
): Boolean =
    recordedFirstInstallTime == null ||
        recordedFirstInstallTime == currentFirstInstallTime
