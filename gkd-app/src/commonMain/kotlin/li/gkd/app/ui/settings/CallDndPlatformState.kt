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

    /** Off, but an old record's network-type original is
     *  unknown: turning on again is refused with its own
     *  explanation, never pointed at pending-restore. */
    MaskOriginalUnknown,

    /** A call is in progress: turning on could cut it off. */
    InCall,
    Unsupported,
}

data class CallDndActionResult(
    val success: Boolean,
    val error: CallDndActionError = CallDndActionError.None,
    /** Slots actually restored, so the page can name them honestly. */
    val restoredSlots: List<Int> = emptyList(),
    /** Slots whose restore commands failed. */
    val failedSlots: List<Int> = emptyList(),
    /**
     * How the IMS read-back judged this action, so an accepted
     * but unverified restore (command succeeded, ROM exposes
     * no registration token) is reported apart from a
     * confirmed one instead of as plain success.
     */
    val restoreOutcome: CallDndImsRestoreOutcome =
        CallDndImsRestoreOutcome.NotAttempted,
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
    /**
     * Outcome of the last restore attempt, so the page can say
     * 还原中 / 已还原 / IMS 仍未注册 / 读不到 IMS 状态 apart
     * instead of one generic 待还原 for every failure. Reset
     * when a new restriction is turned on.
     */
    val restoreOutcome: CallDndImsRestoreOutcome =
        CallDndImsRestoreOutcome.NotAttempted,
    /** Slots whose locked network types cannot be written
     *  back because the original value was never recorded
     *  (old records only; a new turn-on records the
     *  original before locking). The banner and page name
     *  these cards. */
    val maskUnknownSlots: List<Int> = emptyList(),
    /** Consecutive failed automatic restore attempts (capped). */
    val autoRestoreAttempts: Int = 0,
    /** When the next automatic restore retry may run, if any. */
    val nextAutoRestoreAtMillis: Long? = null,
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
 * Whether an IMS registration read really ran end to end.
 * The read is a pipeline (dumpsys | awk | sort) whose exit
 * code is sort's, so the command service reports dumpsys'
 * and awk's own exit codes as stderr markers, plus an
 * independent stream-timeout marker when reading the output
 * itself timed out. Any of: the command failed, a marker is
 * missing (stale service process), dumpsys or awk exited
 * non-zero, or a stream timed out — the read failed and
 * must never be judged as a ROM with no registration token.
 * Only a fully successful read with no token anywhere is
 * the token-less state.
 */
fun callDndReadCommandSucceeded(
    commandSucceeded: Boolean,
    stderr: String,
): Boolean {
    if (!commandSucceeded) return false
    if ("__DUSTSKIP_STREAM_TIMEOUT__" in stderr) return false
    val dumpsysExit = Regex("__DUSTSKIP_DUMPSYS_EXIT__=(-?\\d+)")
        .find(stderr)?.groupValues?.get(1)?.toIntOrNull()
    val awkExit = Regex("__DUSTSKIP_AWK_EXIT__=(-?\\d+)")
        .find(stderr)?.groupValues?.get(1)?.toIntOrNull()
    return dumpsysExit == 0 && awkExit == 0
}

/**
 * Parses IMS registration tokens out of a `dumpsys phone`
 * read-back. True = registered, false = not registered,
 * null = nothing recognisable (未知， never 未恢复）. Any
 * registered token wins, so a still-registered slot is never
 * reported as off.
 *
 * Vendor dumps spell the token many ways, and every spelling
 * this parser misses reads back null — which used to trap
 * restore in pending-restore forever when the snapshot's
 * original registration was also unreadable. Recognised keys:
 * contiguous (`imsRegistered`, `mImsRegistrationState`,
 * `imsRegState`, `volteRegistered`, `imsVoiceRegistered`;
 * arbitrary `ims*state` fields are not registration keys),
 * spaced/hyphenated
 * (`IMS registration state:`, `ims-registered =`), and
 * `ims state`. Values may be quoted and may be the two-word
 * `not registered`; `yes`/`no` count. A numeric value on a
 * *state* key follows the AOSP ImsRegistrationImplBase enum
 * (0 unknown, 1 not registered, 2 registered, 3 registering,
 * 4 deregistering): registering/deregistering/unknown stay
 * null, never a false claim in either direction.
 *
 * Slot attribution: slot-tagged lines (`slot=<n> ims...=...`,
 * as the command service emits) only count for [slot], and
 * section headers in a raw dump (`mPhoneId=0`, `Phone 1:`,
 * `slot[1]`, `sim slot index=1`) attribute the tokens below
 * them to that slot: another card's token must never decide
 * this card's read-back. Untagged tokens count only when
 * [allowUntagged] is set, which callers do solely when the
 * device has a single active SIM and a global token cannot
 * belong to another card.
 */
fun callDndParseImsRegistered(
    stdout: String,
    slot: Int? = null,
    allowUntagged: Boolean = true,
): Boolean? = callDndScanImsRegistered(stdout, slot, allowUntagged).first

/**
 * [callDndParseImsRegistered] plus whether any registration
 * token appeared anywhere in the dump at all (any slot,
 * recognised value or not). The split matters: a dump with
 * no token anywhere is a ROM that exposes no registration
 * state, while a token that exists but cannot be attributed
 * to this slot, or carries a value the parser cannot judge
 * (registering, unknown), is a failed read, not an absent
 * one — only the former may fall back to command success.
 */
private fun callDndScanImsRegistered(
    stdout: String,
    slot: Int?,
    allowUntagged: Boolean,
): Pair<Boolean?, Boolean> {
    var sawNotRegistered = false
    var sawToken = false
    // Registration keys only, spelled out: an arbitrary
    // ims*state field (imsCallState, imsServiceState,
    // imsFeatureState...) is not a registration token and
    // must neither decide the read-back nor count as a
    // token that exists but cannot be judged.
    val token = Regex(
        """(m?(?:ims|volte)_?(?:voice|video)?_?""" +
            """(?:registration_?(?:state|status)?|registered|""" +
            """reg_?state)""" +
            """|m?(?:ims|volte)_?state""" +
            """|(?:ims|volte)[ _-]+(?:registration|registered|registering)""" +
            """(?:[ _-]+(?:state|status))?""" +
            """|(?:ims|volte)[ _-]+(?:reg[ _-]+state|state))""" +
            """\s*(?:[=:]|\bis\b)\s*"?((?:not[ _-]+)?[A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE,
    )
    val slotTag = Regex(
        """^[\s\[\(]*slot\s*[=:]\s*(-?\d+)\b""",
        RegexOption.IGNORE_CASE,
    )
    val sectionHeader = Regex(
        """(?:m?(?:phone|slot|sim)[ _-]?(?:id|index)""" +
            """|sim[ _-]?slot(?:[ _-]?index)?|card[ _-]?slot)""" +
            """\s*[=:]\s*(\d+)""" +
            """|(?:phone|slot|sim)\s*\[(\d+)\]""" +
            """|^\s*[\[\(#*-]*\s*(?:phone|slot)\s+(\d+)""" +
            """\s*(?:[\]\)\s:.-]|$)""",
        RegexOption.IGNORE_CASE,
    )
    var sectionSlot: Int? = null
    for (rawLine in stdout.lineSequence()) {
        val line = rawLine.trim()
        val header = sectionHeader.find(line)
        if (header != null) {
            sectionSlot = header.groupValues.drop(1)
                .firstOrNull { it.isNotEmpty() }?.toIntOrNull()
        }
        val tag = slotTag.find(line)?.groupValues?.get(1)?.toIntOrNull()
        val attributed = tag ?: sectionSlot
        val countsForSlot = when {
            // slot=-1 is the command service's explicit
            // untagged mark: same rule as no tag at all.
            attributed != null && attributed >= 0 ->
                slot != null && attributed == slot
            else -> allowUntagged
        }
        for (match in token.findAll(line)) {
            sawToken = true
            if (!countsForSlot) continue
            val key = match.groupValues[1].lowercase()
                .replace(Regex("[ _-]"), "")
            val value = match.groupValues[2].lowercase()
                .replace("-", "_").replace(" ", "_")
            val stateKey = key.contains("state") ||
                key.contains("status")
            when {
                // Numeric registration-state enum (see above):
                // only 1/2 decide, the rest stay unknown.
                stateKey && value == "2" -> return true to true
                stateKey && value == "1" -> sawNotRegistered = true
                stateKey && value in setOf("0", "3", "4") -> Unit
                value in setOf("true", "1", "yes", "registered") ||
                    (value.endsWith("_registered") &&
                        !value.contains("not_registered") &&
                        !value.contains("unregistered")) ->
                    return true to true
                value in setOf(
                    "false", "0", "no", "not_registered",
                    "unregistered", "deregistered", "notregistered",
                ) || value.endsWith("_not_registered") ||
                    value.endsWith("_unregistered") ||
                    value.endsWith("_deregistered") ->
                    sawNotRegistered = true
            }
        }
    }
    return (if (sawNotRegistered) false else null) to sawToken
}

/**
 * One IMS registration read-back, split by source. Only
 * [NoToken] — the read command itself succeeded and the
 * dump carries no registration token anywhere — may fall
 * back to "the enable/disable command succeeded" on ROMs
 * that expose no registration state. A failed or timed-out
 * read command, a token belonging to another slot, or a
 * token whose value cannot be judged is [ReadFailed] and
 * must never be accepted as no-state.
 */
enum class CallDndImsReadState {
    Registered,
    NotRegistered,
    NoToken,
    ReadFailed,
}

fun callDndImsReadState(
    commandSucceeded: Boolean,
    stdout: String,
    slot: Int? = null,
    allowUntagged: Boolean = true,
): CallDndImsReadState {
    if (!commandSucceeded) return CallDndImsReadState.ReadFailed
    val (parsed, sawToken) =
        callDndScanImsRegistered(stdout, slot, allowUntagged)
    return when (parsed) {
        true -> CallDndImsReadState.Registered
        false -> CallDndImsReadState.NotRegistered
        null -> if (sawToken) {
            CallDndImsReadState.ReadFailed
        } else {
            CallDndImsReadState.NoToken
        }
    }
}

/** How a turn-on / restart re-verification read-back ended. */
enum class CallDndImsOffOutcome {
    /** Every slot explicitly read back not registered. */
    VerifiedOff,

    /** A slot's last explicit reading is still registered:
     *  the one read-back result that fails turn-on. */
    StillRegistered,

    /**
     * No slot read back registered, but at least one slot's
     * registration state could not be read (no token, or the
     * read itself failed). The disable command succeeded, so
     * the restriction is accepted as on and displayed as on;
     * the user is never asked to test by dialling.
     */
    AcceptedUnreadable,

    /** No readings at all: nothing was judged. */
    ReadFailed,
}

/**
 * Judges per-slot reading sequences taken after ims-disable.
 * The last explicit reading (registered / not registered)
 * wins per slot: a later failed or token-less read does not
 * erase an explicit not-registered, and a card that
 * registers again after reading off is still registered.
 * Only an explicit still-registered slot fails; unreadable
 * slots are accepted on disable-command success.
 */
fun callDndImsOffOutcome(
    slotReadings: List<List<CallDndImsReadState>>,
): CallDndImsOffOutcome {
    if (slotReadings.isEmpty() ||
        slotReadings.any { it.isEmpty() }
    ) {
        return CallDndImsOffOutcome.ReadFailed
    }
    var unreadable = false
    for (readings in slotReadings) {
        val explicit = readings.lastOrNull {
            it == CallDndImsReadState.Registered ||
                it == CallDndImsReadState.NotRegistered
        }
        when (explicit) {
            CallDndImsReadState.Registered ->
                return CallDndImsOffOutcome.StillRegistered
            CallDndImsReadState.NotRegistered -> Unit
            else -> unreadable = true
        }
    }
    return if (unreadable) {
        CallDndImsOffOutcome.AcceptedUnreadable
    } else {
        CallDndImsOffOutcome.VerifiedOff
    }
}

/**
 * Whether one slot's IMS restore is accepted. Registration is
 * asynchronous, so callers pass every reading taken after
 * ims-enable (immediate plus delayed re-reads): registered on
 * any reading confirms. A slot that was already not registered
 * in the turn-on snapshot ([originalRegistered] == false) is
 * back to its original state once the enable command itself
 * succeeded. When no reading could judge the state at all
 * (no token, or the read failed), the successful enable
 * command is accepted and the feature displays as off; the
 * user is never asked to test by dialling. Only an explicit
 * not-registered reading (and no registered one) is a
 * confirmed wrong state that keeps restore pending.
 */
fun callDndImsRestoreConfirmed(
    originalRegistered: Boolean?,
    readings: List<CallDndImsReadState>,
): Boolean =
    readings.any { it == CallDndImsReadState.Registered } ||
        originalRegistered == false ||
        (readings.isNotEmpty() &&
            readings.none {
                it == CallDndImsReadState.NotRegistered
            })

/**
 * How one restore attempt ended. [NotRegistered] is a
 * confirmed wrong state (a reading explicitly said not
 * registered after ims-enable) and [CommandFailed] means a
 * restore command itself failed or the recorded SIM is
 * gone; both keep restore pending. [Unverified] and
 * [Unreadable] are legacy outcomes written by older builds
 * (accepted-but-unconfirmed / read-back unreadable): new
 * restores never produce them, and the upgrade migration
 * clears records carrying them. [MaskOriginalUnknown] is
 * the old-record case whose locked network types cannot be
 * written back.
 */
enum class CallDndImsRestoreOutcome {
    NotAttempted,
    Confirmed,
    Unverified,
    MaskOriginalUnknown,
    NotRegistered,
    Unreadable,
    CommandFailed,
}

/** Judges one slot's restore readings into an outcome. */
fun callDndImsRestoreOutcome(
    originalRegistered: Boolean?,
    readings: List<CallDndImsReadState>,
): CallDndImsRestoreOutcome = when {
    callDndImsRestoreConfirmed(originalRegistered, readings) ->
        CallDndImsRestoreOutcome.Confirmed
    else -> CallDndImsRestoreOutcome.NotRegistered
}

/**
 * Aggregates per-slot restore outcomes: confirmed only when
 * every slot confirmed; otherwise the most definite failure
 * names the attempt (a confirmed not-registered slot outranks
 * a command failure, which outranks an unreadable slot, which
 * outranks an unverified one).
 */
fun callDndAggregateImsRestoreOutcome(
    outcomes: List<CallDndImsRestoreOutcome>,
): CallDndImsRestoreOutcome = when {
    outcomes.isEmpty() -> CallDndImsRestoreOutcome.NotAttempted
    outcomes.all { it == CallDndImsRestoreOutcome.Confirmed } ->
        CallDndImsRestoreOutcome.Confirmed
    CallDndImsRestoreOutcome.NotRegistered in outcomes ->
        CallDndImsRestoreOutcome.NotRegistered
    CallDndImsRestoreOutcome.CommandFailed in outcomes ->
        CallDndImsRestoreOutcome.CommandFailed
    CallDndImsRestoreOutcome.MaskOriginalUnknown in outcomes ->
        CallDndImsRestoreOutcome.MaskOriginalUnknown
    CallDndImsRestoreOutcome.Unreadable in outcomes ->
        CallDndImsRestoreOutcome.Unreadable
    CallDndImsRestoreOutcome.Unverified in outcomes ->
        CallDndImsRestoreOutcome.Unverified
    else -> CallDndImsRestoreOutcome.NotAttempted
}

/**
 * Whether restore must touch one recorded card. A live
 * On restriction includes every recorded card: turn-on
 * only completes after every selected card was attempted,
 * and a legacy On record written before the attempt marks
 * existed derives "never attempted" for every card, which
 * used to restore nothing and still report success. In
 * pending-restore (a turn-on may have stopped halfway) an
 * explicit per-card mark wins. A null mark is a legacy
 * record written before the mark existed: its attempt
 * marks are equally absent, so deriving from them skipped
 * every card and restore reported success touching
 * nothing. Null therefore defaults to must-restore; only
 * an explicit false (turn-on recorded that it never
 * reached this card) leaves a card alone.
 */
fun callDndSlotRestoreRequired(
    state: CallDndFeatureState,
    restoreRequired: Boolean?,
    imsDisabled: Boolean,
    maskChanged: Boolean,
    hasDisabledPackages: Boolean,
): Boolean = state == CallDndFeatureState.On ||
    (restoreRequired ?: true)

/** Whether writing a slot's original network types back
 *  counts as restored: the set-mask command must have
 *  succeeded, and the read-back must either match the
 *  original exactly or be unreadable (null: getter failed
 *  or unparseable — accepted on command success, same
 *  rule as the IMS read-back). A readable mask that
 *  differs from the original, including an empty one, is
 *  an explicitly wrong state and stays pending-restore. */
fun callDndMaskRestoreConfirmed(
    setCommandSucceeded: Boolean,
    readBackTypes: Set<Int>?,
    originalTypes: Set<Int>,
): Boolean = setCommandSucceeded &&
    originalTypes.isNotEmpty() &&
    (readBackTypes == null || readBackTypes == originalTypes)

/**
 * Idempotency key for the restore-retry alarm: the retry
 * time, the exact-alarm permission state, and whether
 * the armed alarm really is exact, together. Permission
 * granted but the exact schedule call failed (inexact
 * fallback armed) is a different key from exact armed,
 * so a later refresh retries the exact alarm instead of
 * swallowing the inexact one as already scheduled; a
 * permission grant/revoke likewise re-arms.
 */
fun callDndRetryAlarmKey(
    atMillis: Long,
    exactAlarmGranted: Boolean,
    armedExact: Boolean,
): Triple<Long, Boolean, Boolean> =
    Triple(atMillis, exactAlarmGranted, armedExact)

/**
 * Automatic restore retries are finite: after this many
 * consecutive failed automatic attempts (alarm expiry, the
 * periodic overdue check, boot) the feature stops retrying
 * on its own and waits for the user to tap restore again or
 * force-clear. Without the cap, an unreadable IMS read-back
 * re-ran the whole restore on every 15-second page/home
 * refresh, queueing behind the feature mutex forever.
 */
const val CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS: Int = 3

/** Whether an automatic restore may run now. */
enum class CallDndAutoRestoreDecision {
    /** Run the automatic restore attempt. */
    Allow,

    /** Backoff has not elapsed; retry at the recorded time. */
    Wait,

    /**
     * No automatic attempt: nothing is pending, or the retry
     * budget is spent and only a manual tap (or force-clear)
     * moves it from here.
     */
    Stop,
}

fun callDndAutoRestoreDecision(
    state: CallDndFeatureState,
    autoRestoreAttempts: Int,
    nextAutoRestoreAtMillis: Long?,
    nowMillis: Long,
): CallDndAutoRestoreDecision = when (state) {
    // Deadline expiry of a live restriction always gets its
    // first attempt; the budget only bounds retries after a
    // failure has landed in pending-restore.
    CallDndFeatureState.On -> CallDndAutoRestoreDecision.Allow
    CallDndFeatureState.PendingRestore -> when {
        autoRestoreAttempts >= CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS ->
            CallDndAutoRestoreDecision.Stop
        nextAutoRestoreAtMillis != null &&
            nowMillis < nextAutoRestoreAtMillis ->
            CallDndAutoRestoreDecision.Wait
        else -> CallDndAutoRestoreDecision.Allow
    }
    else -> CallDndAutoRestoreDecision.Stop
}

/**
 * Delay before the next automatic restore retry after
 * [failedAttempts] consecutive failures (0 = a manual attempt
 * just failed, so the first automatic retry also waits
 * instead of re-issuing ims-enable seconds later and
 * restarting IMS registration). Registration is asynchronous
 * and can take tens of seconds; retries space out instead of
 * hammering it.
 */
fun callDndAutoRestoreBackoffMillis(failedAttempts: Int): Long =
    when {
        failedAttempts <= 1 -> 30_000L
        failedAttempts == 2 -> 120_000L
        else -> 300_000L
    }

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

    /** Already pending: keep pending-restore and prompt. */
    PromptPending,
}

fun callDndBootAction(
    state: CallDndFeatureState,
    autoOffAtMillis: Long?,
    nowMillis: Long,
): CallDndBootAction = when (state) {
    CallDndFeatureState.On -> when {
        // No deadline means the user chose never to auto-off:
        // a reboot keeps the restriction On (re-verified per
        // card), it does not demote it to pending-restore.
        autoOffAtMillis == null -> CallDndBootAction.RearmAlarm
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

/**
 * Force-clear exit by state and outcome: pending-restore
 * always, plus Off with a mask-original-unknown outcome
 * (the record/banner left behind must be clearable). On
 * with that outcome is not clearable — the restriction is
 * live and clearing its record would strand it — so the
 * page must not show a dead button there.
 */
fun callDndForceClearAllowed(
    state: CallDndFeatureState,
    restoreOutcome: CallDndImsRestoreOutcome,
): Boolean = state == CallDndFeatureState.PendingRestore ||
    (state == CallDndFeatureState.Off &&
        restoreOutcome ==
        CallDndImsRestoreOutcome.MaskOriginalUnknown)

/**
 * Home banner kind: one decision shared by the banner text,
 * its colour and its click target, so the three can never
 * disagree. An unreadable registration state never banners:
 * command success displays as on/off. Only a command
 * failure, an explicitly wrong state (still registered
 * while on), a pending restore, or an old record whose
 * network-type original is unknown prompts. The
 * "not restored yet" blocked texts are only for
 * pending-restore.
 */
enum class CallDndHomeBannerKind {
    /** Old record: network original unknown, restore owed.
     *  Named with its card(s) wherever it shows. */
    MaskOriginalUnknown,

    /** On, but a card explicitly reads registered again. */
    OnStillRegistered,

    /** Pending restore, nothing blocking the retry. */
    Pending,

    /** Pending restore, Shizuku not ready. */
    PendingBlockedShizuku,

    /** Pending restore, notification permission off. */
    PendingBlockedNotification,

    /** On. */
    On,
}

fun callDndHomeBannerKind(
    state: CallDndFeatureState,
    imsVerifiedOff: Boolean?,
    restoreOutcome: CallDndImsRestoreOutcome,
    shizukuReady: Boolean,
    notificationsGranted: Boolean,
): CallDndHomeBannerKind? = when {
    // Mask-original-unknown outranks every other text,
    // including while on: the owed manual restore must not
    // be covered by a plain "on" banner.
    restoreOutcome ==
        CallDndImsRestoreOutcome.MaskOriginalUnknown &&
        state != CallDndFeatureState.Unsupported ->
        CallDndHomeBannerKind.MaskOriginalUnknown
    state == CallDndFeatureState.On &&
        imsVerifiedOff == false ->
        CallDndHomeBannerKind.OnStillRegistered
    state == CallDndFeatureState.PendingRestore &&
        !shizukuReady ->
        CallDndHomeBannerKind.PendingBlockedShizuku
    state == CallDndFeatureState.PendingRestore &&
        !notificationsGranted ->
        CallDndHomeBannerKind.PendingBlockedNotification
    state == CallDndFeatureState.PendingRestore ->
        CallDndHomeBannerKind.Pending
    state == CallDndFeatureState.On ->
        CallDndHomeBannerKind.On
    else -> null
}

/** Banner click target, from the same kind as the text. */
enum class CallDndHomeBannerClick {
    FeaturePage,
    NotificationSettings,
}

fun callDndHomeBannerClick(
    kind: CallDndHomeBannerKind,
): CallDndHomeBannerClick = when (kind) {
    // Only the banner that says notification permission is
    // the blocker goes straight to notification settings;
    // every other text promises details/restore on the
    // feature page and must land there.
    CallDndHomeBannerKind.PendingBlockedNotification ->
        CallDndHomeBannerClick.NotificationSettings
    else -> CallDndHomeBannerClick.FeaturePage
}

/**
 * Upgrade migration for records an older build left as
 * "unconfirmed": an Off record whose restore was accepted
 * but unverified (or unreadable) clears to confirmed, and
 * an On record with no verified claim is accepted as on.
 * An explicit still-registered claim (false), a pending
 * restore, and a mask-original-unknown record are real
 * owed work and are never cleared here.
 */
fun callDndMigrateUnverifiedRecord(
    state: CallDndFeatureState,
    imsVerifiedOff: Boolean?,
    restoreOutcome: CallDndImsRestoreOutcome,
): Pair<Boolean?, CallDndImsRestoreOutcome> = when {
    state == CallDndFeatureState.Off &&
        (restoreOutcome == CallDndImsRestoreOutcome.Unverified ||
            restoreOutcome ==
            CallDndImsRestoreOutcome.Unreadable) ->
        imsVerifiedOff to CallDndImsRestoreOutcome.Confirmed
    state == CallDndFeatureState.On && imsVerifiedOff == null ->
        true to restoreOutcome
    else -> imsVerifiedOff to restoreOutcome
}

/**
 * One log line for an executed command: long shell commands
 * (the dumpsys pipelines) are never printed whole into the
 * feature log; the line keeps the start of the command and
 * its total length so the log stays readable.
 */
fun callDndLogCommandLine(command: String): String {
    val oneLine = command.replace(Regex("\\s+"), " ").trim()
    val max = 100
    return if (oneLine.length <= max) {
        oneLine
    } else {
        oneLine.take(max) + "…(" + oneLine.length + " chars)"
    }
}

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
