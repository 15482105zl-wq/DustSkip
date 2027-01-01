package li.gkd.app.calldnd

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import li.gkd.app.app
import li.gkd.app.permission.PermissionStates
import li.gkd.app.ui.settings.CallDndActionError
import li.gkd.app.ui.settings.CallDndActionResult
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndBootAction
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndAlarmAction
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.callDndAggregateImsVerifiedOff
import li.gkd.app.ui.settings.callDndAlarmAction
import li.gkd.app.ui.settings.callDndBootAction
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.callDndRestoreSlotMapping
import li.gkd.app.ui.settings.callDndTurnOnSlots

/** Outcome of re-verifying an On restriction after a restart. */
enum class CallDndRestartVerifyOutcome {
    /** Every recorded card read back not registered: stay On, verified. */
    StayOnVerified,

    /**
     * Shizuku not ready, so nothing could be read back or
     * re-disabled: stay On with the verified claim cleared
     * (unknown, never the stale pre-restart true) and let the
     * banner name the blocker until a later read-back runs.
     */
    StayOnUnverified,

    /**
     * A card is still registered, unreadable, missing, or its
     * re-disable failed: the restriction is not confirmed in
     * force, so it lands in PendingRestore instead of claiming
     * On.
     */
    PendingRestore,
}

/**
 * Judges the final per-slot IMS readings of a restart
 * re-verification. [readings] is keyed by current slot:
 * true = registered, false = not registered, null =
 * unreadable. Only an all-false, non-empty reading set keeps
 * the verified claim.
 */
fun callDndRestartVerifyOutcome(
    shizukuReady: Boolean,
    readings: Map<Int, Boolean?>,
): CallDndRestartVerifyOutcome = when {
    !shizukuReady -> CallDndRestartVerifyOutcome.StayOnUnverified
    readings.isNotEmpty() && readings.values.all { it == false } ->
        CallDndRestartVerifyOutcome.StayOnVerified
    else -> CallDndRestartVerifyOutcome.PendingRestore
}

/**
 * Current slots that must be re-disabled after a restart:
 * every card not explicitly read back as not registered
 * (registered again, or unreadable and therefore unconfirmed).
 */
fun callDndSlotsNeedingRedisable(
    readings: Map<Int, Boolean?>,
): List<Int> = readings.entries
    .filter { it.value != false }
    .map { it.key }
    .sorted()

/**
 * State machine for call do-not-disturb: Off / On / PendingRestore.
 *
 * Rules that must not be weakened:
 * - Snapshot is persisted before any phone state changes.
 * - Turning on only disables IMS per selected slot. The allowed
 *   network types are never changed here; restore writes the snapshot
 *   original back only for a restriction a beta build turned on.
 * - The IMS package is never disabled (that survives reboot/uninstall).
 * - A failed enable rolls back what it changed; a failed rollback or
 *   restore lands in PendingRestore and blocks re-enabling.
 * - Verification that cannot be read back is logged as unverified,
 *   never reported as success: turn-on only lands in On when every
 *   selected slot reads back not registered, otherwise it rolls
 *   back. Even then only IMS is off; CS fallback may still ring,
 *   and the UI says so instead of claiming a full block.
 */
