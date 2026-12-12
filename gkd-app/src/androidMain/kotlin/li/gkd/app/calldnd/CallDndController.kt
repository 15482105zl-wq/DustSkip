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
import li.gkd.app.ui.settings.CallDndMode
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.CallDndUiSnapshot

/**
 * State machine for call do-not-disturb: Off / On / PendingRestore.
 *
 * Rules that must not be weakened:
 * - Snapshot is persisted before any phone state changes.
 * - A tier (default) only disables IMS per active slot. B tier adds
 *   LTE-only and must pass the mask self-check first: read the original
 *   name list, convert to a binary mask, write it back unchanged, read
 *   again and compare. Any mismatch blocks enabling.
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

    val snapshot: StateFlow<CallDndUiSnapshot>
        field = MutableStateFlow(toSnapshot(persisted))

    private fun toSnapshot(state: CallDndPersistedState): CallDndUiSnapshot =
        CallDndUiSnapshot(
            state = state.state,
            mode = state.mode,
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
        snapshot.value = toSnapshot(persisted)
        when (persisted.state) {
            CallDndFeatureState.On -> {
                if (isOverdue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    CallDndNotifications.showOngoing(persisted.autoOffAtMillis)
                    scheduleAlarm()
                }
            }
            CallDndFeatureState.PendingRestore -> CallDndNotifications.showRestorePrompt()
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
            CallDndNotifications.showRestorePrompt()
        }
    }

    fun checkExpiredOnOpen() {
        snapshot.value = toSnapshot(persisted)
        if (persisted.state != CallDndFeatureState.On) return
        if (isOverdue()) {
            scope.launch { restoreFromAlarm() }
        } else if (exactAlarmGranted() && lastAlarmExact == false) {
            // Permission granted after the inexact fallback was scheduled:
            // replace it with an exact alarm.
            scheduleAlarm()
        }
    }

    private fun isOverdue(): Boolean {
        val at = persisted.autoOffAtMillis ?: return false
        return System.currentTimeMillis() >= at
    }

    fun setMode(mode: CallDndMode) {
        // BETA ONLY experiment option; the active tier never changes mid-on.
        if (persisted.state != CallDndFeatureState.Off) return
        update { it.copy(mode = mode) }
        appendLog("experiment mode set to $mode (beta only)")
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
            CallDndNotifications.showOngoing(persisted.autoOffAtMillis)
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
        val activeSlots = CallDndShizukuClient.activeSlots()
        if (activeSlots.isEmpty()) {
            appendLog("turn on aborted: no active SIM slot")
            return CallDndActionResult(false, CallDndActionError.NoSim)
        }
        val mode = persisted.mode
        appendLog("turn on requested, mode=$mode slots=${activeSlots.map { it.first }}")
        try {
            CallDndShizukuClient.withCommandService(::appendLog) { session ->
                turnOnLocked(session, activeSlots, mode)
            }
        } catch (throwable: Throwable) {
            appendLog("turn on failed: ${throwable.message ?: throwable.javaClass.simpleName}")
            if (persisted.slots.isNotEmpty()) {
                update { it.copy(state = CallDndFeatureState.PendingRestore) }
                CallDndNotifications.showRestorePrompt()
            }
            CallDndActionResult(false, CallDndActionError.CommandFailed)
        }
    }

    private fun turnOnLocked(
        session: CallDndShizukuClient.CommandSession,
        activeSlots: List<Pair<Int, Int?>>,
        mode: CallDndMode,
    ): CallDndActionResult {
        // 1. Snapshot (read-only) before any change.
        val slots =
            activeSlots.map { (slot, subscriptionId) ->
                val maskResult = session.execute("get-mask", slot)
                val maskRaw = maskResult.stdout.trim()
                val devicePackage =
                    session.execute("get-ims-service-device", slot).stdout.trim()
                val carrierPackage =
                    session.execute("get-ims-service-carrier", slot).stdout.trim()
                CallDndSlotSnapshot(
                    slot = slot,
                    subscriptionId = subscriptionId,
                    originalMaskRaw = maskRaw,
                    originalMaskBinary = NetworkMask.parse(maskRaw),
                    imsPackage =
                        listOf(devicePackage, carrierPackage)
                            .firstOrNull { it.isNotEmpty() && PACKAGE_LIKE.matches(it) },
                )
            }
        if (mode == CallDndMode.B && slots.any { it.originalMaskBinary == null }) {
            appendLog("self-check aborted: original mask unreadable, not enabling")
            return CallDndActionResult(false, CallDndActionError.SelfCheckFailed)
        }

        // Persist the snapshot as pending before writing anything, so a
        // killed process still knows a restriction may be in place.
        update {
            it.copy(
                state = CallDndFeatureState.PendingRestore,
                activeMode = mode,
                slots = slots,
                failures = emptyList(),
            )
        }

        // 2. B tier self-check: write the converted original back
        // unchanged, read again, compare network types.
        if (mode == CallDndMode.B) {
            for (slot in slots) {
                val original = requireNotNull(slot.originalMaskBinary)
                val write = session.execute("set-mask", slot.slot, original)
                if (!write.success) {
                    appendLog("self-check write failed on slot ${slot.slot}, pending restore")
                    return CallDndActionResult(false, CallDndActionError.SelfCheckFailed)
                }
                val readBack = session.execute("get-mask", slot.slot)
                val parsed = NetworkMask.parse(readBack.stdout.trim())
                if (parsed == null || !NetworkMask.sameTypes(parsed, original)) {
                    appendLog(
                        "self-check mismatch on slot ${slot.slot}: " +
                            "wrote $original read ${readBack.stdout.trim()}, not enabling",
                    )
                    CallDndNotifications.showRestorePrompt()
                    return CallDndActionResult(false, CallDndActionError.SelfCheckFailed)
                }
                appendLog("self-check passed on slot ${slot.slot}")
            }
        }

        // 3. Enable: A = IMS off per slot; B adds LTE-only.
        val changed = mutableListOf<CallDndSlotSnapshot>()
        var failure: String? = null
        for (slot in slots) {
            val ims = session.execute("ims-disable", slot.slot)
            if (!ims.success) {
                failure = "ims disable failed on slot ${slot.slot}"
                break
            }
            var current = slot.copy(imsDisabled = true)
            changed += current
            if (mode == CallDndMode.B) {
                val mask = session.execute("set-mask", slot.slot, NetworkMask.LTE_ONLY)
                if (!mask.success) {
                    failure = "set LTE-only mask failed on slot ${slot.slot}"
                    break
                }
                current = current.copy(maskChanged = true)
                changed[changed.lastIndex] = current
            }
            update { state ->
                state.copy(
                    slots =
                        state.slots.map { saved ->
                            changed.firstOrNull { it.slot == saved.slot } ?: saved
                        },
                )
            }
        }

        // 4. Verify what can be read back; log the rest as unverified.
        if (failure == null && mode == CallDndMode.B) {
            for (slot in slots) {
                val readBack = session.execute("get-mask", slot.slot)
                val parsed = NetworkMask.parse(readBack.stdout.trim())
                if (parsed == null || !NetworkMask.sameTypes(parsed, NetworkMask.LTE_ONLY)) {
                    failure = "LTE-only verify mismatch on slot ${slot.slot}"
                    break
                }
            }
        }
        if (failure == null) {
            val registration = session.execute("ims-registration")
            if (registration.stdout.isBlank()) {
                appendLog("IMS registration state unverified: no readable token")
            } else {
                appendLog("IMS registration tokens after enable: ${registration.stdout.trim()}")
            }
        }

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rolledBack = restoreSlots(session, changed, mode)
            return if (rolledBack) {
                update {
                    it.copy(
                        state = CallDndFeatureState.Off,
                        activeMode = null,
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
                CallDndNotifications.showRestorePrompt()
                CallDndActionResult(false, CallDndActionError.RestoreFailed)
            }
        }

        val deadline =
            persisted.autoOff.minutes?.let { System.currentTimeMillis() + it * 60_000L }
        update {
            it.copy(
                state = CallDndFeatureState.On,
                enabledAtMillis = System.currentTimeMillis(),
                autoOffAtMillis = deadline,
                failures = emptyList(),
            )
        }
        scheduleAlarm()
        CallDndNotifications.showOngoing(deadline)
        appendLog("turned on, mode=$mode autoOff=${persisted.autoOff} deadline=$deadline")
        return CallDndActionResult(true)
    }

    /** Normal turn-off, emergency restore and alarm expiry share this. */
    suspend fun restore(): CallDndActionResult = mutex.withLock { restoreLocked() }

    suspend fun restoreFromAlarm() {
        val result = mutex.withLock {
            if (persisted.state != CallDndFeatureState.On) {
                CallDndActionResult(true)
            } else {
                appendLog("auto turn-off due, restoring")
                restoreLocked()
            }
        }
        if (persisted.state != CallDndFeatureState.On) {
            CallDndNotifications.showRestoreResult(result.success)
        }
    }

    private suspend fun restoreLocked(): CallDndActionResult {
        if (persisted.state == CallDndFeatureState.Off) {
            return CallDndActionResult(true)
        }
        if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
            update { it.copy(state = CallDndFeatureState.PendingRestore) }
            appendLog("restore blocked: Shizuku not ready, pending restore")
            CallDndNotifications.showRestorePrompt()
            return CallDndActionResult(false, CallDndActionError.ShizukuNotReady)
        }
        val mode = persisted.activeMode ?: persisted.mode
        val slots = persisted.slots
        appendLog("restore requested, mode=$mode slots=${slots.map { it.slot }}")
        val success =
            try {
                CallDndShizukuClient.withCommandService(::appendLog) { session ->
                    restoreSlots(session, slots, mode)
                }
            } catch (throwable: Throwable) {
                appendLog(
                    "restore failed: ${throwable.message ?: throwable.javaClass.simpleName}",
                )
                false
            }
        return if (success) {
            cancelAlarm()
            update {
                it.copy(
                    state = CallDndFeatureState.Off,
                    activeMode = null,
                    slots = emptyList(),
                    autoOffAtMillis = null,
                    enabledAtMillis = null,
                    failures = emptyList(),
                )
            }
            CallDndNotifications.cancelOngoing()
            appendLog("restored, state off")
            CallDndActionResult(true)
        } else {
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf("restore incomplete"),
                )
            }
            CallDndNotifications.showRestorePrompt()
            CallDndActionResult(false, CallDndActionError.RestoreFailed)
        }
    }

    /**
     * Restores every slot, continuing past individual failures.
     * Returns true only when every required command succeeded and the
     * B-tier mask read-back matches the snapshot original.
     */
    private fun restoreSlots(
        session: CallDndShizukuClient.CommandSession,
        slots: List<CallDndSlotSnapshot>,
        mode: CallDndMode,
    ): Boolean {
        var allOk = true
        for (slot in slots) {
            // Old snapshots only: this build never disables packages.
            for (pkg in slot.disabledPackages) {
                if (!session.execute("pm-enable", slot.slot, pkg).success) allOk = false
            }
            if (mode == CallDndMode.B || slot.maskChanged) {
                val original = slot.originalMaskBinary
                if (original == null) {
                    appendLog("slot ${slot.slot} original mask unknown, cannot restore mask")
                    allOk = false
                } else if (!session.execute("set-mask", slot.slot, original).success) {
                    allOk = false
                }
            }
            if (!session.execute("ims-enable", slot.slot).success) allOk = false
        }
        if (mode == CallDndMode.B) {
            for (slot in slots) {
                val original = slot.originalMaskBinary ?: continue
                val readBack = session.execute("get-mask", slot.slot)
                val parsed = NetworkMask.parse(readBack.stdout.trim())
                if (parsed == null || !NetworkMask.sameTypes(parsed, original)) {
                    appendLog("mask restore verify mismatch on slot ${slot.slot}")
                    allOk = false
                }
            }
        } else {
            val registration = session.execute("ims-registration")
            if (registration.stdout.isBlank()) {
                appendLog("IMS registration state after restore unverified")
            } else {
                appendLog(
                    "IMS registration tokens after restore: ${registration.stdout.trim()}",
                )
            }
        }
        return allOk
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
    private val PACKAGE_LIKE = Regex("[A-Za-z0-9._]+")
}
