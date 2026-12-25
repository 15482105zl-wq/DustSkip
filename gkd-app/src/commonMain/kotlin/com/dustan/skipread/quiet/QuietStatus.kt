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
        val entry = Regex(
            "\"package\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"note\"\\s*:\\s*\"([^\"]*)\"" +
                "|\"note\"\\s*:\\s*\"([^\"]*)\"\\s*,\\s*\"package\"\\s*:\\s*\"([^\"]+)\""
        )
        for (match in entry.findAll(json)) {
            val pkg = match.groupValues[1].ifEmpty { match.groupValues[4] }
            val note = match.groupValues[2].ifEmpty { match.groupValues[3] }
            if (pkg.isEmpty() || pkg in seen) continue
            if (pkg !in QuietValidator.TARGET_PACKAGES) continue
            seen += pkg
            result += QuietTarget(pkg, note)
        }
        return result
    }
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
): Boolean =
    supported && enabled && installedCount > 0 &&
        silencedCount < installedCount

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
