package com.dustan.skipread.quiet

import java.util.concurrent.atomic.AtomicBoolean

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
 * Parses the target config file (assets/carrier_quiet_targets.json).
 * Duplicate packages keep the first entry, so the same package shows
 * once. A broken or unreadable config yields an empty list, never a
 * guessed package. Entries outside the validator allow-list are
 * dropped as well.
 */
object QuietConfig {
    fun parse(json: String): List<QuietTarget> {
        val result = mutableListOf<QuietTarget>()
        val seen = mutableSetOf<String>()
        // One flat object per component; fields may appear in any
        // order. Unknown group values fall back to carrier, and
        // entries outside the validator allow-list are dropped.
        val entry = Regex("\\{([^{}]*)\\}")
        val stringField = { name: String, body: String ->
            Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"")
                .find(body)?.groupValues?.get(1)
        }
        for (match in entry.findAll(json)) {
            val body = match.groupValues[1]
            val pkg = stringField("package", body) ?: continue
            val note = stringField("note", body) ?: continue
            val unverified = Regex(
                "\"unverified\"\\s*:\\s*(true|false)",
            ).find(body)?.groupValues?.get(1) == "true"
            val group = when (stringField("group", body)) {
                "vendor" -> QuietGroup.VENDOR
                else -> QuietGroup.CARRIER
            }
            if (pkg.isEmpty() || pkg in seen) continue
            if (pkg !in QuietValidator.TARGET_PACKAGES) continue
            seen += pkg
            result += QuietTarget(pkg, note, unverified, group)
        }
        return result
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
    private val running = AtomicBoolean(false)

    val isRunning: Boolean get() = running.get()

    fun tryAcquire(): Boolean = running.compareAndSet(false, true)

    fun release() {
        running.set(false)
    }
}
