package li.gkd.app.ui.settings

import com.dustan.skipread.quiet.CommandResult
import li.gkd.app.platform.PlatformResult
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
 * reported as off. Slot-tagged lines (`slot=<n> ims...=...`, as
 * the command service emits) only count for [slot]: another
 * card's token must never decide this card's read-back. Untagged
 * tokens count only when [allowUntagged] is set, which callers
 * do solely when the device has a single active SIM and a global
 * token cannot belong to another card.
 */
fun callDndParseImsRegistered(
    stdout: String,
    slot: Int? = null,
    allowUntagged: Boolean = true,
): Boolean? {
    var sawNotRegistered = false
    val token = Regex(
        """ims[a-z_]*regist[a-z_]*\s*[=:]\s*([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE,
    )
    val slotTag = Regex("""^slot\s*=\s*(\d+)\b""", RegexOption.IGNORE_CASE)
    for (rawLine in stdout.lineSequence()) {
        val line = rawLine.trim()
        val tag = slotTag.find(line)?.groupValues?.get(1)?.toIntOrNull()
        if (tag != null) {
            if (slot == null || tag != slot) continue
        } else if (!allowUntagged) {
            continue
        }
        for (match in token.findAll(line)) {
            val value = match.groupValues[1].lowercase().replace("-", "_")
            when {
                value in setOf("true", "1", "registered") ||
                    (value.endsWith("_registered") &&
                        !value.contains("not_registered") &&
                        !value.contains("unregistered")) ->
                    return true
                value in setOf(
                    "false", "0", "not_registered", "unregistered",
                    "deregistered", "notregistered",
                ) || value.endsWith("_not_registered") ||
                    value.endsWith("_unregistered") ||
                    value.endsWith("_deregistered") ->
                    sawNotRegistered = true
            }
        }
    }
    return if (sawNotRegistered) false else null
}

/**
 * Aggregates per-slot IMS read-backs into the verified-off claim:
 * true only when every slot read back explicitly not registered,
 * false when any slot is still registered, null otherwise (some
 * slot unreadable). One card reading not-registered must never
 * cover for a second card that could not be read.
 */
fun callDndAggregateImsVerifiedOff(readings: List<Boolean?>): Boolean? = when {
    readings.isEmpty() -> null
    readings.any { it == true } -> false
    readings.all { it == false } -> true
    else -> null
}

/**
 * Whether one slot's IMS restore is confirmed. Registration is
 * asynchronous, so callers pass every reading taken after
 * ims-enable (immediate plus delayed re-reads): registered on
 * any reading confirms. A slot that was already not registered
 * in the turn-on snapshot ([originalRegistered] == false) is
 * back to its original state once the enable command itself
 * succeeded, even if it still reads not-registered or
 * unreadable — demanding registration it never had would trap
 * the feature in pending-restore forever. With an originally
 * registered or unknown snapshot, no registered reading means
 * unconfirmed: pending-restore, never a fake 已恢复.
 */
fun callDndImsRestoreConfirmed(
    originalRegistered: Boolean?,
    readings: List<Boolean?>,
): Boolean =
    readings.any { it == true } || originalRegistered == false

/**
 * Maps each recorded slot to the slot its SIM occupies now, by
 * subscription id, so a card moved to another slot is restored
 * where it actually is and the card now sitting in the old slot
 * is never touched. A recorded subscription that is no longer
 * active maps to null (restore must fail honestly for it, not
 * enable whatever card replaced it). Legacy records without a
 * subscription id, and devices whose active list carries no
 * subscription ids at all, fall back to the recorded slot when
 * it is still active. Two records claiming the same current
 * slot are ambiguous and both map to null.
 */
fun callDndRestoreSlotMapping(
    recorded: List<Pair<Int, Int?>>,
    active: List<Pair<Int, Int?>>,
): List<Int?> {
    val activeSlots = active.map { it.first }.distinct()
    val activeSubIds = active.mapNotNull { it.second }
    val mapped = recorded.map { (slot, subscriptionId) ->
        when {
            subscriptionId != null && subscriptionId in activeSubIds ->
                active.first { it.second == subscriptionId }.first
            subscriptionId != null && activeSubIds.isNotEmpty() -> null
            slot in activeSlots -> slot
            else -> null
        }
    }
    val claims = mapped.filterNotNull().groupingBy { it }.eachCount()
    return mapped.map { slot ->
        if (slot != null && (claims[slot] ?: 0) > 1) null else slot
    }
}

/** What an auto-off alarm firing must do. */
enum class CallDndAlarmAction {
    /** Nothing is on; a leftover alarm does nothing. */
    Ignore,

    /** Deadline reached: restore now. */
    RestoreNow,

    /**
     * Fired before the current deadline (early firing, or a stale
     * alarm from a previous turn-on): never restore early, and
     * re-arm for the real deadline so the auto-off is not lost.
     */
    RearmAlarm,
}

fun callDndAlarmAction(
    state: CallDndFeatureState,
    autoOffAtMillis: Long?,
    nowMillis: Long,
): CallDndAlarmAction = when (state) {
    CallDndFeatureState.On -> when {
        autoOffAtMillis == null -> CallDndAlarmAction.Ignore
        nowMillis >= autoOffAtMillis -> CallDndAlarmAction.RestoreNow
        else -> CallDndAlarmAction.RearmAlarm
    }
    // A pending restore is already owed; an alarm firing is a
    // fine moment to retry it regardless of the old deadline.
    CallDndFeatureState.PendingRestore -> CallDndAlarmAction.RestoreNow
    else -> CallDndAlarmAction.Ignore
}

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

/**
 * Opens the system notification settings for this app, so a
 * blocked ongoing/restore reminder has a real fix entry instead
 * of a banner that only says the permission is off. Success
 * means the settings screen was handed to the OS.
 */
expect fun callDndOpenNotificationSettings(): PlatformResult<Boolean>
