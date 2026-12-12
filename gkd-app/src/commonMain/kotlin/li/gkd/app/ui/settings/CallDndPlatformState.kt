package li.gkd.app.ui.settings

/** Shizuku readiness for the call do-not-disturb page. */
enum class CallDndShizukuStatus {
    NotInstalled,
    NotRunning,
    NotAuthorized,
    TooOld,
    Ready,

    /** Desktop host: the feature does not exist here. */
    Unsupported,
}

expect fun callDndShizukuStatus(): CallDndShizukuStatus

/** Requests Shizuku authorization and returns the refreshed status. */
expect suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus

/**
 * Runs the read-only probe and returns the copyable report text.
 * Throws on failure; never changes phone state.
 */
expect suspend fun callDndRunProbe(): String

/** Opens the Shizuku app; false when it cannot be opened. */
expect fun callDndOpenShizuku(): Boolean
