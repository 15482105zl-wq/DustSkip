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
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.callDndBootAction
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.callDndTurnOnSlots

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
 *   never reported as success.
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
        return slots
    }

    private fun appendLog(line: String) {
        val stamp =
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        update { state ->
            val merged = (state.log + "\n[$stamp] " + line).trim()
            state.copy(log = merged.takeLast(MAX_LOG_CHARS))
        }
    }

    /** App start / update: restore reminder, alarm and overdue check. */
    fun initialize() {
        refreshAvailableSlots()
        snapshot.value = toSnapshot(persisted)
        when (persisted.state) {
            CallDndFeatureState.On -> {
                if (isOverdue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    CallDndNotifications.showOngoing(persisted.autoOffAtMillis, simLabel())
                    scheduleAlarm()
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
     * Reboot: alarms are gone, the deadline is not. Overdue
     * restores right away (Shizuku not ready lands in
     * pending-restore with the home banner naming the
     * blocker); not yet due stays On and re-arms the alarm
     * instead of dropping the timer into pending-restore
     * forever. No deadline keeps the pending prompt.
     */
    fun onBoot() {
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
                scheduleAlarm()
                CallDndNotifications.showOngoing(
                    persisted.autoOffAtMillis, simLabel(),
                )
                snapshot.value = toSnapshot(persisted)
            }
            CallDndBootAction.PromptPending -> {
                update {
                    it.copy(state = CallDndFeatureState.PendingRestore)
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

    fun checkExpiredOnOpen() {
        refreshAvailableSlots()
        snapshot.value = toSnapshot(persisted)
        refreshImsRegistration()
        if (
            persisted.state != CallDndFeatureState.On &&
                persisted.state != CallDndFeatureState.PendingRestore
        ) {
            return
        }
        if (isOverdue()) {
            scope.launch { restoreFromAlarm() }
        } else if (
            persisted.state == CallDndFeatureState.On &&
                lastAlarmExact != true
        ) {
            // Permission granted after the inexact fallback was
            // scheduled, or the process restarted and no alarm has
            // been scheduled in it yet (lastAlarmExact == null):
            // (re)schedule, which upgrades to an exact alarm.
            // Scheduling again is idempotent.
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
            val deadline =
                if (state.state == CallDndFeatureState.On) {
                    autoOff.minutes?.let { System.currentTimeMillis() + it * 60_000L }
                } else {
                    state.autoOffAtMillis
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
                turnOnLocked(session, selectedSlots)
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
    ): CallDndActionResult {
        // 1. Snapshot the selected slots before any change. Turning
        // on only disables IMS, so no network-type original is needed
        // for a new restriction; the mask fields stay for restoring a
        // restriction recorded by a beta build.
        val slots =
            selectedSlots.map { (slot, subscriptionId) ->
                CallDndSlotSnapshot(
                    slot = slot,
                    subscriptionId = subscriptionId,
                    originalMaskRaw = "",
                    originalMaskBinary = null,
                    imsPackage = null,
                )
            }

        // Persist the snapshot as pending before writing anything, so a
        // killed process still knows a restriction may be in place.
        update {
            it.copy(
                state = CallDndFeatureState.PendingRestore,
                maskRestoreRequired = false,
                activeSlots = slots.map { slot -> slot.slot },
                slots = slots,
                failures = emptyList(),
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

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rolledBack = restoreSlots(session, attempted).second.isEmpty()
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

        // 3. Read IMS registration back. Only IMS is turned off;
        // CS fallback is untouched, so even a verified IMS-off
        // is never reported as fully blocked. An unreadable or
        // still-registered read-back is recorded as such and the
        // page says 未全拦 instead of claiming 已拦.
        val verifiedOff = readImsVerifiedOff(session, slots.map { it.slot })
        appendLog(
            when (verifiedOff) {
                true ->
                    "ims read-back: not registered; CS fallback " +
                        "calls may still come through, not fully blocked"
                false ->
                    "ims read-back: still registered; calls are " +
                        "not fully blocked"
                null ->
                    "ims read-back: unreadable, unverified; calls " +
                        "may still come through, not fully blocked"
            },
        )

        val now = System.currentTimeMillis()
        val deadline = persisted.autoOff.minutes?.let { now + it * 60_000L }
        update {
            it.copy(
                state = CallDndFeatureState.On,
                enabledAtMillis = now,
                autoOffAtMillis = deadline,
                failures = emptyList(),
                imsVerifiedOff = verifiedOff,
            )
        }
        scheduleAlarm()
        CallDndNotifications.showOngoing(deadline, simLabel())
        appendLog("turned on, autoOff=${persisted.autoOff} deadline=$deadline")
        return CallDndActionResult(true)
    }

    /**
     * IMS registration read-back: true = not registered,
     * false = still registered, null = unreadable.
     */
    private fun readImsVerifiedOff(
        session: CallDndShizukuClient.CommandSession,
        slots: List<Int>,
    ): Boolean? {
        // 多卡逐卡按 slot 回读：任一卡还注册着就不算全关，
        // 全部明确未注册才算关，读不到如实返回 null。
        var sawNotRegistered = false
        for (slot in slots.distinct()) {
            val result = session.execute("ims-registration", slot)
            if (result.exitCode != 0 && result.stdout.isBlank()) continue
            when (callDndParseImsRegistered(result.stdout)) {
                true -> return false
                false -> sawNotRegistered = true
                null -> Unit
            }
        }
        return if (sawNotRegistered) true else null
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
                val slots = recordedSlots().ifEmpty { listOf(0) }
                val verifiedOff = runCatching {
                    CallDndShizukuClient.withCommandService(
                        log = {},
                    ) { session ->
                        readImsVerifiedOff(session, slots)
                    }
                }.getOrNull()
                if (verifiedOff != persisted.imsVerifiedOff) {
                    update { it.copy(imsVerifiedOff = verifiedOff) }
                    appendLog(
                        "ims read-back refreshed: " +
                            "verifiedOff=$verifiedOff",
                    )
                }
            }
        }
    }

    /** Normal turn-off, emergency restore and alarm expiry share this. */
    suspend fun restore(): CallDndActionResult = mutex.withLock { restoreLocked() }

    suspend fun restoreFromAlarm() {
        val label = simLabel()
        var attempted = false
        val result = mutex.withLock {
            if (
                (persisted.state != CallDndFeatureState.On &&
                    persisted.state != CallDndFeatureState.PendingRestore) ||
                    // Stale alarm from a previous turn-on: the user
                    // turned off and on again with a later
                    // deadline, so this firing must not restore
                    // the new restriction early.
                    (persisted.state == CallDndFeatureState.On &&
                        !isOverdue())
            ) {
                CallDndActionResult(true)
            } else {
                attempted = true
                appendLog("auto turn-off due, restoring")
                restoreLocked()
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
        // Restore follows the slots recorded at turn-on, never the
        // current choice. A missing snapshot still gets an IMS enable
        // attempt per recorded slot; a required mask restore then
        // fails honestly instead of pretending.
        val recorded = recordedSlots()
        val slots =
            if (wasOff) {
                // Emergency restore stays available while off: force IMS
                // back on for every active SIM, not only the selected
                // ones, even when no restriction is recorded. The
                // stuck card may be the one that is not selected now.
                refreshAvailableSlots().map { (slot, subscriptionId) ->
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
                        refreshAvailableSlots().map { it.first }
                    }
                    fallbackSlots.map { slot ->
                        CallDndSlotSnapshot(
                            slot = slot,
                            subscriptionId = null,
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
                    restoreSlots(session, slots)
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
     * Restores every slot, continuing past individual failures.
     * Returns the restored slots to the failed slots; a slot counts
     * as restored only when every required command for it succeeded
     * and any required mask read-back matches the snapshot original.
     */
    private fun restoreSlots(
        session: CallDndShizukuClient.CommandSession,
        slots: List<CallDndSlotSnapshot>,
    ): Pair<List<Int>, List<Int>> {
        // Only a beta-recorded restriction changed the network types;
        // a new turn-on never does, so its restore skips the mask.
        val restoreMask = persisted.maskRestoreRequired
        val failed = mutableSetOf<Int>()
        for (slot in slots) {
            var slotOk = true
            // Old snapshots only: this build never disables packages.
            for (pkg in slot.disabledPackages) {
                if (!session.execute("pm-enable", slot.slot, pkg).success) slotOk = false
            }
            if (restoreMask || slot.maskChanged) {
                val original = slot.originalMaskBinary
                if (original == null) {
                    appendLog("slot ${slot.slot} original mask unknown, cannot restore mask")
                    slotOk = false
                } else if (!session.execute("set-mask", slot.slot, original).success) {
                    slotOk = false
                }
            }
            if (!session.execute("ims-enable", slot.slot).success) slotOk = false
            if (!slotOk) failed += slot.slot
        }
        if (restoreMask || slots.any { it.maskChanged }) {
            for (slot in slots.filter { restoreMask || it.maskChanged }) {
                val original = slot.originalMaskBinary
                if (original == null) {
                    failed += slot.slot
                    continue
                }
                val readBack = session.execute("get-mask", slot.slot)
                val parsed = NetworkMask.parse(readBack.stdout.trim())
                if (parsed == null || !NetworkMask.sameTypes(parsed, original)) {
                    appendLog("mask restore verify mismatch on slot ${slot.slot}")
                    failed += slot.slot
                }
            }
        }
        // IMS 回读：命令成功不算恢复完，逐卡确认已重新注册。
        // 明确未注册的卡落失败；读不到（null）也不放行——先
        // 留下未确认痕迹，延迟复读一次，复读仍读不到同样落
        // 失败，上层进 PendingRestore（可重试、也有强制清除
        // 出口），绝不把读不到假报成已恢复。
        fun readRegistered(slot: Int): Boolean? {
            val result = session.execute("ims-registration", slot)
            return if (result.exitCode != 0 && result.stdout.isBlank()) {
                null
            } else {
                callDndParseImsRegistered(result.stdout)
            }
        }
        val unconfirmed = mutableListOf<Int>()
        for (slot in slots.distinctBy { it.slot }) {
            if (slot.slot in failed) continue
            when (val registered = readRegistered(slot.slot)) {
                false -> {
                    appendLog(
                        "ims read-back slot ${slot.slot}: " +
                            "not registered after restore",
                    )
                    failed += slot.slot
                }
                null -> {
                    appendLog(
                        "ims read-back slot ${slot.slot}: " +
                            "unreadable, restore unconfirmed, " +
                            "delayed re-read scheduled",
                    )
                    unconfirmed += slot.slot
                }
                true -> Unit
            }
        }
        if (unconfirmed.isNotEmpty()) {
            // Registration can lag the enable command; give it a
            // moment, then read the unconfirmed slots once more.
            // This runs on the command IO thread under the feature
            // mutex, like every other restore step.
            try {
                Thread.sleep(IMS_RESTORE_REREAD_DELAY_MS)
            } catch (interrupted: InterruptedException) {
                // Restore the interrupt flag the sleep cleared:
                // swallowing it would hide the interruption from
                // every later blocking step on this thread. With
                // the flag set, the re-read below fails fast
                // (its future.get throws at once), so the slot
                // stays unconfirmed and lands in pending restore
                // instead of a false 已恢复. Structure unchanged.
                Thread.currentThread().interrupt()
            }
            for (slot in unconfirmed) {
                val second = readRegistered(slot)
                if (callDndImsRestoreConfirmed(null, second)) {
                    appendLog(
                        "ims read-back slot $slot: registered " +
                            "on delayed re-read",
                    )
                } else {
                    appendLog(
                        "ims read-back slot $slot: still " +
                            (if (second == false) {
                                "not registered"
                            } else {
                                "unreadable"
                            }) +
                            " after delayed re-read, restore " +
                            "unconfirmed, pending restore " +
                            "(retry or force-clear)",
                    )
                    failed += slot
                }
            }
        }
        val allSlots = slots.map { it.slot }.distinct().sorted()
        return allSlots.filter { it !in failed } to allSlots.filter { it in failed }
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

    private fun alarmPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            ALARM_REQUEST_CODE,
            Intent(app, CallDndAutoOffReceiver::class.java)
                .setAction(CallDndAutoOffReceiver.ACTION_AUTO_OFF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private var lastAlarmExact: Boolean? = null

    private fun scheduleAlarm() {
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
                runCatching { manager.cancel(alarmPendingIntent()) }
                lastAlarmExact = null
                return
            }
            val exactScheduled = exactAlarmGranted() &&
                runCatching {
                    manager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadline,
                        alarmPendingIntent(),
                    )
                }.isSuccess
            if (exactScheduled) {
                lastAlarmExact = true
                appendLog("exact alarm scheduled at $deadline")
            } else {
                val inexactScheduled = runCatching {
                    manager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadline,
                        alarmPendingIntent(),
                    )
                }.isSuccess
                lastAlarmExact = false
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
                ?.cancel(alarmPendingIntent())
        }
        lastAlarmExact = null
    }

    private const val ALARM_REQUEST_CODE = 1201
    private const val MAX_LOG_CHARS = 30_000
    private const val IMS_READBACK_THROTTLE_MS = 60_000L

    /** Wait before the one delayed IMS re-read on restore. */
    private const val IMS_RESTORE_REREAD_DELAY_MS = 3_000L
}
