package li.gkd.app.ui.settings

import com.dustan.skipread.quiet.CommandResult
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

/** Which SIM slot or slots the next turn-on applies to. */
enum class CallDndSimSelection(val slots: List<Int>) {
    Sim1(listOf(0)),
    Sim2(listOf(1)),
    Both(listOf(0, 1)),
}

/** Auto turn-off choices; one hour is the default. */
enum class CallDndAutoOff(val minutes: Long?) {
    Never(null),
    OneHour(60),
    FourHours(240),
    EightHours(480),
}

enum class CallDndActionError {
    None,
    ShizukuNotReady,
    NoSim,

    /** The selected SIM is not present; no other SIM was touched. */
    SelectedSimUnavailable,
    CommandFailed,
    RestoreFailed,
    PendingRestore,
    Unsupported,
}

data class CallDndActionResult(
    val success: Boolean,
    val error: CallDndActionError = CallDndActionError.None,
    /** Slots actually restored, so the page can name them honestly. */
    val restoredSlots: List<Int> = emptyList(),
    /** Slots whose restore commands failed. */
    val failedSlots: List<Int> = emptyList(),
)

data class CallDndUiSnapshot(
    val state: CallDndFeatureState = CallDndFeatureState.Off,
    val simSelection: CallDndSimSelection = CallDndSimSelection.Both,
    /** Slots recorded when the current restriction was turned on. */
    val activeSlots: List<Int> = emptyList(),
    /** Slots currently reported active; empty also means unavailable. */
    val availableSlots: List<Int> = emptyList(),
    val autoOff: CallDndAutoOff = CallDndAutoOff.OneHour,
    val autoOffAtMillis: Long? = null,
    val firstConfirmSeen: Boolean = false,
    val exactAlarmGranted: Boolean = true,
    val log: String = "",
    /**
     * Explicitly selected slots for the next turn-on (multi-eSIM
     * slots beyond 0/1 included); null means derive from
     * [simSelection], where Both means every active slot.
     */
    val selectedSlots: List<Int>? = null,
    /**
     * IMS read-back after turn-on: true = read back as not
     * registered, false = still registered, null = could not be
     * read back. Never a claim that CS-fallback calls are blocked.
     */
    val imsVerifiedOff: Boolean? = null,
    /** Restore blockers for the home banner: when the
     *  restriction is on/pending and either is false, the
     *  banner says so prominently instead of relying on a
     *  notification the user may never see. */
    val shizukuReady: Boolean = true,
    val notificationsGranted: Boolean = true,
)

/**
 * Slots a turn-on may touch: only active slots the user actually
 * selected. A single remaining SIM is never substituted for a
 * removed selected SIM （选卡2、卡2拔了，不关卡1); Both means all
 * active slots, including eSIM slots beyond 0/1.
 */
fun callDndTurnOnSlots(
    selection: CallDndSimSelection,
    selectedSlots: List<Int>?,
    availableSlots: List<Int>,
): List<Int> {
    val available = availableSlots.distinct().sorted()
    val wanted = when {
        selectedSlots != null -> selectedSlots
        selection == CallDndSimSelection.Both -> available
        else -> selection.slots
    }
    return available.filter { it in wanted }
}

/**
 * A shell command only counts as succeeded when the exit code is
 * 0 and the output carries no real failure signal; some commands
 * print an exception yet still return 0.
 */
fun callDndCommandSucceeded(
    exitCode: Int,
    stdout: String,
    stderr: String,
): Boolean = CommandResult(exitCode, stdout, stderr).succeeded

/**
 * Parses IMS registration tokens (`ims...regist...=value`) out of
 * a filtered `dumpsys phone` read-back. True = registered,
 * false = not registered, null = nothing recognisable. Any
 * registered token wins, so a still-registered slot is never
 * reported as off.
 */
fun callDndParseImsRegistered(stdout: String): Boolean? {
    var sawNotRegistered = false
    val token = Regex(
        """ims[a-z_]*regist[a-z_]*\s*[=:]\s*([A-Za-z0-9_]+)""",
        RegexOption.IGNORE_CASE,
    )
    for (match in token.findAll(stdout)) {
        when (match.groupValues[1].lowercase().replace("-", "_")) {
            "true", "1", "registered", "reg_state_registered" ->
                return true
            "false", "0", "not_registered", "unregistered",
            "deregistered", "notregistered",
            -> sawNotRegistered = true
        }
    }
    return if (sawNotRegistered) false else null
}

/**
 * Whether one slot's IMS restore is confirmed by its read-backs:
 * the first reading after ims-enable, and — only when that was
 * unreadable (null) — a delayed second reading. Registered on
 * either reading confirms; explicitly not registered, or still
 * unreadable after the delayed re-read, does not. An unreadable
 * read-back must never be reported as restored: the slot stays
 * pending-restore, where retry and the force-clear exit live.
 */
fun callDndImsRestoreConfirmed(
    first: Boolean?,
    delayedSecond: Boolean?,
): Boolean = first == true || delayedSecond == true

/** What boot must do with a restriction that survived reboot. */
enum class CallDndBootAction {
    /** Nothing recorded. */
    None,

    /** Deadline passed while off: restore right away. */
    RestoreNow,

    /** Deadline still ahead: stay on, re-arm the alarm. */
    RearmAlarm,

    /** No deadline (auto-off never) or already pending:
     *  keep pending-restore and prompt. */
    PromptPending,
}

fun callDndBootAction(
    state: CallDndFeatureState,
    autoOffAtMillis: Long?,
    nowMillis: Long,
): CallDndBootAction = when (state) {
    CallDndFeatureState.On -> when {
        autoOffAtMillis == null -> CallDndBootAction.PromptPending
        nowMillis >= autoOffAtMillis -> CallDndBootAction.RestoreNow
        else -> CallDndBootAction.RearmAlarm
    }
    CallDndFeatureState.PendingRestore ->
        if (autoOffAtMillis != null && nowMillis >= autoOffAtMillis) {
            CallDndBootAction.RestoreNow
        } else {
            CallDndBootAction.PromptPending
        }
    else -> CallDndBootAction.None
}

/** Force-clear is the pending-restore exit, and only that. */
fun callDndForceClearAllowed(state: CallDndFeatureState): Boolean =
    state == CallDndFeatureState.PendingRestore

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

expect fun callDndSetSimSelection(selection: CallDndSimSelection)

/** Explicit slot selection, including eSIM slots beyond 0/1. */
expect fun callDndSetSimSlots(slots: List<Int>)

/**
 * Force-clears a pending-restore record (damaged state, SIM
 * removed, restore keeps failing) without clearing app data.
 * Only the record is cleared; no phone setting is changed.
 */
expect suspend fun callDndForceClearPendingRestore(): Boolean

expect fun callDndSetAutoOff(autoOff: CallDndAutoOff)

expect fun callDndMarkFirstConfirmSeen()

/** Opening the app checks expiry and restores immediately when overdue. */
expect fun callDndCheckExpiredOnOpen()

expect fun callDndOpenExactAlarmSettings(): Boolean