object CallDndController {
    private val mutex = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO)

    private var persisted: CallDndPersistedState = CallDndStateStore.load()

    /** Cached active slots for the page; refreshed on open and turn-on. */
    @Volatile private var availableSlots: List<Int> = emptyList()

    val snapshot: StateFlow<CallDndUiSnapshot>
        field = MutableStateFlow(toSnapshot(persisted))

    private fun toSnapshot(state: CallDndPersistedState): CallDndUiSnapshot =
        CallDndUiSnapshot(
            state = state.state,
            simSelection = state.simSelection,
            activeSlots = recordedSlots(state),
            availableSlots = availableSlots,
            autoOff = state.autoOff,
            autoOffAtMillis = state.autoOffAtMillis,
            firstConfirmSeen = state.firstConfirmSeen,
            exactAlarmGranted = exactAlarmGranted(),
            log = state.log,
            selectedSlots = state.selectedSlots,
            imsVerifiedOff = state.imsVerifiedOff,
            shizukuReady = runCatching {
                CallDndShizukuClient.status() ==
                    CallDndShizukuStatus.Ready
            }.getOrDefault(false),
            notificationsGranted = runCatching {
                PermissionStates.notification.updateAndGet()
            }.getOrDefault(false),
        )

    @Synchronized
    private fun update(transform: (CallDndPersistedState) -> CallDndPersistedState) {
        persisted = transform(persisted)
        CallDndStateStore.save(persisted)
        snapshot.value = toSnapshot(persisted)
    }

    /** Slots the current restriction was turned on for, from the record. */
    private fun recordedSlots(state: CallDndPersistedState = persisted): List<Int> =
        state.activeSlots.ifEmpty { state.slots.map { it.slot } }
            .distinct()
            .sorted()

    private fun simLabel(): String =
        CallDndNotifications.simLabel(recordedSlots(), persisted.simSelection)

    private fun refreshAvailableSlots(): List<Pair<Int, Int?>> {
        val slots = CallDndShizukuClient.activeSlots()
        availableSlots = slots.map { it.first }
        reconcileRecordedSlots(slots)
        return slots
    }

    /**
     * A SIM moved to another slot while the restriction is on:
     * follow it by subscription id so the banner, page and
     * notification name the slot the card is actually in now.
     * The snapshot itself keeps the original slot; restore maps
     * by subscription id again at restore time. A card that is
     * gone keeps its recorded slot so the prompt still names it.
     */
    private fun reconcileRecordedSlots(active: List<Pair<Int, Int?>>) {
        if (persisted.state == CallDndFeatureState.Off ||
            persisted.slots.isEmpty()
        ) {
            return
        }
        val mapped = callDndRestoreSlotMapping(
            persisted.slots.map { it.slot to it.subscriptionId },
            active,
        )
        if (mapped.any { it == null }) return
        val current = mapped.filterNotNull().distinct().sorted()
        if (current != recordedSlots()) {
            update { it.copy(activeSlots = current) }
            appendLog(
                "sim moved slot, restriction now on slots=$current",
            )
        }
    }

    private fun appendLog(line: String) {
        val stamp =
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        update { state ->
            val merged = (state.log + "\n[$stamp] " + line).trim()
            state.copy(log = merged.takeLast(MAX_LOG_CHARS))
        }
    }

    /**
     * App start: restore reminder, alarm and overdue check. This
     * is also the force-stop recovery path: nothing can run while
     * force-stopped (alarms and notifications are gone), so the
     * next launch must re-arm or restore from the persisted
     * snapshot instead of assuming the old alarm still exists.
     */
    fun initialize(forceScheduleAlarm: Boolean = false) {
        // Restart (process start, force-stop recovery, app
        // update): the persisted verified claim predates the
        // restart and IMS may have re-registered meanwhile, so
        // clear it first — even when Shizuku is not ready to
        // read anything back. Keeping a stale true because
        // Shizuku is down would claim a block nobody verified.
        clearVerifiedAfterRestart("app start")
        refreshAvailableSlots()
        snapshot.value = toSnapshot(persisted)
        when (persisted.state) {
            CallDndFeatureState.On -> {
                if (isOverdue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    CallDndNotifications.showOngoing(persisted.autoOffAtMillis, simLabel())
                    scheduleAlarm(force = forceScheduleAlarm)
                    launchRestartReverify("app start")
                }
            }
            CallDndFeatureState.PendingRestore ->
                if (isOverdue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    CallDndNotifications.showRestorePrompt(simLabel())
                }
            else -> Unit
        }
    }

    /**
     * App updated while a restriction is recorded: updating can
     * cancel the alarm and the ongoing notification, so re-check
     * expiry, re-arm the alarm and re-post the reminder right
     * away instead of waiting for the user to open the app.
     */
    fun onPackageReplaced() {
        if (persisted.state != CallDndFeatureState.Off) {
            appendLog(
                "app updated with restriction recorded, " +
                    "re-checking alarm and reminder",
            )
        }
        initialize(forceScheduleAlarm = true)
    }

    /**
     * Reboot: alarms are gone, the deadline is not. Overdue
     * restores right away (Shizuku not ready lands in
     * pending-restore with the home banner naming the
     * blocker); not yet due stays On and re-arms the alarm
     * instead of dropping the timer into pending-restore
     * forever. No deadline keeps the pending prompt.
     */
    fun onBoot() {
        // Reboot is the restart most likely to have let IMS
        // re-register: clear the verified claim up front,
        // regardless of Shizuku readiness, then re-verify
        // per card below when the restriction stays On.
        clearVerifiedAfterRestart("device reboot")
        when (callDndBootAction(
            persisted.state, persisted.autoOffAtMillis,
            System.currentTimeMillis(),
        )) {
            CallDndBootAction.None -> Unit
            CallDndBootAction.RestoreNow -> {
                appendLog(
                    "device rebooted past auto-off deadline, " +
                        "restoring now",
                )
                scope.launch { restoreFromAlarm() }
            }
            CallDndBootAction.RearmAlarm -> {
                appendLog(
                    "device rebooted before auto-off deadline, " +
                        "alarm re-armed",
                )
                scheduleAlarm(force = true)
                CallDndNotifications.showOngoing(
                    persisted.autoOffAtMillis, simLabel(),
                )
                snapshot.value = toSnapshot(persisted)
                launchRestartReverify("device reboot")
            }
            CallDndBootAction.PromptPending -> {
                update {
                    it.copy(
                        state = CallDndFeatureState.PendingRestore,
                        imsVerifiedOff = null,
                    )
                }
                appendLog(
                    "device rebooted with restriction unrestored, " +
                        "pending restore",
                )
                CallDndNotifications.cancelOngoing()
                CallDndNotifications.showRestorePrompt(simLabel())
            }
        }
    }

    /**
     * Clears the persisted IMS-verified claim after a restart.
     * Runs synchronously and unconditionally (Shizuku ready or
     * not): the claim was verified before the restart, and
     * until a fresh per-card read-back it is unknown, not true.
     */
    private fun clearVerifiedAfterRestart(reason: String) {
        if (persisted.state == CallDndFeatureState.Off ||
            persisted.imsVerifiedOff == null
        ) {
            return
        }
        update { it.copy(imsVerifiedOff = null) }
        appendLog(
            "restart ($reason): ims verified claim cleared " +
                "until per-card read-back",
        )
    }

    @Volatile private var restartReverifyQueued: Boolean = false

    private fun launchRestartReverify(reason: String) {
        synchronized(this) {
            if (restartReverifyQueued) return
            restartReverifyQueued = true
        }
        scope.launch {
            mutex.withLock {
                synchronized(this@CallDndController) {
                    restartReverifyQueued = false
                }
                reverifyOnLocked(reason)
            }
        }
    }

    /**
     * Re-verifies an On restriction after a restart, per card:
     * read IMS registration back for every recorded SIM (in
     * the slot it occupies now), re-disable any card that
     * registered again or cannot be read, then read back again
     * with delayed re-reads. All cards explicitly not
     * registered restores the verified claim; anything else
     * (still registered, unreadable, recorded SIM gone,
     * re-disable failed) lands in PendingRestore rather than
     * claiming On. Shizuku not ready is the one stay-On exit:
     * verified stays cleared and the banner names the blocker,
     * and the next live read-back that finds a card registered
     * re-runs this.
     */
    private suspend fun reverifyOnLocked(reason: String) {
        if (persisted.state != CallDndFeatureState.On || isOverdue()) {
            return
        }
        if (CallDndShizukuClient.status() !=
            CallDndShizukuStatus.Ready
        ) {
            appendLog(
                "restart re-verify ($reason) deferred: Shizuku " +
                    "not ready, verified stays cleared",
            )
            snapshot.value = toSnapshot(persisted)
            return
        }
        val activeSlots = refreshAvailableSlots()
        val recorded = persisted.slots.ifEmpty {
            recordedSlots().map { slot ->
                CallDndSlotSnapshot(
                    slot = slot,
                    subscriptionId = activeSlots
                        .firstOrNull { it.first == slot }?.second,
                    originalMaskRaw = "",
                    originalMaskBinary = null,
                    imsPackage = null,
                )
            }
        }.distinctBy { it.slot to it.subscriptionId }
        if (recorded.isEmpty()) {
            failRestartReverify(
                reason, "no recorded slot snapshot", null,
            )
            return
        }
        val mapping = callDndRestoreSlotMapping(
            recorded.map { it.slot to it.subscriptionId },
            activeSlots,
        )
        val effective = recorded.zip(mapping)
        if (effective.any { it.second == null }) {
            appendLog(
                "restart re-verify ($reason): recorded SIM " +
                    "not active now, mapping=$mapping",
            )
            failRestartReverify(
                reason, "recorded SIM not active", null,
            )
            return
        }
        val currentSlots = effective.map { it.second!! }
        val allowUntagged = activeSlots.size <= 1
        var finalReadings: Map<Int, Boolean?> = emptyMap()
        var failure: String? = null
        try {
            CallDndShizukuClient.withCommandService(::appendLog) { session ->
                val initial = currentSlots.associateWith { slot ->
                    readImsRegistered(session, slot, allowUntagged)
                }
                appendLog(
                    "restart re-verify ($reason) per-card " +
                        "read-back: $initial",
                )
                val needing = callDndSlotsNeedingRedisable(initial)
                for (slot in needing) {
                    // Persist the attempt before judging it,
                    // like turn-on: a disable that took effect
                    // behind a non-zero exit still belongs to
                    // the recorded restriction.
                    update { state ->
                        state.copy(
                            slots = state.slots.map { saved ->
                                val current = effective
                                    .firstOrNull {
                                        it.first.slot == saved.slot
                                    }?.second
                                if (current == slot) {
                                    saved.copy(imsDisabled = true)
                                } else {
                                    saved
                                }
                            },
                        )
                    }
                    if (!session.execute(
                            "ims-disable", slot,
                        ).success
                    ) {
                        failure =
                            "ims re-disable failed on slot $slot"
                        appendLog(
                            "restart re-verify ($reason): $failure",
                        )
                    }
                }
                finalReadings = if (needing.isEmpty()) {
                    initial
                } else {
                    var readings = currentSlots.associateWith { slot ->
                        readImsRegistered(
                            session, slot, allowUntagged,
                        )
                    }
                    for (delayMs in IMS_REREAD_DELAYS_MS) {
                        if (callDndRestartVerifyOutcome(
                                true, readings,
                            ) ==
                            CallDndRestartVerifyOutcome
                                .StayOnVerified
                        ) {
                            break
                        }
                        if (!sleepBeforeReread(delayMs)) break
                        readings =
                            currentSlots.associateWith { slot ->
                                readImsRegistered(
                                    session, slot, allowUntagged,
                                )
                            }
                        appendLog(
                            "restart re-verify ($reason) " +
                                "re-read: $readings",
                        )
                    }
                    readings
                }
            }
        } catch (throwable: Throwable) {
            failure = "restart re-verify failed: " +
                (throwable.message
                    ?: throwable.javaClass.simpleName)
            appendLog("restart re-verify ($reason): $failure")
        }
        if (persisted.state != CallDndFeatureState.On) return
        val outcome = if (failure != null) {
            CallDndRestartVerifyOutcome.PendingRestore
        } else {
            callDndRestartVerifyOutcome(true, finalReadings)
        }
        when (outcome) {
            CallDndRestartVerifyOutcome.StayOnVerified -> {
                update {
                    it.copy(imsVerifiedOff = true, failures = emptyList())
                }
                appendLog(
                    "restart re-verify ($reason): every recorded " +
                        "card not registered, verified again; CS " +
                        "fallback may still ring",
                )
                CallDndNotifications.showOngoing(
                    persisted.autoOffAtMillis, simLabel(),
                )
            }
            CallDndRestartVerifyOutcome.StayOnUnverified ->
                appendLog(
                    "restart re-verify ($reason): unverified, " +
                        "staying on",
                )
            CallDndRestartVerifyOutcome.PendingRestore ->
                failRestartReverify(
                    reason,
                    failure
                        ?: "ims read-back did not confirm off " +
                        "after restart: $finalReadings",
                    callDndAggregateImsVerifiedOff(
                        finalReadings.values.toList(),
                    ),
                )
        }
    }

    /** Restart re-verification failure: honest PendingRestore. */
    private fun failRestartReverify(
        reason: String,
        failure: String,
        verifiedOff: Boolean?,
    ) {
        if (persisted.state != CallDndFeatureState.On) return
        update {
            it.copy(
                state = CallDndFeatureState.PendingRestore,
                imsVerifiedOff = verifiedOff,
                failures = listOf(failure),
            )
        }
        appendLog(
            "restart re-verify ($reason) failed: $failure, " +
                "pending restore",
        )
        CallDndNotifications.cancelOngoing()
        CallDndNotifications.showRestorePrompt(simLabel())
    }

    /**
     * Opening the app, returning to the foreground, and the
     * periodic page/home refresh all land here: refresh the
     * snapshot blockers (Shizuku, notification permission, SIM
     * slots) so the banner never shows stale state, restore
     * immediately when overdue, keep the alarm armed for the
     * current deadline and permission state, and re-post the
     * reminder when notification permission was just granted.
     */
    fun checkExpiredOnOpen() {
        val notificationsWereGranted =
            snapshot.value.notificationsGranted
        refreshAvailableSlots()
        snapshot.value = toSnapshot(persisted)
        if (!notificationsWereGranted &&
            snapshot.value.notificationsGranted
        ) {
            when (persisted.state) {
                CallDndFeatureState.On ->
                    CallDndNotifications.showOngoing(
                        persisted.autoOffAtMillis, simLabel(),
                    )
                CallDndFeatureState.PendingRestore ->
                    CallDndNotifications.showRestorePrompt(simLabel())
                else -> Unit
            }
        }
        refreshImsRegistration()
        if (
            persisted.state != CallDndFeatureState.On &&
                persisted.state != CallDndFeatureState.PendingRestore
        ) {
            return
        }
        if (isOverdue()) {
            scope.launch { restoreFromAlarm() }
        } else if (persisted.state == CallDndFeatureState.On) {
            // Idempotent: scheduleAlarm only actually re-schedules
            // when the deadline or the exact-alarm permission
            // changed, so a revoked permission falls back to the
            // inexact alarm and a granted one upgrades to exact,
            // without log spam on every refresh.
            scheduleAlarm()
        }
    }

    private fun isOverdue(): Boolean {
        val at = persisted.autoOffAtMillis ?: return false
        return System.currentTimeMillis() >= at
    }

    fun setSimSelection(selection: CallDndSimSelection) {
        // Locked while on or pending restore: restore must follow the
        // slots recorded at turn-on, never a changed choice.
        if (persisted.state != CallDndFeatureState.Off) return
        update { it.copy(simSelection = selection, selectedSlots = null) }
        appendLog("sim selection set to $selection slots=${selection.slots}")
    }

    /** Explicit slot choice, including eSIM slots beyond 0/1. */
    fun setSimSlots(slots: List<Int>) {
        if (persisted.state != CallDndFeatureState.Off) return
        val clean = slots.filter { it in 0..15 }.distinct().sorted()
        if (clean.isEmpty()) return
        val selection = when (clean) {
            listOf(0) -> CallDndSimSelection.Sim1
            listOf(1) -> CallDndSimSelection.Sim2
            else -> CallDndSimSelection.Both
        }
        update { it.copy(simSelection = selection, selectedSlots = clean) }
        appendLog("sim slots set to $clean")
    }

    fun setAutoOff(autoOff: CallDndAutoOff) {
        update { state ->
            val deadline = when (state.state) {
                // On: changing the tier restarts the countdown.
                CallDndFeatureState.On ->
                    autoOff.minutes?.let {
                        System.currentTimeMillis() + it * 60_000L
                    }
                // Pending restore is already owed; the tier only
                // applies to the next turn-on and must not cancel
                // or postpone the restore that is still pending.
                CallDndFeatureState.PendingRestore ->
                    state.autoOffAtMillis
                else -> null
            }
            state.copy(autoOff = autoOff, autoOffAtMillis = deadline)
        }
        if (persisted.state == CallDndFeatureState.On) {
            scheduleAlarm()
            CallDndNotifications.showOngoing(persisted.autoOffAtMillis, simLabel())
        }
    }

    fun markFirstConfirmSeen() {
        update { it.copy(firstConfirmSeen = true) }
    }

    suspend fun turnOn(): CallDndActionResult = mutex.withLock {
        when (persisted.state) {
            CallDndFeatureState.On ->
                return CallDndActionResult(true)
            CallDndFeatureState.PendingRestore ->
                return CallDndActionResult(false, CallDndActionError.PendingRestore)
            else -> Unit
        }
        if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
            return CallDndActionResult(false, CallDndActionError.ShizukuNotReady)
        }
        val allActiveSlots = refreshAvailableSlots()
        if (allActiveSlots.isEmpty()) {
            // No SIM, or slot info unavailable: existing logic aborts.
            appendLog("turn on aborted: no active SIM slot or slot info unavailable")
            return CallDndActionResult(false, CallDndActionError.NoSim)
        }
        val selection = persisted.simSelection
        // Only the selected slots are ever touched. A single
        // remaining SIM is never substituted for a removed
        // selected SIM: 选卡2、卡2拔了，不关卡1. Both means every
        // active slot, eSIM slots beyond 0/1 included.
        val wantedSlots = callDndTurnOnSlots(
            selection = selection,
            selectedSlots = persisted.selectedSlots,
            availableSlots = allActiveSlots.map { it.first },
        )
        val selectedSlots =
            allActiveSlots.filter { it.first in wantedSlots }
        if (selectedSlots.isEmpty()) {
            appendLog(
                "turn on aborted: selected SIM slot unavailable, " +
                    "selection=$selection " +
                    "selectedSlots=${persisted.selectedSlots} " +
                    "active=${allActiveSlots.map { it.first }}",
            )
            return CallDndActionResult(
                false, CallDndActionError.SelectedSimUnavailable,
            )
        }
        appendLog(
            "turn on requested, selection=$selection " +
                "slots=${selectedSlots.map { it.first }}",
        )
        try {
            CallDndShizukuClient.withCommandService(::appendLog) { session ->
                turnOnLocked(session, selectedSlots, allActiveSlots)
            }
        } catch (throwable: Throwable) {
            appendLog("turn on failed: ${throwable.message ?: throwable.javaClass.simpleName}")
            if (persisted.slots.isNotEmpty() || recordedSlots().isNotEmpty()) {
                update { it.copy(state = CallDndFeatureState.PendingRestore) }
                CallDndNotifications.showRestorePrompt(simLabel())
            }
            CallDndActionResult(false, CallDndActionError.CommandFailed)
        }
    }

    private fun turnOnLocked(
        session: CallDndShizukuClient.CommandSession,
        selectedSlots: List<Pair<Int, Int?>>,
        allActiveSlots: List<Pair<Int, Int?>>,
    ): CallDndActionResult {
        // An untagged global read-back token is unambiguous only
        // when the device has a single active SIM.
        val allowUntagged = allActiveSlots.size <= 1
        // 1. Snapshot the selected slots before any change,
        // including each slot's original IMS registration, so
        // restore can tell "back to how it was" from "still
        // stuck" for a card that never registered. Turning on
        // only disables IMS, so no network-type original is
        // needed for a new restriction; the mask fields stay for
        // restoring a restriction recorded by a beta build.
        val slots =
            selectedSlots.map { (slot, subscriptionId) ->
                CallDndSlotSnapshot(
                    slot = slot,
                    subscriptionId = subscriptionId,
                    originalMaskRaw = "",
                    originalMaskBinary = null,
                    imsPackage = null,
                    originalImsRegistered =
                        readImsRegistered(session, slot, allowUntagged),
                )
            }
        appendLog(
            "original ims registration: " +
                slots.joinToString { slot ->
                    "slot ${slot.slot}=${slot.originalImsRegistered}"
                },
        )

        // Persist the snapshot as pending before writing anything, so a
        // killed process still knows a restriction may be in place.
        update {
            it.copy(
                state = CallDndFeatureState.PendingRestore,
                maskRestoreRequired = false,
                activeSlots = slots.map { slot -> slot.slot },
                slots = slots,
                failures = emptyList(),
                imsVerifiedOff = null,
            )
        }

        // 2. Enable: IMS off per selected slot. Every attempted
        // slot joins the rollback list before its result is
        // judged: a disable that took effect but returned a
        // non-zero exit must still be rolled back, never left
        // disabled behind a false Off.
        val attempted = mutableListOf<CallDndSlotSnapshot>()
        var failure: String? = null
        for (slot in slots) {
            attempted += slot.copy(imsDisabled = true)
            val ims = session.execute("ims-disable", slot.slot)
            update { state ->
                state.copy(
                    slots =
                        state.slots.map { saved ->
                            attempted.firstOrNull {
                                it.slot == saved.slot
                            } ?: saved
                        },
                )
            }
            if (!ims.success) {
                failure = "ims disable failed on slot ${slot.slot}"
                break
            }
        }

        // 3. Read IMS registration back per slot, with delayed
        // re-reads because deregistration is asynchronous. The
        // turn-on only counts when every selected slot reads
        // back explicitly not registered: a still-registered or
        // unreadable slot is not a success to report, it rolls
        // back. Even a verified IMS-off is never a full block;
        // CS fallback is untouched and may still ring.
        if (failure == null) {
            val verifiedOff = readImsVerifiedOffWithRetries(
                session, slots.map { it.slot }, allowUntagged,
            )
            if (verifiedOff == true) {
                appendLog(
                    "ims read-back: every selected slot not " +
                        "registered; CS fallback calls may still " +
                        "come through, not fully blocked",
                )
            } else {
                failure =
                    "ims read-back did not confirm off " +
                        "(verifiedOff=$verifiedOff)"
            }
        }

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rolledBack =
                restoreSlots(session, attempted, allActiveSlots)
                    .second.isEmpty()
            return if (rolledBack) {
                update {
                    it.copy(
                        state = CallDndFeatureState.Off,
                        maskRestoreRequired = false,
                        activeSlots = emptyList(),
                        slots = emptyList(),
                        autoOffAtMillis = null,
                        enabledAtMillis = null,
                        imsVerifiedOff = null,
                    )
                }
                appendLog("rollback complete, state off")
                CallDndActionResult(false, CallDndActionError.CommandFailed)
            } else {
                update {
                    it.copy(
                        state = CallDndFeatureState.PendingRestore,
                        failures = listOf(failure),
                    )
                }
                CallDndNotifications.showRestorePrompt(simLabel())
                CallDndActionResult(false, CallDndActionError.RestoreFailed)
            }
        }

        val now = System.currentTimeMillis()
        val deadline = persisted.autoOff.minutes?.let { now + it * 60_000L }
        update {
            it.copy(
                state = CallDndFeatureState.On,
                enabledAtMillis = now,
                autoOffAtMillis = deadline,
                failures = emptyList(),
                imsVerifiedOff = true,
            )
        }
        scheduleAlarm()
        CallDndNotifications.showOngoing(deadline, simLabel())
        appendLog("turned on, autoOff=${persisted.autoOff} deadline=$deadline")
        return CallDndActionResult(true)
    }

    /**
     * One slot's IMS registration: true = registered,
     * false = not registered, null = unreadable. The slot tag
     * in the command output is re-checked here, so another
     * card's token can never decide this card's state.
     */
    private fun readImsRegistered(
        session: CallDndShizukuClient.CommandSession,
        slot: Int,
        allowUntagged: Boolean,
    ): Boolean? {
        val result = session.execute(
            "ims-registration",
            slot,
            if (allowUntagged) "global-ok" else null,
        )
        if (result.stdout.isBlank()) return null
        return callDndParseImsRegistered(
            result.stdout, slot, allowUntagged,
        )
    }

    /**
     * Aggregated verified-off across slots: true only when
     * every slot read back not registered, false when any is
     * still registered, null when some slot is unreadable.
     */
    private fun readImsVerifiedOff(
        session: CallDndShizukuClient.CommandSession,
        slots: List<Int>,
        allowUntagged: Boolean,
    ): Boolean? = callDndAggregateImsVerifiedOff(
        slots.distinct().map { slot ->
            readImsRegistered(session, slot, allowUntagged)
        },
    )

    /**
     * Verified-off with delayed re-reads: deregistration lags
     * the disable command, so a still-registered or unreadable
     * first reading is re-read before the turn-on is judged.
     */
    private fun readImsVerifiedOffWithRetries(
        session: CallDndShizukuClient.CommandSession,
        slots: List<Int>,
        allowUntagged: Boolean,
    ): Boolean? {
        var verifiedOff =
            readImsVerifiedOff(session, slots, allowUntagged)
        for (delayMs in IMS_REREAD_DELAYS_MS) {
            if (verifiedOff == true) break
            if (!sleepBeforeReread(delayMs)) break
            verifiedOff =
                readImsVerifiedOff(session, slots, allowUntagged)
            appendLog(
                "ims read-back re-read: verifiedOff=$verifiedOff",
            )
        }
        return verifiedOff
    }

    /**
     * Sleeps on the command IO thread under the feature mutex,
     * like every other turn-on/restore step. An interrupt is
     * restored, not swallowed: later blocking steps then fail
     * fast and the slot stays unconfirmed instead of being
     * reported as verified.
     */
    private fun sleepBeforeReread(delayMs: Long): Boolean =
        try {
            Thread.sleep(delayMs)
            true
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

    @Volatile private var lastImsReadBackAt: Long = 0L

    /**
     * Live read-back while the page is open (throttled): refresh
     * the IMS verification from the system instead of showing the
     * turn-on snapshot forever.
     */
    private fun refreshImsRegistration() {
        if (
            persisted.state != CallDndFeatureState.On &&
                persisted.state != CallDndFeatureState.PendingRestore
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastImsReadBackAt < IMS_READBACK_THROTTLE_MS) return
        lastImsReadBackAt = now
        scope.launch {
            mutex.withLock {
                if (
                    persisted.state != CallDndFeatureState.On &&
                        persisted.state !=
                        CallDndFeatureState.PendingRestore
                ) {
                    return@withLock
                }
                if (CallDndShizukuClient.status() !=
                    CallDndShizukuStatus.Ready
                ) {
                    return@withLock
                }
                val active = refreshAvailableSlots()
                val slots = recordedSlots().ifEmpty { listOf(0) }
                val verifiedOff = runCatching {
                    CallDndShizukuClient.withCommandService(
                        log = {},
                    ) { session ->
                        readImsVerifiedOff(
                            session, slots, active.size <= 1,
                        )
                    }
                }.getOrNull()
                if (verifiedOff != persisted.imsVerifiedOff) {
                    update { it.copy(imsVerifiedOff = verifiedOff) }
                    appendLog(
                        "ims read-back refreshed: " +
                            "verifiedOff=$verifiedOff",
                    )
                }
                // A card registered again while On (reboot let
                // IMS back and Shizuku only became ready later,
                // or IMS was re-enabled outside): re-disable it
                // through the restart re-verification instead of
                // only flipping the verified flag to false and
                // leaving calls ringing behind an On state.
                if (persisted.state == CallDndFeatureState.On &&
                    verifiedOff == false
                ) {
                    launchRestartReverify("ims registered again")
                }
            }
        }
    }

    /** Normal turn-off, emergency restore and alarm expiry share this. */
    suspend fun restore(): CallDndActionResult = mutex.withLock { restoreLocked() }

    /**
     * Auto-off alarm firing. [intentDeadline] is the deadline the
     * alarm was armed for, carried in the intent so an early or
     * stale firing is recognisable in the log. Firing before the
     * current deadline never restores early and never drops the
     * auto-off: it re-arms for the real deadline.
     */
    suspend fun restoreFromAlarm(intentDeadline: Long? = null) {
        val label = simLabel()
        var attempted = false
        val result = mutex.withLock {
            when (callDndAlarmAction(
                persisted.state,
                persisted.autoOffAtMillis,
                System.currentTimeMillis(),
            )) {
                CallDndAlarmAction.Ignore -> {
                    appendLog(
                        "auto-off alarm ignored, state=" +
                            "${persisted.state} " +
                            "intentDeadline=$intentDeadline",
                    )
                    if (persisted.state ==
                        CallDndFeatureState.On
                    ) {
                        cancelAlarm()
                    }
                    CallDndActionResult(true)
                }
                CallDndAlarmAction.RearmAlarm -> {
                    appendLog(
                        "auto-off alarm fired early or stale, " +
                            "intentDeadline=$intentDeadline " +
                            "deadline=${persisted.autoOffAtMillis}, " +
                            "re-arming instead of restoring early",
                    )
                    scheduleAlarm(force = true)
                    CallDndNotifications.showOngoing(
                        persisted.autoOffAtMillis, simLabel(),
                    )
                    CallDndActionResult(true)
                }
                CallDndAlarmAction.RestoreNow -> {
                    attempted = true
                    appendLog("auto turn-off due, restoring")
                    restoreLocked()
                }
            }
        }
        if (attempted) {
            CallDndNotifications.showRestoreResult(result.success, label)
        }
    }

    private suspend fun restoreLocked(): CallDndActionResult {
        val wasOff = persisted.state == CallDndFeatureState.Off
        if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
            if (!wasOff) {
                update { it.copy(state = CallDndFeatureState.PendingRestore) }
                CallDndNotifications.showRestorePrompt(simLabel())
            }
            appendLog(
                if (wasOff) {
                    "emergency restore blocked: Shizuku not ready"
                } else {
                    "restore blocked: Shizuku not ready, pending restore"
                },
            )
            return CallDndActionResult(false, CallDndActionError.ShizukuNotReady)
        }
        // Restore follows the SIMs recorded at turn-on, never the
        // current choice, and finds each one by subscription id
        // in whatever slot it occupies now. A missing snapshot
        // still gets an IMS enable attempt per recorded slot; a
        // required mask restore then fails honestly instead of
        // pretending.
        val recorded = recordedSlots()
        val activeSlots = refreshAvailableSlots()
        val slots =
            if (wasOff) {
                // Emergency restore stays available while off: force IMS
                // back on for every active SIM, not only the selected
                // ones, even when no restriction is recorded. The
                // stuck card may be the one that is not selected now.
                activeSlots.map { (slot, subscriptionId) ->
                    CallDndSlotSnapshot(
                        slot = slot,
                        subscriptionId = subscriptionId,
                        originalMaskRaw = "",
                        originalMaskBinary = null,
                        imsPackage = null,
                    )
                }
            } else {
                persisted.slots.ifEmpty {
                    // No snapshot (damaged state file): enabling
                    // IMS on every active SIM is the safe real
                    // recovery attempt; with no active SIM the
                    // force-clear exit below remains.
                    val fallbackSlots = recorded.ifEmpty {
                        activeSlots.map { it.first }
                    }
                    fallbackSlots.map { slot ->
                        CallDndSlotSnapshot(
                            slot = slot,
                            subscriptionId = activeSlots
                                .firstOrNull { it.first == slot }
                                ?.second,
                            originalMaskRaw = "",
                            originalMaskBinary = null,
                            imsPackage = null,
                        )
                    }
                }
            }
        if (slots.isEmpty()) {
            if (wasOff) {
                appendLog("emergency restore blocked: no active SIM slot")
                return CallDndActionResult(false, CallDndActionError.NoSim)
            }
            update { it.copy(state = CallDndFeatureState.PendingRestore) }
            appendLog("restore blocked: no recorded slot snapshot, pending restore")
            CallDndNotifications.showRestorePrompt(simLabel())
            return CallDndActionResult(false, CallDndActionError.RestoreFailed)
        }
        if (wasOff) {
            // Persist pending-restore with the forced-restore
            // slots BEFORE running commands: if the process is
            // killed mid-emergency-restore, the next start finds
            // the trace and prompts to restore instead of
            // pretending nothing happened.
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    maskRestoreRequired = false,
                    activeSlots = slots.map { slot -> slot.slot },
                    slots = slots,
                    failures = emptyList(),
                )
            }
            appendLog(
                "emergency restore started, slots=" +
                    slots.map { it.slot },
            )
        }
        appendLog("restore requested, slots=${slots.map { it.slot }}")
        val (restoredSlots, failedSlots) =
            try {
                CallDndShizukuClient.withCommandService(::appendLog) { session ->
                    restoreSlots(session, slots, activeSlots)
                }
            } catch (throwable: Throwable) {
                appendLog(
                    "restore failed: ${throwable.message ?: throwable.javaClass.simpleName}",
                )
                emptyList<Int>() to slots.map { it.slot }
            }
        return if (failedSlots.isEmpty()) {
            cancelAlarm()
            update {
                it.copy(
                    state = CallDndFeatureState.Off,
                    maskRestoreRequired = false,
                    activeSlots = emptyList(),
                    slots = emptyList(),
                    autoOffAtMillis = null,
                    enabledAtMillis = null,
                    failures = emptyList(),
                    imsVerifiedOff = null,
                )
            }
            CallDndNotifications.cancelOngoing()
            appendLog("restored slots=$restoredSlots, state off")
            CallDndActionResult(true, restoredSlots = restoredSlots)
        } else {
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf("restore incomplete"),
                )
            }
            CallDndNotifications.showRestorePrompt(simLabel())
            appendLog(
                "restore incomplete, restored=$restoredSlots failed=$failedSlots",
            )
            CallDndActionResult(
                false,
                CallDndActionError.RestoreFailed,
                restoredSlots = restoredSlots,
                failedSlots = failedSlots,
            )
        }
    }

    /**
     * Force-clear exit for a pending restore that cannot finish:
     * damaged state record, SIM removed, restore keeps failing.
     * Clears only this feature's record (no app-data clear, no
     * phone setting changed), so the feature is usable again
     * instead of bricked in pending-restore. Needs no Shizuku.
     */
    suspend fun forceClearPendingRestore(): Boolean = mutex.withLock {
        if (!callDndForceClearAllowed(persisted.state)) {
            return@withLock false
        }
        cancelAlarm()
        update {
            it.copy(
                state = CallDndFeatureState.Off,
                maskRestoreRequired = false,
                activeSlots = emptyList(),
                slots = emptyList(),
                autoOffAtMillis = null,
                enabledAtMillis = null,
                failures = emptyList(),
                imsVerifiedOff = null,
            )
        }
        runCatching { CallDndNotifications.cancelOngoing() }
        runCatching { CallDndNotifications.cancelRestorePrompt() }
        appendLog(
            "pending restore record force-cleared by user; " +
                "no phone setting was changed",
        )
        true
    }

    /**
     * Restores every recorded SIM, continuing past individual
     * failures. Each SIM is restored in the slot it occupies now
     * (mapped by subscription id from [activeSlots]); a recorded
     * SIM that is no longer active fails honestly and the card
     * now sitting in its old slot is never touched. Returns the
     * restored recorded slots to the failed recorded slots; a
     * slot counts as restored only when every required command
     * for it succeeded, any required mask read-back matches the
     * snapshot original, and the IMS read-back confirms restore
     * against the snapshot's original registration.
     */
    private fun restoreSlots(
        session: CallDndShizukuClient.CommandSession,
        slots: List<CallDndSlotSnapshot>,
        activeSlots: List<Pair<Int, Int?>>,
    ): Pair<List<Int>, List<Int>> {
        val distinctSlots =
            slots.distinctBy { it.slot to it.subscriptionId }
        val mapping = callDndRestoreSlotMapping(
            distinctSlots.map { it.slot to it.subscriptionId },
            activeSlots,
        )
        val effective = distinctSlots.zip(mapping)
        // Only a beta-recorded restriction changed the network
        // types; a new turn-on never does, so its restore skips
        // the mask. The per-slot snapshot mark is authoritative:
        // one slot's mark must not force a mask restore (with an
        // unknown original) onto the other card. The global flag
        // only covers legacy records where no slot is marked.
        val legacyMaskRestore = persisted.maskRestoreRequired &&
            distinctSlots.none { it.maskChanged }
        fun maskRequired(slot: CallDndSlotSnapshot): Boolean =
            slot.maskChanged || legacyMaskRestore

        val failed = mutableSetOf<Int>()
        val commandOk = mutableSetOf<Int>()
        for ((slot, currentSlot) in effective) {
            if (currentSlot == null) {
                appendLog(
                    "slot ${slot.slot} subscription " +
                        "${slot.subscriptionId} is not active now " +
                        "(removed, swapped out, or ambiguous); " +
                        "not touching the card in that slot",
                )
                failed += slot.slot
                continue
            }
            if (currentSlot != slot.slot) {
                appendLog(
                    "sim from slot ${slot.slot} is now in slot " +
                        "$currentSlot, restoring it there",
                )
            }
            var slotOk = true
            // Old snapshots only: this build never disables packages.
            for (pkg in slot.disabledPackages) {
                if (!session.execute(
                        "pm-enable", currentSlot, pkg,
                    ).success
                ) {
                    slotOk = false
                }
            }
            if (maskRequired(slot)) {
                val original = slot.originalMaskBinary
                if (original == null) {
                    appendLog(
                        "slot ${slot.slot} original mask unknown, " +
                            "cannot restore mask",
                    )
                    slotOk = false
                } else if (!session.execute(
                        "set-mask", currentSlot, original,
                    ).success
                ) {
                    slotOk = false
                }
            }
            if (!session.execute(
                    "ims-enable", currentSlot,
                ).success
            ) {
                slotOk = false
            }
            if (slotOk) {
                commandOk += slot.slot
            } else {
                failed += slot.slot
            }
        }
        // Mask read-back against the snapshot original, per slot
        // that actually had its mask changed.
        for ((slot, currentSlot) in effective) {
            if (currentSlot == null || !maskRequired(slot)) continue
            val original = slot.originalMaskBinary
            if (original == null) {
                failed += slot.slot
                continue
            }
            val readBack = session.execute("get-mask", currentSlot)
            val parsed = NetworkMask.parse(readBack.stdout.trim())
            if (parsed == null ||
                !NetworkMask.sameTypes(parsed, original)
            ) {
                appendLog(
                    "mask restore verify mismatch on slot " +
                        "${slot.slot} (now slot $currentSlot)",
                )
                failed += slot.slot
            }
        }
        // IMS 回读：命令成功不算恢复完。注册是异步的，明确未注册
        // 和读不到都延迟复读，不是一读未注册就判失败；原本就没
        // 注册的卡（快照 originalImsRegistered=false）启用命令
        // 成功即回到原状，不要求它注册出一个原本没有的状态。
        // 原本注册着或原始状态不明的卡，没有一次读到已注册就
        // 落 PendingRestore，绝不把读不到假报成已恢复。
        val allowUntagged = activeSlots.size <= 1
        val toConfirm = effective.filter { (slot, currentSlot) ->
            currentSlot != null && slot.slot in commandOk &&
                slot.slot !in failed
        }
        val readings = mutableMapOf<Int, MutableList<Boolean?>>()
        var attempt = 0
        while (true) {
            for ((slot, currentSlot) in toConfirm) {
                val confirmed = callDndImsRestoreConfirmed(
                    slot.originalImsRegistered,
                    readings[slot.slot].orEmpty(),
                )
                if (attempt > 0 && confirmed) continue
                readings.getOrPut(slot.slot) { mutableListOf() } +=
                    readImsRegistered(
                        session, currentSlot!!, allowUntagged,
                    )
            }
            val unconfirmed = toConfirm.filter { (slot, _) ->
                !callDndImsRestoreConfirmed(
                    slot.originalImsRegistered,
                    readings[slot.slot].orEmpty(),
                )
            }
            if (unconfirmed.isEmpty() ||
                attempt >= IMS_REREAD_DELAYS_MS.size
            ) {
                break
            }
            if (!sleepBeforeReread(IMS_REREAD_DELAYS_MS[attempt])) {
                break
            }
            attempt++
        }
        for ((slot, currentSlot) in toConfirm) {
            val slotReadings = readings[slot.slot].orEmpty()
            if (callDndImsRestoreConfirmed(
                    slot.originalImsRegistered, slotReadings,
                )
            ) {
                appendLog(
                    "ims read-back slot ${slot.slot} " +
                        "(now slot $currentSlot): restore " +
                        "confirmed, original=" +
                        "${slot.originalImsRegistered} " +
                        "readings=$slotReadings",
                )
            } else {
                appendLog(
                    "ims read-back slot ${slot.slot} " +
                        "(now slot $currentSlot): restore " +
                        "unconfirmed, original=" +
                        "${slot.originalImsRegistered} " +
                        "readings=$slotReadings, pending restore " +
                        "(retry or force-clear)",
                )
                failed += slot.slot
            }
        }
        val allSlots =
            distinctSlots.map { it.slot }.distinct().sorted()
        return allSlots.filter { it !in failed } to
            allSlots.filter { it in failed }
    }

    // ---- Exact alarm auto turn-off ----

    fun exactAlarmGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = app.getSystemService(AlarmManager::class.java)
        return runCatching { manager.canScheduleExactAlarms() }.getOrDefault(false)
    }

    fun openExactAlarmSettings(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val intent =
            Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${app.packageName}"),
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    /**
     * Opens this app's notification settings: the fix entry for
     * a blocked ongoing/restore reminder. Falls back to the app
     * details page on ROMs without the notification screen.
     */
    fun openNotificationSettings(): Boolean {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { app.startActivity(intent) }.isSuccess) {
            return true
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${app.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(fallback) }.isSuccess
    }

    private fun alarmPendingIntent(deadline: Long?): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            ALARM_REQUEST_CODE,
            Intent(app, CallDndAutoOffReceiver::class.java)
                .setAction(CallDndAutoOffReceiver.ACTION_AUTO_OFF)
                .putExtra(
                    CallDndAutoOffReceiver.EXTRA_DEADLINE,
                    deadline ?: -1L,
                ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private var lastAlarmExact: Boolean? = null

    /**
     * Deadline + exact-permission state the current alarm was
     * armed for. Refresh paths call scheduleAlarm freely; it
     * only actually re-schedules when this key changes (or
     * [force] is set after boot/update/early firing, where the
     * old alarm may be gone even though the key looks the same),
     * so a revoked permission falls back to inexact, a granted
     * one upgrades to exact, and neither spams the log.
     */
    private var scheduledAlarmKey: Pair<Long, Boolean>? = null

    private fun scheduleAlarm(force: Boolean = false) {
        // Exact-alarm permission can be revoked between the check
        // and the schedule call (SecurityException), and the
        // service itself can be unavailable: never crash, fall
        // back to the inexact alarm, and opening the app still
        // checks expiry.
        runCatching {
            val manager = app.getSystemService(AlarmManager::class.java)
                ?: return
            val deadline = persisted.autoOffAtMillis
            if (persisted.state != CallDndFeatureState.On ||
                deadline == null
            ) {
                runCatching {
                    manager.cancel(alarmPendingIntent(deadline))
                }
                lastAlarmExact = null
                scheduledAlarmKey = null
                return
            }
            val key = deadline to exactAlarmGranted()
            if (!force && key == scheduledAlarmKey) return
            val exactScheduled = key.second &&
                runCatching {
                    manager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadline,
                        alarmPendingIntent(deadline),
                    )
                }.isSuccess
            if (exactScheduled) {
                lastAlarmExact = true
                scheduledAlarmKey = key
                appendLog("exact alarm scheduled at $deadline")
            } else {
                val inexactScheduled = runCatching {
                    manager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadline,
                        alarmPendingIntent(deadline),
                    )
                }.isSuccess
                lastAlarmExact = false
                // Only remember the key when an alarm really got
                // armed; a total failure retries on next refresh.
                scheduledAlarmKey =
                    if (inexactScheduled) key else null
                appendLog(
                    if (inexactScheduled) {
                        "exact alarm not granted, inexact fallback " +
                            "scheduled at $deadline"
                    } else {
                        "alarm scheduling failed; opening the app " +
                            "will check expiry"
                    },
                )
            }
            snapshot.value = toSnapshot(persisted)
        }
    }

    private fun cancelAlarm() {
        runCatching {
            app.getSystemService(AlarmManager::class.java)
                ?.cancel(alarmPendingIntent(persisted.autoOffAtMillis))
        }
        lastAlarmExact = null
        scheduledAlarmKey = null
    }

    private const val ALARM_REQUEST_CODE = 1201
    private const val MAX_LOG_CHARS = 30_000
    private const val IMS_READBACK_THROTTLE_MS = 60_000L

    /**
     * Waits before delayed IMS re-reads on turn-on and restore:
     * registration and deregistration both lag their commands,
     * so judgement waits through these re-reads instead of
     * trusting the first reading.
     */
    private val IMS_REREAD_DELAYS_MS = listOf(1_500L, 3_000L)
}
