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
import li.gkd.app.ui.settings.CallDndActionError
import li.gkd.app.ui.settings.CallDndActionResult
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndUiSnapshot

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

    /** Reboot: alarms are gone and Shizuku is not running; only remind. */
    fun onBoot() {
        if (
            persisted.state == CallDndFeatureState.On ||
                persisted.state == CallDndFeatureState.PendingRestore
        ) {
            update { it.copy(state = CallDndFeatureState.PendingRestore) }
            appendLog("device rebooted with restriction unrestored, pending restore")
            CallDndNotifications.cancelOngoing()
            CallDndNotifications.showRestorePrompt(simLabel())
        }
    }

    fun checkExpiredOnOpen() {
        refreshAvailableSlots()
        snapshot.value = toSnapshot(persisted)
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
                exactAlarmGranted() &&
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
        update { it.copy(simSelection = selection) }
        appendLog("sim selection set to $selection slots=${selection.slots}")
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
        // A single active SIM is used as-is (the choice is hidden then);
        // with several, only the selected slots are ever touched.
        val selectedSlots =
            if (allActiveSlots.size == 1) {
                allActiveSlots
            } else {
                allActiveSlots.filter { it.first in selection.slots }
            }
        if (selectedSlots.isEmpty()) {
            appendLog(
                "turn on aborted: selected SIM slot unavailable, " +
                    "selection=$selection wanted=${selection.slots}",
            )
            return CallDndActionResult(false, CallDndActionError.NoSim)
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

        // 2. Enable: IMS off per selected slot.
        val changed = mutableListOf<CallDndSlotSnapshot>()
        var failure: String? = null
        for (slot in slots) {
            val ims = session.execute("ims-disable", slot.slot)
            if (!ims.success) {
                failure = "ims disable failed on slot ${slot.slot}"
                break
            }
            changed += slot.copy(imsDisabled = true)
            update { state ->
                state.copy(
                    slots =
                        state.slots.map { saved ->
                            changed.firstOrNull { it.slot == saved.slot } ?: saved
                        },
                )
            }
        }

        // 3. IMS registration cannot be read back per slot here; the
        // command results in the log are the record, nothing is
        // reported as verified beyond them.

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rolledBack = restoreSlots(session, changed).second.isEmpty()
            return if (rolledBack) {
                update {
                    it.copy(
                        state = CallDndFeatureState.Off,
                        maskRestoreRequired = false,
                        activeSlots = emptyList(),
                        slots = emptyList(),
                        autoOffAtMillis = null,
                        enabledAtMillis = null,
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
            )
        }
        scheduleAlarm()
        CallDndNotifications.showOngoing(deadline, simLabel())
        appendLog("turned on, autoOff=${persisted.autoOff} deadline=$deadline")
        return CallDndActionResult(true)
    }

    /** Normal turn-off, emergency restore and alarm expiry share this. */
    suspend fun restore(): CallDndActionResult = mutex.withLock { restoreLocked() }

    suspend fun restoreFromAlarm() {
        val label = simLabel()
        var attempted = false
        val result = mutex.withLock {
            if (
                persisted.state != CallDndFeatureState.On &&
                    persisted.state != CallDndFeatureState.PendingRestore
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
                    recorded.map { slot ->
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
            // Record the forced-restore slots before running commands,
            // so a failure lands in pending restore with a retry record.
            update {
                it.copy(
                    maskRestoreRequired = false,
                    activeSlots = slots.map { slot -> slot.slot },
                    slots = slots,
                    failures = emptyList(),
                )
            }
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
        val manager = app.getSystemService(AlarmManager::class.java)
        val deadline = persisted.autoOffAtMillis
        if (persisted.state != CallDndFeatureState.On || deadline == null) {
            manager.cancel(alarmPendingIntent())
            lastAlarmExact = null
            return
        }
        if (exactAlarmGranted()) {
            manager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                deadline,
                alarmPendingIntent(),
            )
            lastAlarmExact = true
            appendLog("exact alarm scheduled at $deadline")
        } else {
            // No exact-alarm permission: inexact fallback, never pretend
            // it is exact; opening the app also checks expiry.
            manager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                deadline,
                alarmPendingIntent(),
            )
            lastAlarmExact = false
            appendLog("exact alarm not granted, inexact fallback scheduled at $deadline")
        }
        snapshot.value = toSnapshot(persisted)
    }

    private fun cancelAlarm() {
        app.getSystemService(AlarmManager::class.java).cancel(alarmPendingIntent())
        lastAlarmExact = null
    }

    private const val ALARM_REQUEST_CODE = 1201
    private const val MAX_LOG_CHARS = 30_000
}
