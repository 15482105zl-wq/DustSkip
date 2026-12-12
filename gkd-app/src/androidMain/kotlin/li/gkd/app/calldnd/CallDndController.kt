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
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import li.gkd.app.ui.settings.CallDndSimSelection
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
    private val sampleMutex = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO)

    private var persisted: CallDndPersistedState = CallDndStateStore.load()

    /** Cached active slots for the page; refreshed on open and turn-on. */
    @Volatile private var availableSlots: List<Int> = emptyList()

    /** Pending-sample ids with a live delay job in this process. */
    private val scheduledSampleIds = mutableSetOf<String>()

    val snapshot: StateFlow<CallDndUiSnapshot>
        field = MutableStateFlow(toSnapshot(persisted))

    private fun toSnapshot(state: CallDndPersistedState): CallDndUiSnapshot =
        CallDndUiSnapshot(
            state = state.state,
            mode = state.mode,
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
        recoverPendingSamples()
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
                CallDndNotifications.showRestorePrompt(simLabel())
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
        recoverPendingSamples()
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
        val mode = persisted.mode
        appendLog(
            "turn on requested, mode=$mode selection=$selection " +
                "slots=${selectedSlots.map { it.first }}",
        )
        try {
            CallDndShizukuClient.withCommandService(::appendLog) { session ->
                turnOnLocked(
                    session,
                    selectedSlots,
                    mode,
                    allActiveSlots.map { it.first },
                )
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
        mode: CallDndMode,
        allActiveSlotIndexes: List<Int>,
    ): CallDndActionResult {
        // 1. Snapshot (read-only) before any change, selected slots only.
        val slots =
            selectedSlots.map { (slot, subscriptionId) ->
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
                activeSlots = slots.map { slot -> slot.slot },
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
                    CallDndNotifications.showRestorePrompt(simLabel())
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
        // IMS registration is checked by the slot-scoped samples below;
        // no global token read, so unselected slots stay untouched here.

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rolledBack = restoreSlots(session, changed, mode)
            return if (rolledBack) {
                update {
                    it.copy(
                        state = CallDndFeatureState.Off,
                        activeMode = null,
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
        // Samples cover every active slot, including unselected ones,
        // and are persisted with the On state before any delay starts.
        val samples =
            listOf(
                newSample(CallDndSamplePoint.Enable10, now + 10_000L, allActiveSlotIndexes),
                newSample(CallDndSamplePoint.Enable60, now + 60_000L, allActiveSlotIndexes),
            )
        update {
            it.copy(
                state = CallDndFeatureState.On,
                enabledAtMillis = now,
                autoOffAtMillis = deadline,
                failures = emptyList(),
                pendingSamples = it.pendingSamples + samples,
            )
        }
        scheduleAlarm()
        CallDndNotifications.showOngoing(deadline, simLabel())
        appendLog("turned on, mode=$mode autoOff=${persisted.autoOff} deadline=$deadline")
        samples.forEach { sample ->
            appendLog(
                "service-state sample scheduled: point=${sample.point.label} " +
                    "slots=${sample.slots} dueAt=${sample.dueAtMillis} id=${sample.id}",
            )
            launchSample(sample)
        }
        return CallDndActionResult(true)
    }

    /** Normal turn-off, emergency restore and alarm expiry share this. */
    suspend fun restore(): CallDndActionResult = mutex.withLock { restoreLocked() }

    suspend fun restoreFromAlarm() {
        val label = simLabel()
        val result = mutex.withLock {
            if (persisted.state != CallDndFeatureState.On) {
                CallDndActionResult(true)
            } else {
                appendLog("auto turn-off due, restoring")
                restoreLocked()
            }
        }
        if (persisted.state != CallDndFeatureState.On) {
            CallDndNotifications.showRestoreResult(result.success, label)
        }
    }

    private suspend fun restoreLocked(): CallDndActionResult {
        if (persisted.state == CallDndFeatureState.Off) {
            return CallDndActionResult(true)
        }
        if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
            update { it.copy(state = CallDndFeatureState.PendingRestore) }
            appendLog("restore blocked: Shizuku not ready, pending restore")
            CallDndNotifications.showRestorePrompt(simLabel())
            return CallDndActionResult(false, CallDndActionError.ShizukuNotReady)
        }
        val mode = persisted.activeMode ?: persisted.mode
        // Restore follows the slots recorded at turn-on, never the
        // current choice. A missing snapshot still gets an IMS enable
        // attempt per recorded slot; B-tier mask restore then fails
        // honestly instead of pretending.
        val recorded = recordedSlots()
        val slots =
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
        if (slots.isEmpty()) {
            update { it.copy(state = CallDndFeatureState.PendingRestore) }
            appendLog("restore blocked: no recorded slot snapshot, pending restore")
            CallDndNotifications.showRestorePrompt(simLabel())
            return CallDndActionResult(false, CallDndActionError.RestoreFailed)
        }
        // Sampling after restore covers every active slot again.
        val sampleSlots =
            (recorded + refreshAvailableSlots().map { it.first }).distinct().sorted()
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
            val sample =
                newSample(
                    CallDndSamplePoint.Restore10,
                    System.currentTimeMillis() + 10_000L,
                    sampleSlots,
                )
            update {
                it.copy(
                    state = CallDndFeatureState.Off,
                    activeMode = null,
                    activeSlots = emptyList(),
                    slots = emptyList(),
                    autoOffAtMillis = null,
                    enabledAtMillis = null,
                    failures = emptyList(),
                    pendingSamples = it.pendingSamples + sample,
                )
            }
            CallDndNotifications.cancelOngoing()
            appendLog("restored, state off")
            appendLog(
                "service-state sample scheduled: point=${sample.point.label} " +
                    "slots=${sample.slots} dueAt=${sample.dueAtMillis} id=${sample.id}",
            )
            launchSample(sample)
            CallDndActionResult(true)
        } else {
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf("restore incomplete"),
                )
            }
            CallDndNotifications.showRestorePrompt(simLabel())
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
        }
        // IMS registration after restore is covered by the slot-scoped
        // restore+10s sample; no global token read here.
        return allOk
    }

    // ---- Diagnostic service-state sampling ----

    private fun newSample(
        point: CallDndSamplePoint,
        dueAtMillis: Long,
        slots: List<Int>,
    ): CallDndPendingSample =
        CallDndPendingSample(
            id = UUID.randomUUID().toString(),
            point = point,
            dueAtMillis = dueAtMillis,
            slots = slots.distinct().sorted(),
        )

    /**
     * Delay job on the IO scope: survives the app going to background
     * while the process lives. The pending record is already persisted,
     * so a killed process is detected by [recoverPendingSamples].
     */
    private fun launchSample(sample: CallDndPendingSample) {
        synchronized(scheduledSampleIds) {
            if (!scheduledSampleIds.add(sample.id)) return
        }
        scope.launch {
            try {
                delay((sample.dueAtMillis - System.currentTimeMillis()).coerceAtLeast(0L))
                runSample(sample)
            } finally {
                synchronized(scheduledSampleIds) { scheduledSampleIds.remove(sample.id) }
            }
        }
    }

    /**
     * On app open: reschedule samples still in the future, and record
     * overdue ones with no live job as missed/lost instead of silently
     * dropping them or pretending they were taken.
     */
    private fun recoverPendingSamples() {
        val now = System.currentTimeMillis()
        persisted.pendingSamples.forEach { sample ->
            val scheduled = synchronized(scheduledSampleIds) { sample.id in scheduledSampleIds }
            if (scheduled) return@forEach
            if (sample.dueAtMillis <= now) {
                appendLog(
                    "service-state sample missed/lost: point=${sample.point.label} " +
                        "slots=${sample.slots} dueAt=${sample.dueAtMillis} id=${sample.id} " +
                        "fields=未取到 (process may have been killed)",
                )
                update { state ->
                    state.copy(
                        pendingSamples = state.pendingSamples.filter { it.id != sample.id },
                    )
                }
            } else {
                appendLog(
                    "service-state sample rescheduled: point=${sample.point.label} " +
                        "slots=${sample.slots} dueAt=${sample.dueAtMillis} id=${sample.id}",
                )
                launchSample(sample)
            }
        }
    }

    private suspend fun runSample(sample: CallDndPendingSample) = sampleMutex.withLock {
        try {
            val currentSlots = refreshAvailableSlots().map { it.first }
            // Every active slot, including unselected ones: the point is
            // to see what happens on the card that was not blocked too.
            val slots = (sample.slots + currentSlots).distinct().sorted()
            appendLog(
                "service-state sample start: point=${sample.point.label} " +
                    "slots=$slots dueAt=${sample.dueAtMillis} id=${sample.id}",
            )
            when {
                slots.isEmpty() ->
                    appendLog(sampleSummary(sample, null, null, "no-slot-info"))
                CallDndShizukuClient.status() != CallDndShizukuStatus.Ready ->
                    slots.forEach { slot ->
                        appendLog(sampleSummary(sample, slot, null, "shizuku-not-ready"))
                    }
                else -> {
                    val completed = mutableSetOf<Int>()
                    try {
                        CallDndShizukuClient.withCommandService(
                            ::appendLog,
                            sampleService = true,
                        ) { session ->
                            slots.forEach { slot ->
                                val result = session.execute("service-state", slot)
                                appendLog(sampleSummary(sample, slot, result.stdout, null))
                                completed += slot
                            }
                        }
                    } catch (throwable: Throwable) {
                        val reason =
                            throwable.message ?: throwable.javaClass.simpleName
                        slots.filter { it !in completed }.forEach { slot ->
                            appendLog(sampleSummary(sample, slot, null, reason))
                        }
                    }
                }
            }
        } catch (throwable: Throwable) {
            appendLog(
                "service-state sample failed: point=${sample.point.label} " +
                    "slots=${sample.slots} fields=未取到 " +
                    "reason=${throwable.message ?: throwable.javaClass.simpleName}",
            )
        } finally {
            update { state ->
                state.copy(
                    pendingSamples = state.pendingSamples.filter { it.id != sample.id },
                )
            }
            appendLog(
                "service-state sample complete: point=${sample.point.label} id=${sample.id}",
            )
        }
    }

    /**
     * One log line per slot with only whitelisted fields. Anything the
     * filtered dump did not yield is recorded as 未取到, never guessed.
     * The line passes the same phone-number redaction as command logs.
     */
    private fun sampleSummary(
        sample: CallDndPendingSample,
        slot: Int?,
        stdout: String?,
        reason: String?,
    ): String {
        val fields =
            stdout
                ?.lineSequence()
                ?.mapNotNull { line ->
                    val index = line.indexOf('=')
                    if (index > 0) line.take(index) to line.drop(index + 1) else null
                }
                ?.groupBy({ it.first }, { it.second })
                .orEmpty()
        fun first(name: String, pattern: Regex): String =
            fields[name]?.firstOrNull { pattern.matches(it) } ?: "未取到"
        val registration =
            fields["registration"]
                ?.filter { REGISTRATION_TUPLE.matches(it) }
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString(";")
                ?: "未取到"
        val line =
            "service-state sample point=${sample.point.label} " +
                "slot=${slot?.toString() ?: "unknown"} " +
                "voice=${first("voiceServiceState", INTEGER_VALUE)} " +
                "data=${first("dataServiceState", INTEGER_VALUE)} " +
                "voiceActivation=${first("voiceActivationState", TOKEN_VALUE)} " +
                "dataActivation=${first("dataActivationState", TOKEN_VALUE)} " +
                "registration=$registration " +
                "imsRegistered=${first("imsRegistered", BOOLEAN_VALUE)} " +
                "imsRegistrationOnOff=${first("imsRegistrationOnOff", BOOLEAN_VALUE)}" +
                (reason?.let { " reason=$it" } ?: "")
        return CallDndShizukuClient.redactLogText(line)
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
    private val INTEGER_VALUE = Regex("-?[0-9]+")
    private val TOKEN_VALUE = Regex("[A-Za-z0-9_-]+")
    private val BOOLEAN_VALUE = Regex("true|false")
    private val REGISTRATION_TUPLE =
        Regex(
            "(mDomain|domain)=[A-Z_]+ (mTransportType|transportType)=[A-Z_]+ " +
                "(mRegistrationState|registrationState)=[A-Z_]+" +
                "( (mNetworkRegistrationState|networkRegistrationState)=[A-Z_]+)?",
        )
}
