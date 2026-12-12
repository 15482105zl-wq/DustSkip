package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.StateFlow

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

/** Feature state machine: off, on, or restore still pending. */
enum class CallDndFeatureState {
    Off,
    On,
    PendingRestore,
    Unsupported,
}

/**
 * BETA ONLY: A = IMS off only (default), B = A plus LTE-only.
 * The experiment option that switches this exists only in beta builds;
 * remove the option and this choice together for the formal release.
 */
enum class CallDndMode {
    A,
    B,
}

/** Which SIM slot or slots the next turn-on applies to. */
enum class CallDndSimSelection(val slots: List<Int>) {
    Sim1(listOf(0)),
    Sim2(listOf(1)),
    Both(listOf(0, 1)),
}

/** Auto turn-off choices. FiveMinutes is BETA ONLY and the beta default. */
enum class CallDndAutoOff(val minutes: Long?) {
    FiveMinutes(5),
    Never(null),
    OneHour(60),
    FourHours(240),
    EightHours(480),
}

enum class CallDndActionError {
    None,
    ShizukuNotReady,
    NoSim,
    SelfCheckFailed,
    CommandFailed,
    RestoreFailed,
    PendingRestore,
    Unsupported,
}

data class CallDndActionResult(
    val success: Boolean,
    val error: CallDndActionError = CallDndActionError.None,
)

data class CallDndUiSnapshot(
    val state: CallDndFeatureState = CallDndFeatureState.Off,
    val mode: CallDndMode = CallDndMode.A,
    val simSelection: CallDndSimSelection = CallDndSimSelection.Both,
    /** Slots recorded when the current restriction was turned on. */
    val activeSlots: List<Int> = emptyList(),
    /** Slots currently reported active; empty also means unavailable. */
    val availableSlots: List<Int> = emptyList(),
    val autoOff: CallDndAutoOff = CallDndAutoOff.FiveMinutes,
    val autoOffAtMillis: Long? = null,
    val firstConfirmSeen: Boolean = false,
    val exactAlarmGranted: Boolean = true,
    val log: String = "",
)

expect fun callDndShizukuStatus(): CallDndShizukuStatus

/** Requests Shizuku authorization and returns the refreshed status. */
expect suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus

/** Opens the Shizuku app; false when it cannot be opened. */
expect fun callDndOpenShizuku(): Boolean

/** Live feature snapshot, backed by the persisted state file on Android. */
expect fun callDndStateFlow(): StateFlow<CallDndUiSnapshot>

expect suspend fun callDndTurnOn(): CallDndActionResult

/** Normal turn-off and emergency restore share one restore path. */
expect suspend fun callDndRestore(): CallDndActionResult

expect fun callDndSetMode(mode: CallDndMode)

expect fun callDndSetSimSelection(selection: CallDndSimSelection)

expect fun callDndSetAutoOff(autoOff: CallDndAutoOff)

expect fun callDndMarkFirstConfirmSeen()

/** Opening the app checks expiry and restores immediately when overdue. */
expect fun callDndCheckExpiredOnOpen()

expect fun callDndOpenExactAlarmSettings(): Boolean
