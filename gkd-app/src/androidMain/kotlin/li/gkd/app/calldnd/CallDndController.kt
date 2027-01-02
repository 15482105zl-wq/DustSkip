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
import li.gkd.app.ui.settings.CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS
import li.gkd.app.ui.settings.CallDndAlarmAction
import li.gkd.app.ui.settings.CallDndAutoRestoreDecision
import li.gkd.app.ui.settings.CallDndImsOffOutcome
import li.gkd.app.ui.settings.CallDndImsReadState
import li.gkd.app.ui.settings.CallDndImsRestoreOutcome
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.callDndAggregateImsRestoreOutcome
import li.gkd.app.ui.settings.callDndAlarmAction
import li.gkd.app.ui.settings.callDndAutoRestoreBackoffMillis
import li.gkd.app.ui.settings.callDndAutoRestoreDecision
import li.gkd.app.ui.settings.callDndBootAction
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndImsOffOutcome
import li.gkd.app.ui.settings.callDndImsReadState
import li.gkd.app.ui.settings.callDndImsRestoreOutcome
import li.gkd.app.ui.settings.callDndMaskRestoreConfirmed
import li.gkd.app.ui.settings.callDndRetryAlarmKey
import li.gkd.app.ui.settings.callDndSlotRestoreRequired
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.callDndReadCommandSucceeded
import li.gkd.app.ui.settings.callDndRestoreSlotMapping
import li.gkd.app.ui.settings.callDndTurnOnSlots

/** Outcome of re-verifying an On restriction after a restart. */
enum class CallDndRestartVerifyOutcome {
    /** Every recorded card read back not registered: stay On, verified. */
    StayOnVerified,

    /**
     * Stay On without the verified claim: Shizuku not ready
     * (nothing could be read back or re-disabled; the banner
     * names the blocker), or the re-disable commands
     * succeeded on a ROM that exposes no registration token
     * — the same unverified acceptance as turn-on, never a
     * stale pre-restart true.
     */
    StayOnUnverified,

    /**
     * A card is still registered, its read failed, it is
     * missing, or its re-disable failed: the restriction is
     * not confirmed in force, so it lands in PendingRestore
     * instead of claiming On.
     */
    PendingRestore,
}

/**
 * Judges the per-slot IMS reading sequences of a restart
 * re-verification, with the same rule as turn-on
 * ([callDndImsOffOutcome]): all explicitly not registered
 * keeps the verified claim, all token-less after successful
 * re-disable commands stays On unverified, and a still-
 * registered card or a failed read lands in PendingRestore.
 */
fun callDndRestartVerifyOutcome(
    shizukuReady: Boolean,
    readings: Map<Int, List<CallDndImsReadState>>,
): CallDndRestartVerifyOutcome = when {
    !shizukuReady -> CallDndRestartVerifyOutcome.StayOnUnverified
    else -> when (callDndImsOffOutcome(readings.values.toList())) {
        CallDndImsOffOutcome.VerifiedOff ->
            CallDndRestartVerifyOutcome.StayOnVerified
        CallDndImsOffOutcome.UnverifiedNoToken ->
            CallDndRestartVerifyOutcome.StayOnUnverified
        else -> CallDndRestartVerifyOutcome.PendingRestore
    }
}

/**
 * Current slots that must be re-disabled after a restart:
 * every card not explicitly read back as not registered
 * (registered again, token-less, or read failed).
 */
fun callDndSlotsNeedingRedisable(
    readings: Map<Int, CallDndImsReadState>,
): List<Int> = readings.entries
    .filter { it.value != CallDndImsReadState.NotRegistered }
    .map { it.key }
    .sorted()

/** What restart re-verification does with one card's mask. */
enum class CallDndReverifyMaskDecision {
    /** Original recorded: confirm the lock, or re-lock. */
    LockWithKnownOriginal,

    /**
     * No original and this build never locked the card:
     * the current mask is the untouched original, record
     * it and lock from it.
     */
    AdoptCurrentAsOriginal,

    /**
     * The mask was locked but the original is unknown and
     * the current mask is already locked (data types
     * present, no fallback type): stay On unverified,
     * restore stays pending on the unknown original.
     */
    UnknownAlreadyLocked,

    /**
     * Original unknown and fallback types are allowed
     * again: lock to the data types present now without
     * recording the current mask as the original.
     */
    UnknownLockNow,

    /**
     * Original unknown and the current mask carries no
     * data type at all: that is not a locked mask, it is
     * a broken one — fail into pending-restore instead of
     * staying On unverified with data dead.
     */
    FailNoDataType,

    /** Current mask unreadable and no original recorded. */
    FailUnreadable,
}

/**
 * Legacy mask-lock derivation, shared by restore and
 * restart re-verification: a record whose global
 * maskRestoreRequired flag is set but no slot carries the
 * per-slot mark was locked by a build that only recorded
 * the global flag, so every recorded card counts as
 * mask-changed. Re-verification used to ignore the global
 * flag and adopt the already-locked current mask as the
 * original, impersonating an original nobody recorded.
 */
fun callDndLegacyMaskRestore(
    globalMaskRestoreRequired: Boolean,
    slotMaskChanged: List<Boolean>,
): Boolean = globalMaskRestoreRequired &&
    slotMaskChanged.none { it }

fun callDndEffectiveMaskChanged(
    slotMaskChanged: Boolean,
    legacyMaskRestore: Boolean,
): Boolean = slotMaskChanged || legacyMaskRestore

fun callDndReverifyMaskDecision(
    originalKnown: Boolean,
    maskChanged: Boolean,
    maskOriginalUnknown: Boolean,
    currentTypes: Set<Int>?,
): CallDndReverifyMaskDecision = when {
    originalKnown ->
        CallDndReverifyMaskDecision.LockWithKnownOriginal
    currentTypes == null ->
        CallDndReverifyMaskDecision.FailUnreadable
    !maskChanged && !maskOriginalUnknown ->
        CallDndReverifyMaskDecision.AdoptCurrentAsOriginal
    currentTypes.none { it in NetworkMask.DATA_TYPES } ->
        CallDndReverifyMaskDecision.FailNoDataType
    currentTypes.none { it in NetworkMask.CS_FALLBACK_TYPES } ->
        CallDndReverifyMaskDecision.UnknownAlreadyLocked
    else -> CallDndReverifyMaskDecision.UnknownLockNow
}

/**
 * State machine for call do-not-disturb: Off / On / PendingRestore.
 *
 * Rules that must not be weakened:
 * - Snapshot is persisted before any phone state changes.
 * - Turning on disables IMS per selected slot and locks the
 *   allowed network types to the slot's original data types
 *   (LTE/LTE_CA/NR intersection), so circuit-switched
 *   fallback cannot ring through while mobile data keeps
 *   working. The original mask is recorded first; a slot
 *   whose original cannot be read or locked fails the whole
 *   turn-on and rolls back — never a half-applied block
 *   presented as on. Restore writes the original back.
 * - The IMS package is never disabled (that survives reboot/uninstall).
 * - A failed enable rolls back what it changed; a failed rollback or
 *   restore lands in PendingRestore and blocks re-enabling.
 * - Read-back is split by source: only a successful read whose
 *   dump carries no registration token anywhere (a ROM that
 *   exposes no state) may fall back to command success, and
 *   then only as unverified, never as confirmed. A failed or
 *   timed-out read, a still-registered slot, or a token that
 *   cannot be judged rolls turn-on back and keeps restore in
 *   PendingRestore. A verified claim needs both halves:
 *   IMS read back not registered and the network lock read
 *   back confirmed.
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
            restoreOutcome = state.restoreOutcome,
            autoRestoreAttempts = state.autoRestoreAttempts,
            nextAutoRestoreAtMillis = state.nextAutoRestoreAtMillis,
        )

    @Synchronized
    private fun update(transform: (CallDndPersistedState) -> CallDndPersistedState) {
        persisted = transform(persisted)
        CallDndStateStore.save(persisted)
        snapshot.value = toSnapshot(persisted)
    }

    /** Slots the current restriction was turned on for, from the record. */
    private fun recordedSlots(state: CallDndPersistedState = persisted): List<Int> =
        // Union, not either/or: a legacy record may name a
        // card in activeSlots that has no slot snapshot;
        // dropping it skipped that card in restore while
        // the banner still named it.
        (state.activeSlots + state.slots.map { it.slot })
            .distinct()
            .sorted()

    private fun simLabel(): String =
        CallDndNotifications.simLabel(recordedSlots(), persisted.simSelection)

    /** Ongoing reminder with the current verified claim:
     *  unverified never announces as confirmed on. */
    private fun showOngoing() {
        CallDndNotifications.showOngoing(
            persisted.autoOffAtMillis, simLabel(),
            verified = persisted.imsVerifiedOff == true,
        )
    }

    private fun showOngoingIfOn() {
        if (persisted.state == CallDndFeatureState.On) {
            showOngoing()
        }
    }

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
                if (autoRestoreDue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    showOngoing()
                    scheduleAlarm(force = forceScheduleAlarm)
                    launchRestartReverify("app start")
                }
            }
            CallDndFeatureState.PendingRestore ->
                if (autoRestoreDue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    // Restart / force-stop recovery: the retry
                    // alarm is gone with the old process, so
                    // re-arm it for the recorded future retry
                    // time instead of leaving the pending
                    // restore to wait for the app to open.
                    scheduleAutoRestoreRetryAlarm(
                        persisted.nextAutoRestoreAtMillis,
                    )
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
     * blocker); not yet due — or no deadline at all, the
     * user chose never to auto-off — stays On, re-arms the
     * alarm when there is one, and re-verifies per card
     * instead of dropping into pending-restore forever.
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
                showOngoing()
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
                // A scheduled automatic retry that came due
                // while the device was off still runs (the
                // gate in restoreFromAlarm applies the retry
                // budget); otherwise the prompt above is the
                // exit and no retry is invented at boot.
                if (autoRestoreDue()) {
                    scope.launch { restoreFromAlarm() }
                } else {
                    scheduleAutoRestoreRetryAlarm(
                        persisted.nextAutoRestoreAtMillis,
                    )
                }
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
        if (persisted.state != CallDndFeatureState.On) {
            return
        }
        // Mark the re-verification owed even when the claim
        // was already unknown: if Shizuku is not ready when
        // it first runs, the pending mark makes the next
        // refresh that finds Shizuku ready run it, instead
        // of deferring forever.
        update {
            it.copy(
                imsVerifiedOff = null,
                restartReverifyPending = true,
            )
        }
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
     * registered again or did not read back not registered,
     * then read back again with delayed re-reads. Judged
     * exactly like turn-on: all cards explicitly not
     * registered restores the verified claim; token-less
     * reads after successful re-disable commands stay On
     * unverified; still registered, a failed read, a gone
     * SIM, or a failed re-disable lands in PendingRestore
     * rather than claiming On. Shizuku not ready also stays
     * On unverified, with the banner naming the blocker, and
     * the next live read-back that finds a card registered
     * re-runs this.
     */
    private suspend fun reverifyOnLocked(reason: String) {
        if (persisted.state != CallDndFeatureState.On || isOverdue()) {
            return
        }
        if (CallDndShizukuClient.status() !=
            CallDndShizukuStatus.Ready
        ) {
            // Deferred, not dropped: the pending mark stays
            // set and checkExpiredOnOpen / the live read-back
            // re-run this once Shizuku is ready.
            update { it.copy(restartReverifyPending = true) }
            appendLog(
                "restart re-verify ($reason) deferred: Shizuku " +
                    "not ready, verified stays cleared, " +
                    "re-verify still owed",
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
                    restoreRequired = true,
                )
            }
        }.distinctBy { it.slot to it.subscriptionId }
        if (recorded.isEmpty()) {
            failRestartReverify(
                reason, "no recorded slot snapshot", null,
            )
            return
        }
        if (persisted.slots.isEmpty()) {
            // Persist the reconstructed snapshot so the mask
            // original recorded below has somewhere to land
            // and restore can write it back.
            update { it.copy(slots = recorded) }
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
        var finalReadings: Map<Int, List<CallDndImsReadState>> =
            emptyMap()
        var failure: String? = null
        var maskOriginalUnknown = recorded.any {
            it.maskOriginalUnknown
        }
        try {
            CallDndShizukuClient.withCommandService(::appendLog) { session ->
                val initial = currentSlots.associateWith { slot ->
                    readImsState(session, slot, allowUntagged)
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
                                // Match the recorded card by
                                // slot and subscription id: two
                                // records can share a slot
                                // number, and marking by slot
                                // alone marks the wrong card.
                                val current = effective
                                    .firstOrNull {
                                        it.first.slot ==
                                            saved.slot &&
                                            it.first
                                                .subscriptionId ==
                                                saved.subscriptionId
                                    }?.second
                                if (current == slot) {
                                    saved.copy(
                                        imsDisabled = true,
                                        restoreRequired = true,
                                    )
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
                // Network lock re-verification, same rule as
                // turn-on: every recorded card's mask must
                // still be locked to its original data types.
                // A restriction recorded before the lock
                // existed has no original mask: its current
                // mask is the original (nothing changed it),
                // record it and lock now. Unreadable original
                // or a lock that cannot be confirmed fails
                // into PendingRestore, never a verified claim.
                val legacyMaskRestore = callDndLegacyMaskRestore(
                    persisted.maskRestoreRequired,
                    recorded.map { it.maskChanged },
                )
                for ((recordedSlot, currentSlot) in effective) {
                    val slot = currentSlot!!
                    val effectiveMaskChanged =
                        callDndEffectiveMaskChanged(
                            recordedSlot.maskChanged,
                            legacyMaskRestore,
                        )
                    val (raw, currentMask) =
                        readMask(session, slot)
                    // No recorded original is only adopted
                    // from the current mask when this build
                    // never locked the card. Once the mask
                    // was changed (or already marked
                    // unknown), the current mask proves
                    // nothing about the original: a locked
                    // mask stays unknown, fallback types
                    // showing again get re-locked without
                    // recording the current value as the
                    // original, and a mask with no data
                    // type at all fails instead of staying
                    // On unverified.
                    val decision = callDndReverifyMaskDecision(
                        originalKnown =
                            recordedSlot.originalMaskBinary !=
                                null,
                        maskChanged = effectiveMaskChanged,
                        maskOriginalUnknown =
                            recordedSlot.maskOriginalUnknown,
                        currentTypes = currentMask?.let {
                            NetworkMask.toTypes(it)
                        },
                    )
                    when (decision) {
                        CallDndReverifyMaskDecision
                            .UnknownAlreadyLocked,
                        CallDndReverifyMaskDecision
                            .UnknownLockNow,
                        CallDndReverifyMaskDecision
                            .FailNoDataType,
                        CallDndReverifyMaskDecision
                            .FailUnreadable -> {
                            // Only a card this build already
                            // locked gets the unknown mark: a
                            // never-locked card whose mask is
                            // merely unreadable this once must
                            // not be marked mask-changed, or
                            // restore would demand an original
                            // nobody ever took.
                            if (!effectiveMaskChanged &&
                                !recordedSlot
                                    .maskOriginalUnknown
                            ) {
                                failure =
                                    "network mask unreadable " +
                                        "on slot $slot"
                                appendLog(
                                    "restart re-verify " +
                                        "($reason): $failure " +
                                        "(raw=" +
                                        raw.take(120) + ")",
                                )
                                continue
                            }
                            maskOriginalUnknown = true
                            update { state ->
                                state.copy(
                                    maskRestoreRequired = true,
                                    slots = state.slots.map {
                                        saved ->
                                        if (saved.slot ==
                                            recordedSlot.slot &&
                                            saved.subscriptionId ==
                                            recordedSlot
                                                .subscriptionId
                                        ) {
                                            saved.copy(
                                                maskChanged = true,
                                                restoreRequired =
                                                    true,
                                                maskOriginalUnknown =
                                                    true,
                                            )
                                        } else {
                                            saved
                                        }
                                    },
                                )
                            }
                            when (decision) {
                                CallDndReverifyMaskDecision
                                    .UnknownAlreadyLocked ->
                                    appendLog(
                                        "restart re-verify " +
                                            "($reason): network " +
                                            "mask already " +
                                            "locked on slot " +
                                            "$slot but its " +
                                            "original is " +
                                            "unknown; staying " +
                                            "unverified, " +
                                            "restore will stay " +
                                            "pending",
                                    )
                                CallDndReverifyMaskDecision
                                    .UnknownLockNow -> {
                                    val lockFailure = lockMask(
                                        session, slot,
                                        currentMask!!,
                                    )
                                    if (lockFailure != null) {
                                        failure = lockFailure
                                        appendLog(
                                            "restart " +
                                                "re-verify " +
                                                "($reason): " +
                                                "$failure",
                                        )
                                    } else {
                                        appendLog(
                                            "restart " +
                                                "re-verify " +
                                                "($reason): " +
                                                "re-locked slot " +
                                                "$slot, " +
                                                "original still " +
                                                "unknown",
                                        )
                                    }
                                }
                                else -> {
                                    failure =
                                        "network mask on " +
                                            "slot $slot has " +
                                            "no data type or " +
                                            "is unreadable " +
                                            "and its original " +
                                            "is unknown"
                                    appendLog(
                                        "restart re-verify " +
                                            "($reason): " +
                                            "$failure (raw=" +
                                            raw.take(120) + ")",
                                    )
                                }
                            }
                            continue
                        }
                        else -> Unit
                    }
                    val original =
                        recordedSlot.originalMaskBinary
                            ?: currentMask
                    val locked = original?.let {
                        NetworkMask.lockedMask(it)
                    }
                    if (original == null || locked == null) {
                        failure = "network mask original " +
                            "unreadable on slot $slot"
                        appendLog(
                            "restart re-verify ($reason): " +
                                "$failure (raw=" +
                                raw.take(120) + ")",
                        )
                        continue
                    }
                    // Persist original + maskChanged before
                    // any set-mask, like turn-on.
                    update { state ->
                        state.copy(
                            maskRestoreRequired = true,
                            slots = state.slots.map { saved ->
                                if (saved.slot ==
                                    recordedSlot.slot &&
                                    saved.subscriptionId ==
                                    recordedSlot.subscriptionId
                                ) {
                                    saved.copy(
                                        originalMaskRaw =
                                            saved.originalMaskRaw
                                                .ifEmpty { raw },
                                        originalMaskBinary =
                                            original,
                                        maskChanged = true,
                                        restoreRequired = true,
                                        maskOriginalUnknown = false,
                                    )
                                } else {
                                    saved
                                }
                            },
                        )
                    }
                    if (currentMask != null &&
                        NetworkMask.maskLockConfirmed(
                            currentMask, locked,
                        )
                    ) {
                        appendLog(
                            "restart re-verify ($reason): " +
                                "network lock still confirmed " +
                                "on slot $slot",
                        )
                    } else {
                        val lockFailure =
                            lockMask(session, slot, original)
                        if (lockFailure != null) {
                            failure = lockFailure
                            appendLog(
                                "restart re-verify ($reason): " +
                                    "$failure",
                            )
                        }
                    }
                }
                finalReadings = if (needing.isEmpty()) {
                    initial.mapValues { listOf(it.value) }
                } else {
                    val sequences = currentSlots.associateWith {
                        mutableListOf<CallDndImsReadState>()
                    }
                    fun readAll() {
                        for (slot in currentSlots) {
                            sequences.getValue(slot) += readImsState(
                                session, slot, allowUntagged,
                            )
                        }
                    }
                    readAll()
                    for (delayMs in IMS_REREAD_DELAYS_MS) {
                        if (callDndImsOffOutcome(
                                sequences.values.toList(),
                            ) == CallDndImsOffOutcome.VerifiedOff
                        ) {
                            break
                        }
                        if (!sleepBeforeReread(delayMs)) break
                        readAll()
                        appendLog(
                            "restart re-verify ($reason) " +
                                "re-read: $sequences",
                        )
                    }
                    sequences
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
        } else if (maskOriginalUnknown &&
            callDndRestartVerifyOutcome(true, finalReadings) ==
            CallDndRestartVerifyOutcome.StayOnVerified
        ) {
            // IMS confirmed but a mask original is unknown:
            // the full block is not verified.
            CallDndRestartVerifyOutcome.StayOnUnverified
        } else {
            callDndRestartVerifyOutcome(true, finalReadings)
        }
        when (outcome) {
            CallDndRestartVerifyOutcome.StayOnVerified -> {
                update {
                    it.copy(
                        imsVerifiedOff = true,
                        failures = emptyList(),
                        restartReverifyPending = false,
                    )
                }
                appendLog(
                    "restart re-verify ($reason): every recorded " +
                        "card not registered and network lock " +
                        "confirmed, verified again",
                )
                showOngoing()
            }
            CallDndRestartVerifyOutcome.StayOnUnverified -> {
                update {
                    it.copy(
                        imsVerifiedOff = null,
                        failures = emptyList(),
                        restartReverifyPending = false,
                    )
                }
                appendLog(
                    "restart re-verify ($reason): no registration " +
                        "token to read back; re-disable commands " +
                        "succeeded, staying on unverified; " +
                        "please verify by phone call",
                )
                showOngoing()
            }
            CallDndRestartVerifyOutcome.PendingRestore ->
                failRestartReverify(
                    reason,
                    failure
                        ?: "ims read-back did not confirm off " +
                        "after restart: $finalReadings",
                    if (finalReadings.values.any { readings ->
                            readings.lastOrNull {
                                it == CallDndImsReadState.Registered ||
                                    it ==
                                    CallDndImsReadState.NotRegistered
                            } == CallDndImsReadState.Registered
                        }
                    ) {
                        false
                    } else {
                        null
                    },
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
                restartReverifyPending = false,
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
                    showOngoing()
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
        if (persisted.state == CallDndFeatureState.On &&
            persisted.restartReverifyPending &&
            CallDndShizukuClient.status() ==
            CallDndShizukuStatus.Ready
        ) {
            launchRestartReverify("shizuku ready after restart")
        }
        if (autoRestoreDue()) {
            scope.launch { restoreFromAlarm() }
        } else if (persisted.state ==
            CallDndFeatureState.PendingRestore
        ) {
            scheduleAutoRestoreRetryAlarm(
                persisted.nextAutoRestoreAtMillis,
            )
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

    /**
     * An automatic restore is due: the auto-off deadline has
     * passed, or a scheduled retry of a pending restore has
     * come due. Whether it may actually run (backoff, retry
     * budget) is judged in [restoreFromAlarm]; this only
     * decides whether to ask. Asking on every 15-second
     * refresh is safe because the gate coalesces and backs
     * off instead of re-running the restore.
     */
    private fun autoRestoreDue(): Boolean =
        isOverdue() ||
            (persisted.state == CallDndFeatureState.PendingRestore &&
                persisted.nextAutoRestoreAtMillis?.let {
                    System.currentTimeMillis() >= it
                } == true)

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
            showOngoing()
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
        if (persisted.restoreOutcome ==
            CallDndImsRestoreOutcome.MaskOriginalUnknown
        ) {
            // Off with the original network value unknown:
            // turning on again would snapshot the still
            // locked mask as the new original and bury the
            // owed restore. Refuse until the user manually
            // restores the network types and force-clears.
            appendLog(
                "turn on refused: mask original unknown, " +
                    "manual restore and force-clear first",
            )
            return CallDndActionResult(
                false, CallDndActionError.PendingRestore,
            )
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
        // 1. Snapshot the selected slots before any change:
        // each slot's original IMS registration (so restore
        // can tell "back to how it was" from "still stuck"
        // for a card that never registered) and its original
        // allowed-network-types mask (so restore writes it
        // back exactly). Pre-check every slot's lock before
        // touching anything: a slot whose original mask
        // cannot be read or parsed, or whose lock would
        // leave no data type, fails the whole turn-on with
        // nothing changed — the mask is not touched and the
        // block is never presented as on half-applied.
        val slots =
            selectedSlots.map { (slot, subscriptionId) ->
                val (maskRaw, maskBinary) = readMask(session, slot)
                CallDndSlotSnapshot(
                    slot = slot,
                    subscriptionId = subscriptionId,
                    originalMaskRaw = maskRaw,
                    originalMaskBinary = maskBinary,
                    imsPackage = null,
                    originalImsRegistered = readImsRegistered(
                        session, slot, allowUntagged,
                        logReason = true,
                    ),
                    restoreRequired = false,
                )
            }
        appendLog(
            "original ims registration: " +
                slots.joinToString { slot ->
                    "slot ${slot.slot}=${slot.originalImsRegistered}"
                },
        )
        val unlockable = slots.firstOrNull { slot ->
            slot.originalMaskBinary == null ||
                NetworkMask.lockedMask(slot.originalMaskBinary) ==
                null
        }
        if (unlockable != null) {
            appendLog(
                "turn on aborted: slot ${unlockable.slot} " +
                    "original network mask unreadable or has " +
                    "no data type to keep (raw=" +
                    unlockable.originalMaskRaw.take(120) +
                    "); nothing changed, not claiming blocked",
            )
            return CallDndActionResult(
                false, CallDndActionError.CommandFailed,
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
                imsVerifiedOff = null,
                restoreOutcome =
                    CallDndImsRestoreOutcome.NotAttempted,
                autoRestoreAttempts = 0,
                nextAutoRestoreAtMillis = null,
            )
        }

        // 2. Enable per selected slot: IMS off, then lock the
        // allowed network types to the original data types
        // and read the lock back. Every attempted slot joins
        // the rollback list (maskChanged marked) and is
        // persisted before its commands run: a command that
        // took effect but returned a non-zero exit, or a
        // process killed mid-enable, still belongs to the
        // recorded restriction and rolls back / restores.
        // Any step failing rolls back every attempted slot
        // (original mask back, IMS back on) and the turn-on
        // fails — never half-on presented as on.
        val attempted = mutableListOf<CallDndSlotSnapshot>()
        var failure: String? = null
        for (slot in slots) {
            // Per-card marks, persisted before each command
            // they cover: this card joins restore only once
            // its own disable is attempted, and its mask
            // only once locking it is attempted. A card the
            // loop never reaches keeps restoreRequired=false
            // and restore never touches it; a card whose
            // ims-disable failed gets no set-mask either.
            var current = slot.copy(
                imsDisabled = true, restoreRequired = true,
            )
            attempted += current
            fun persistAttempted() {
                update { state ->
                    state.copy(
                        maskRestoreRequired =
                            attempted.any { it.maskChanged },
                        slots = state.slots.map { saved ->
                            attempted.firstOrNull {
                                it.slot == saved.slot &&
                                    it.subscriptionId ==
                                    saved.subscriptionId
                            } ?: saved
                        },
                    )
                }
            }
            persistAttempted()
            val ims = session.execute("ims-disable", slot.slot)
            if (!ims.success) {
                failure = "ims disable failed on slot ${slot.slot}"
                break
            }
            current = current.copy(maskChanged = true)
            attempted[attempted.lastIndex] = current
            persistAttempted()
            failure = lockMask(
                session, slot.slot, slot.originalMaskBinary!!,
            )
            if (failure != null) break
        }

        // 3. Read IMS registration back per slot, with delayed
        // re-reads because deregistration is asynchronous.
        // Every slot explicitly not registered is verified
        // off; token-less reads after successful disable
        // commands are accepted unverified (this ROM exposes
        // no state to read); a still-registered slot or a
        // failed read is not a success to report, it rolls
        // back. The network lock was already read back per
        // slot in step 2, so a verified IMS-off here is the
        // full block; token-less stays unverified.
        var imsReadBack: Boolean? = null
        if (failure == null) {
            val (offOutcome, readings) = readImsOffWithRetries(
                session, slots.map { it.slot }, allowUntagged,
            )
            when (offOutcome) {
                CallDndImsOffOutcome.VerifiedOff -> {
                    imsReadBack = true
                    appendLog(
                        "ims read-back: every selected slot not " +
                            "registered and network lock " +
                            "confirmed, fully blocked",
                    )
                }
                CallDndImsOffOutcome.UnverifiedNoToken -> {
                    imsReadBack = null
                    appendLog(
                        "ims read-back: no registration token " +
                            "anywhere; ims-disable commands " +
                            "succeeded, state on unverified, " +
                            "please verify by phone call",
                    )
                }
                else -> failure =
                    "ims read-back did not confirm off " +
                        "(outcome=$offOutcome readings=$readings)"
            }
        }

        if (failure != null) {
            appendLog("turn on failed: $failure, rolling back")
            val rollback =
                restoreSlots(session, attempted, allActiveSlots)
            val rolledBack = rollback.second.isEmpty()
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
                        restoreOutcome = rollback.third,
                        autoRestoreAttempts = 0,
                        nextAutoRestoreAtMillis = null,
                    )
                }
                appendLog("rollback complete, state off")
                CallDndActionResult(
                    false,
                    CallDndActionError.CommandFailed,
                    restoreOutcome = rollback.third,
                )
            } else {
                update {
                    it.copy(
                        state = CallDndFeatureState.PendingRestore,
                        failures = listOf(failure),
                        restoreOutcome = rollback.third,
                    )
                }
                CallDndNotifications.showRestorePrompt(simLabel())
                CallDndActionResult(
                    false,
                    CallDndActionError.RestoreFailed,
                    restoreOutcome = rollback.third,
                )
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
                imsVerifiedOff = imsReadBack,
                maskRestoreRequired = true,
                restoreOutcome =
                    CallDndImsRestoreOutcome.NotAttempted,
                autoRestoreAttempts = 0,
                nextAutoRestoreAtMillis = null,
                restartReverifyPending = false,
            )
        }
        scheduleAlarm()
        showOngoing()
        appendLog("turned on, autoOff=${persisted.autoOff} deadline=$deadline")
        return CallDndActionResult(true)
    }

    /** One slot's allowed-network-types mask: raw getter
     *  output plus the parsed binary mask (null when the
     *  read failed or the output cannot be parsed — an
     *  incomplete conversion is never written back). */
    private fun readMask(
        session: CallDndShizukuClient.CommandSession,
        slot: Int,
    ): Pair<String, String?> {
        val result = session.execute("get-mask", slot)
        val raw = result.stdout.trim()
        return raw to if (result.success) {
            NetworkMask.parse(raw)
        } else {
            null
        }
    }

    /**
     * Locks one slot's allowed network types to its original
     * data types and reads the lock back: set-mask with the
     * intersection, then get-mask must confirm no fallback
     * type remains and the kept data types are still
     * allowed. Returns the failure reason, or null when the
     * lock is confirmed. Callers persist maskChanged and the
     * original before calling, so any failure here rolls
     * back through the recorded snapshot.
     */
    private fun lockMask(
        session: CallDndShizukuClient.CommandSession,
        slot: Int,
        originalBinary: String,
    ): String? {
        val locked = NetworkMask.lockedMask(originalBinary)
            ?: return "network lock has no data type to keep " +
                "on slot $slot"
        if (!session.execute("set-mask", slot, locked).success) {
            return "set-mask failed on slot $slot"
        }
        val (raw, readBack) = readMask(session, slot)
        if (readBack == null ||
            !NetworkMask.maskLockConfirmed(readBack, locked)
        ) {
            appendLog(
                "network lock read-back not confirmed on " +
                    "slot $slot (locked=$locked readBack=" +
                    raw.take(120) + ")",
            )
            return "network lock read-back not confirmed " +
                "on slot $slot"
        }
        appendLog(
            "network lock confirmed on slot $slot " +
                "(original=$originalBinary locked=$locked)",
        )
        return null
    }

    /**
     * One slot's IMS registration read-back, split by source
     * ([CallDndImsReadState]). The slot tag in the command
     * output is re-checked here, so another card's token can
     * never decide this card's state.
     *
     * The read command is a pipeline (dumpsys | awk | sort),
     * whose exit code is sort's, so the command service
     * reports dumpsys' own exit code as a stderr marker: a
     * failed or timed-out dumpsys, a missing marker (stale
     * service process), or any other command failure is
     * [CallDndImsReadState.ReadFailed], never the token-less
     * state that may fall back to command success. [logReason]
     * (restore/turn-on paths, not the periodic refresh) names
     * which source a non-explicit reading was.
     */
    private fun readImsState(
        session: CallDndShizukuClient.CommandSession,
        slot: Int,
        allowUntagged: Boolean,
        logReason: Boolean = false,
    ): CallDndImsReadState {
        val result = session.execute(
            "ims-registration",
            slot,
            if (allowUntagged) "global-ok" else null,
        )
        val dumpsysExit = DUMPSYS_EXIT_MARKER.find(result.stderr)
            ?.groupValues?.get(1)?.toIntOrNull()
        val awkExit = AWK_EXIT_MARKER.find(result.stderr)
            ?.groupValues?.get(1)?.toIntOrNull()
        val commandSucceeded = callDndReadCommandSucceeded(
            result.success, result.stderr,
        )
        val state = callDndImsReadState(
            commandSucceeded, result.stdout, slot, allowUntagged,
        )
        if (logReason &&
            state != CallDndImsReadState.Registered &&
            state != CallDndImsReadState.NotRegistered
        ) {
            appendLog(
                "ims read-back slot $slot $state: " +
                    when {
                        "__DUSTSKIP_STREAM_TIMEOUT__" in
                            result.stderr ->
                            "read stream timed out, " +
                                "read not trusted"
                        !result.success ->
                            "read command failed " +
                                "(exit=${result.exitCode})"
                        dumpsysExit == null || awkExit == null ->
                            "pipeline exit marker missing, " +
                                "read not trusted"
                        dumpsysExit != 0 ->
                            "dumpsys phone failed " +
                                "(exit=$dumpsysExit)"
                        awkExit != 0 ->
                            "awk filter failed (exit=$awkExit)"
                        state == CallDndImsReadState.NoToken ->
                            "no registration token anywhere " +
                                "in dumpsys phone"
                        else ->
                            "token present but not judgeable " +
                                "for this slot: " +
                                result.stdout.trim().take(200)
                    },
            )
        }
        return state
    }

    /** Original-registration snapshot reading: explicit only. */
    private fun readImsRegistered(
        session: CallDndShizukuClient.CommandSession,
        slot: Int,
        allowUntagged: Boolean,
        logReason: Boolean = false,
    ): Boolean? = when (
        readImsState(session, slot, allowUntagged, logReason)
    ) {
        CallDndImsReadState.Registered -> true
        CallDndImsReadState.NotRegistered -> false
        else -> null
    }

    /**
     * Turn-on / re-verification read-back with delayed
     * re-reads: deregistration lags the disable command, so
     * each slot's reading sequence is judged whole
     * ([callDndImsOffOutcome]) instead of trusting only the
     * last read.
     */
    private fun readImsOffWithRetries(
        session: CallDndShizukuClient.CommandSession,
        slots: List<Int>,
        allowUntagged: Boolean,
    ): Pair<CallDndImsOffOutcome, Map<Int, List<CallDndImsReadState>>> {
        val sequences = slots.distinct().associateWith {
            mutableListOf<CallDndImsReadState>()
        }
        fun readAll() {
            for (slot in sequences.keys) {
                sequences.getValue(slot) += readImsState(
                    session, slot, allowUntagged, logReason = true,
                )
            }
        }
        readAll()
        for (delayMs in IMS_REREAD_DELAYS_MS) {
            if (callDndImsOffOutcome(sequences.values.toList()) ==
                CallDndImsOffOutcome.VerifiedOff
            ) {
                break
            }
            if (!sleepBeforeReread(delayMs)) break
            readAll()
            appendLog("ims read-back re-read: $sequences")
        }
        return callDndImsOffOutcome(sequences.values.toList()) to
            sequences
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
        // Off + Unverified also refreshes: an automatic
        // read-back that now finds every active card
        // registered confirms the restore and clears the
        // banner without waiting for a dial test.
        val offUnverified =
            persisted.state == CallDndFeatureState.Off &&
                persisted.restoreOutcome ==
                CallDndImsRestoreOutcome.Unverified
        if (
            persisted.state != CallDndFeatureState.On &&
                persisted.state != CallDndFeatureState.PendingRestore &&
                !offUnverified
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastImsReadBackAt < IMS_READBACK_THROTTLE_MS) return
        lastImsReadBackAt = now
        scope.launch {
            mutex.withLock {
                val offUnverifiedNow =
                    persisted.state == CallDndFeatureState.Off &&
                        persisted.restoreOutcome ==
                        CallDndImsRestoreOutcome.Unverified
                if (
                    persisted.state != CallDndFeatureState.On &&
                        persisted.state !=
                        CallDndFeatureState.PendingRestore &&
                        !offUnverifiedNow
                ) {
                    return@withLock
                }
                if (CallDndShizukuClient.status() !=
                    CallDndShizukuStatus.Ready
                ) {
                    // Shizuku gone: a verified claim cannot
                    // be re-read, so it downgrades to
                    // unverified instead of outliving its
                    // evidence, and the ongoing notification
                    // refreshes to match.
                    if (persisted.state ==
                        CallDndFeatureState.On &&
                        persisted.imsVerifiedOff == true
                    ) {
                        update { it.copy(imsVerifiedOff = null) }
                        appendLog(
                            "ims read-back skipped: Shizuku " +
                                "not ready, verified claim " +
                                "downgraded to unverified",
                        )
                        showOngoingIfOn()
                    }
                    return@withLock
                }
                if (offUnverifiedNow) {
                    val active = refreshAvailableSlots()
                    val confirmed = runCatching {
                        CallDndShizukuClient.withCommandService(
                            log = {},
                        ) { session ->
                            active.isNotEmpty() &&
                                active.all { (slot, _) ->
                                    readImsState(
                                        session, slot,
                                        active.size <= 1,
                                    ) ==
                                        CallDndImsReadState
                                            .Registered
                                }
                        }
                    }.getOrDefault(false)
                    if (confirmed) {
                        update {
                            it.copy(
                                restoreOutcome =
                                    CallDndImsRestoreOutcome
                                        .Confirmed,
                            )
                        }
                        CallDndNotifications.cancelRestorePrompt()
                        appendLog(
                            "restore auto-confirmed: every " +
                                "active card reads registered " +
                                "again, unverified banner " +
                                "cleared",
                        )
                    }
                    return@withLock
                }
                // A restart re-verification deferred for
                // Shizuku runs now that it is ready.
                if (persisted.state == CallDndFeatureState.On &&
                    persisted.restartReverifyPending
                ) {
                    launchRestartReverify(
                        "shizuku ready after restart",
                    )
                    return@withLock
                }
                val active = refreshAvailableSlots()
                // Read each recorded card in the slot it
                // occupies now, mapped by subscription id —
                // never the recorded slot number, which may
                // hold another card after a SIM move. A card
                // that cannot be mapped confirms nothing.
                val legacyMaskRestore = callDndLegacyMaskRestore(
                    persisted.maskRestoreRequired,
                    persisted.slots.map { it.maskChanged },
                )
                val recorded = persisted.slots.filter {
                    callDndSlotRestoreRequired(
                        persisted.state,
                        it.restoreRequired, it.imsDisabled,
                        callDndEffectiveMaskChanged(
                            it.maskChanged, legacyMaskRestore,
                        ),
                        it.disabledPackages.isNotEmpty(),
                    )
                }
                val mapping = callDndRestoreSlotMapping(
                    recorded.map { it.slot to it.subscriptionId },
                    active,
                )
                val verifiedOff = runCatching {
                    CallDndShizukuClient.withCommandService(
                        log = {},
                    ) { session ->
                        if (recorded.isEmpty() ||
                            mapping.any { it == null }
                        ) {
                            return@withCommandService null
                        }
                        val states = mapping.filterNotNull()
                            .map { slot ->
                                readImsState(
                                    session, slot,
                                    active.size <= 1,
                                )
                            }
                        // IMS alone never upgrades to
                        // verified: every card's network
                        // lock must also read back confirmed
                        // against its recorded original. An
                        // unknown original, an unreadable
                        // mask, or a lock no longer in place
                        // keeps the claim unverified (a lost
                        // lock reads false and re-verifies).
                        var maskConfirmed = true
                        var maskLost = false
                        for ((slotSnapshot, currentSlot) in
                            recorded.zip(mapping)) {
                            val original =
                                slotSnapshot.originalMaskBinary
                            val locked = original?.let {
                                NetworkMask.lockedMask(it)
                            }
                            if (slotSnapshot
                                    .maskOriginalUnknown ||
                                original == null ||
                                locked == null
                            ) {
                                maskConfirmed = false
                                continue
                            }
                            val (_, currentMask) = readMask(
                                session, currentSlot!!,
                            )
                            if (currentMask == null) {
                                maskConfirmed = false
                            } else if (!NetworkMask
                                    .maskLockConfirmed(
                                        currentMask, locked,
                                    )
                            ) {
                                maskConfirmed = false
                                maskLost = true
                            }
                        }
                        when {
                            states.any {
                                it == CallDndImsReadState.Registered
                            } || maskLost -> false
                            states.isNotEmpty() && states.all {
                                it ==
                                    CallDndImsReadState.NotRegistered
                            } && maskConfirmed -> true
                            else -> null
                        }
                    }
                }.getOrNull()
                // A refresh that cannot read the state back
                // (failed/token-less read, unmapped card,
                // mask no longer confirmable) downgrades a
                // verified claim to unverified: the claim is
                // only as good as the last read-back, and a
                // stale true must not outlive the evidence.
                // The next successful read re-upgrades it.
                if (verifiedOff != persisted.imsVerifiedOff &&
                    (verifiedOff != null ||
                        persisted.imsVerifiedOff == true)
                ) {
                    update { it.copy(imsVerifiedOff = verifiedOff) }
                    appendLog(
                        "ims read-back refreshed: " +
                            "verifiedOff=$verifiedOff",
                    )
                    showOngoingIfOn()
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

    /**
     * Manual restore: normal turn-off and emergency restore.
     * Always allowed from pending-restore, however many
     * automatic attempts already failed — the retry budget
     * bounds only the automatic path, never the user's tap.
     * A failed manual attempt re-arms a finite automatic
     * retry cycle spaced by backoff, so IMS gets time to
     * re-register without the user having to keep tapping,
     * and the cycle still stops on its own.
     */
    suspend fun restore(): CallDndActionResult = mutex.withLock {
        // The manual attempt supersedes any armed retry alarm
        // (same PendingIntent as the auto-off alarm); failure
        // below arms a fresh one, success leaves none.
        cancelAlarm()
        val result = restoreLocked()
        if (!result.success &&
            persisted.state == CallDndFeatureState.PendingRestore
        ) {
            val next = System.currentTimeMillis() +
                callDndAutoRestoreBackoffMillis(0)
            update {
                it.copy(
                    autoRestoreAttempts = 0,
                    nextAutoRestoreAtMillis = next,
                )
            }
            scheduleAutoRestoreRetryAlarm(next)
            appendLog(
                "manual restore did not finish " +
                    "(outcome=${persisted.restoreOutcome}); " +
                    "automatic retry at $next, or tap restore " +
                    "again / force-clear the record",
            )
        }
        result
    }

    @Volatile private var autoRestoreQueued: Boolean = false

    /** Last gate decision logged, so 15-second refreshes that
     *  keep asking do not spam the log while backing off. */
    private var lastAutoRestoreGateLog: String? = null

    /**
     * Auto-off alarm firing. [intentDeadline] is the deadline the
     * alarm was armed for, carried in the intent so an early or
     * stale firing is recognisable in the log. Firing before the
     * current deadline never restores early and never drops the
     * auto-off: it re-arms for the real deadline.
     */
    suspend fun restoreFromAlarm(intentDeadline: Long? = null) {
        // Coalesce: the page and home refresh ask every 15
        // seconds while overdue, and each ask used to queue a
        // full restore behind the mutex — with an unreadable
        // IMS read-back that queue never drained. One queued
        // or running automatic attempt is enough; later asks
        // return at once and the backoff gate below decides
        // when the next attempt may run.
        synchronized(this) {
            if (autoRestoreQueued) return
            autoRestoreQueued = true
        }
        try {
            restoreFromAlarmCoalesced(intentDeadline)
        } finally {
            synchronized(this) { autoRestoreQueued = false }
        }
    }

    private suspend fun restoreFromAlarmCoalesced(
        intentDeadline: Long?,
    ) {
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
                    showOngoing()
                    CallDndActionResult(true)
                }
                CallDndAlarmAction.RestoreNow -> {
                    val now = System.currentTimeMillis()
                    when (callDndAutoRestoreDecision(
                        persisted.state,
                        persisted.autoRestoreAttempts,
                        persisted.nextAutoRestoreAtMillis,
                        now,
                    )) {
                        CallDndAutoRestoreDecision.Wait -> {
                            scheduleAutoRestoreRetryAlarm(
                                persisted.nextAutoRestoreAtMillis,
                            )
                            logAutoRestoreGateOnce(
                                "wait:${persisted.autoRestoreAttempts}:" +
                                    persisted.nextAutoRestoreAtMillis,
                                "automatic restore backing off " +
                                    "until " +
                                    "${persisted.nextAutoRestoreAtMillis} " +
                                    "(outcome=" +
                                    "${persisted.restoreOutcome}); " +
                                    "not re-issuing ims-enable yet",
                            )
                            CallDndActionResult(
                                false,
                                CallDndActionError.RestoreFailed,
                            )
                        }
                        CallDndAutoRestoreDecision.Stop -> {
                            // Prompt once when the budget runs
                            // out, not on every 15-second
                            // refresh that keeps asking.
                            if (logAutoRestoreGateOnce(
                                    "stop:" +
                                        persisted.autoRestoreAttempts,
                                    "automatic restore retries " +
                                        "stopped after " +
                                        "${persisted.autoRestoreAttempts} " +
                                        "failed attempts (outcome=" +
                                        "${persisted.restoreOutcome}); " +
                                        "tap restore to retry or " +
                                        "force-clear the record",
                                )
                            ) {
                                CallDndNotifications
                                    .showRestorePrompt(simLabel())
                            }
                            CallDndActionResult(
                                false,
                                CallDndActionError.RestoreFailed,
                            )
                        }
                        CallDndAutoRestoreDecision.Allow -> {
                            attempted = true
                            appendLog(
                                "auto turn-off due, restoring " +
                                    "(automatic attempt " +
                                    "${persisted.autoRestoreAttempts + 1}" +
                                    "/$CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS)",
                            )
                            val attemptResult = restoreLocked()
                            if (!attemptResult.success) {
                                registerAutoRestoreFailure()
                            }
                            attemptResult
                        }
                    }
                }
            }
        }
        // Notify on success, and once when the automatic
        // budget runs out — not on every failed retry.
        if (attempted &&
            (result.success ||
                persisted.autoRestoreAttempts >=
                CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS)
        ) {
            CallDndNotifications.showRestoreResult(
                result.success,
                label,
                unverified = result.restoreOutcome ==
                    CallDndImsRestoreOutcome.Unverified,
            )
        }
    }

    /** True when this gate decision was logged (first time). */
    private fun logAutoRestoreGateOnce(
        key: String,
        line: String,
    ): Boolean {
        if (lastAutoRestoreGateLog == key) return false
        lastAutoRestoreGateLog = key
        appendLog(line)
        return true
    }

    /**
     * Records a failed automatic attempt: counts it against
     * the finite budget and spaces the next retry out, so an
     * unreadable or still-unregistered IMS is retried a few
     * times over minutes — giving asynchronous registration
     * time — and then left for the user's tap or force-clear
     * instead of looping.
     */
    private fun registerAutoRestoreFailure() {
        if (persisted.state != CallDndFeatureState.PendingRestore) {
            return
        }
        val attempts = persisted.autoRestoreAttempts + 1
        val next = if (
            attempts >= CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS
        ) {
            null
        } else {
            System.currentTimeMillis() +
                callDndAutoRestoreBackoffMillis(attempts)
        }
        update {
            it.copy(
                autoRestoreAttempts = attempts,
                nextAutoRestoreAtMillis = next,
            )
        }
        appendLog(
            "automatic restore attempt $attempts/" +
                "$CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS did not " +
                "finish (outcome=${persisted.restoreOutcome}); " +
                if (next != null) {
                    "next automatic retry at $next"
                } else {
                    "automatic retries stopped, tap restore " +
                        "to retry or force-clear the record"
                },
        )
        if (next != null) scheduleAutoRestoreRetryAlarm(next)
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
        val maskOriginalUnknownOwed = wasOff &&
            persisted.restoreOutcome ==
            CallDndImsRestoreOutcome.MaskOriginalUnknown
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
                        restoreRequired = true,
                        // Emergency restore must not overwrite
                        // an owed mask-original-unknown record
                        // with a clean one: carry the marker so
                        // the restore stays pending on the
                        // unknown original instead of clearing
                        // to Off as if everything restored.
                        maskChanged = maskOriginalUnknownOwed,
                        maskOriginalUnknown =
                            maskOriginalUnknownOwed,
                    )
                }
            } else {
                // Merge recorded activeSlots cards that have
                // no snapshot (legacy records) into the
                // restore list instead of skipping them.
                val snapshotSlots =
                    persisted.slots.map { it.slot }.toSet()
                val mergedSlots = persisted.slots +
                    recorded.filter { it !in snapshotSlots }
                        .map { slot ->
                            CallDndSlotSnapshot(
                                slot = slot,
                                subscriptionId = activeSlots
                                    .firstOrNull {
                                        it.first == slot
                                    }?.second,
                                originalMaskRaw = "",
                                originalMaskBinary = null,
                                imsPackage = null,
                                restoreRequired = true,
                            )
                        }
                mergedSlots.ifEmpty {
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
                            restoreRequired = true,
                        )
                    }
                }
            }
        if (slots.isEmpty()) {
            if (wasOff) {
                appendLog("emergency restore blocked: no active SIM slot")
                return CallDndActionResult(false, CallDndActionError.NoSim)
            }
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf("no recorded slot snapshot"),
                    restoreOutcome =
                        CallDndImsRestoreOutcome.CommandFailed,
                )
            }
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
                    maskRestoreRequired =
                        maskOriginalUnknownOwed,
                    activeSlots = slots.map { slot -> slot.slot },
                    slots = slots,
                    failures = emptyList(),
                    restoreOutcome =
                        CallDndImsRestoreOutcome.NotAttempted,
                    autoRestoreAttempts = 0,
                    nextAutoRestoreAtMillis = null,
                )
            }
            appendLog(
                "emergency restore started, slots=" +
                    slots.map { it.slot },
            )
        }
        appendLog("restore requested, slots=${slots.map { it.slot }}")
        val (restoredSlots, failedSlots, outcome) =
            try {
                CallDndShizukuClient.withCommandService(::appendLog) { session ->
                    restoreSlots(session, slots, activeSlots)
                }
            } catch (throwable: Throwable) {
                appendLog(
                    "restore failed: ${throwable.message ?: throwable.javaClass.simpleName}",
                )
                Triple(
                    emptyList<Int>(),
                    slots.map { it.slot },
                    CallDndImsRestoreOutcome.CommandFailed,
                )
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
                    restoreOutcome = outcome,
                    autoRestoreAttempts = 0,
                    nextAutoRestoreAtMillis = null,
                    restartReverifyPending = false,
                )
            }
            CallDndNotifications.cancelOngoing()
            // The pending-restore prompt is owed no longer;
            // an unverified result re-posts its own prompt
            // from the caller after this returns.
            CallDndNotifications.cancelRestorePrompt()
            appendLog(
                if (outcome == CallDndImsRestoreOutcome.Unverified) {
                    "restore accepted unverified slots=" +
                        "$restoredSlots, state off; no " +
                        "registration token to confirm with, " +
                        "please verify by phone call, " +
                        "emergency restore stays available"
                } else {
                    "restored slots=$restoredSlots, state off"
                },
            )
            CallDndActionResult(
                true,
                restoredSlots = restoredSlots,
                restoreOutcome = outcome,
            )
        } else {
            update {
                it.copy(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf(
                        when (outcome) {
                            CallDndImsRestoreOutcome.NotRegistered ->
                                "ims still not registered after " +
                                    "ims-enable"
                            CallDndImsRestoreOutcome.Unreadable ->
                                "ims registration unreadable " +
                                    "after ims-enable"
                            CallDndImsRestoreOutcome
                                .MaskOriginalUnknown ->
                                "network mask original " +
                                    "unknown, lock not " +
                                    "written back"
                            else -> "restore command failed"
                        },
                    ),
                    restoreOutcome = outcome,
                )
            }
            CallDndNotifications.showRestorePrompt(simLabel())
            appendLog(
                "restore incomplete (outcome=$outcome), " +
                    "restored=$restoredSlots failed=$failedSlots; " +
                    "pending restore, tap restore to retry or " +
                    "force-clear the record",
            )
            CallDndActionResult(
                false,
                CallDndActionError.RestoreFailed,
                restoredSlots = restoredSlots,
                failedSlots = failedSlots,
                restoreOutcome = outcome,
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
        if (!callDndForceClearAllowed(
                persisted.state, persisted.restoreOutcome,
            )
        ) {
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
                restoreOutcome =
                    CallDndImsRestoreOutcome.NotAttempted,
                autoRestoreAttempts = 0,
                nextAutoRestoreAtMillis = null,
                restartReverifyPending = false,
            )
        }
        runCatching { CallDndNotifications.cancelOngoing() }
        runCatching { CallDndNotifications.cancelRestorePrompt() }
        appendLog(
            "pending restore record force-cleared by user; " +
                "no phone setting was changed and IMS may " +
                "still be off",
        )
        true
    }

    /**
     * Dial-test exit for an accepted but unverified restore
     * (Off + Unverified on a ROM with no registration token
     * to read back): the user called this phone from
     * another phone and it rang, so the restore is
     * confirmed by the only evidence that exists and the
     * permanent red banner clears. Without this exit (or
     * the automatic read-back in refreshImsRegistration)
     * the banner had no way to ever go away.
     */
    suspend fun confirmRestoreByDialTest(): Boolean =
        mutex.withLock {
            if (persisted.state != CallDndFeatureState.Off ||
                persisted.restoreOutcome !=
                CallDndImsRestoreOutcome.Unverified
            ) {
                return@withLock false
            }
            update {
                it.copy(
                    restoreOutcome =
                        CallDndImsRestoreOutcome.Confirmed,
                )
            }
            CallDndNotifications.cancelRestorePrompt()
            appendLog(
                "restore confirmed by user dial test; " +
                    "unverified banner cleared",
            )
            true
        }

    /**
     * Restores every recorded SIM, continuing past individual
     * failures. Each SIM is restored in the slot it occupies now
     * (mapped by subscription id from [activeSlots]); a recorded
     * SIM that is no longer active fails honestly and the card
     * now sitting in its old slot is never touched. Returns the
     * restored recorded slots, the failed recorded slots, and
     * the aggregated restore outcome (confirmed / still not
     * registered / read-back unreadable / command failed); a
     * slot counts as restored only when every required command
     * for it succeeded, any required mask read-back matches the
     * snapshot original, and the IMS read-back confirms restore
     * against the snapshot's original registration.
     */
    private fun restoreSlots(
        session: CallDndShizukuClient.CommandSession,
        slots: List<CallDndSlotSnapshot>,
        activeSlots: List<Pair<Int, Int?>>,
    ): Triple<List<Int>, List<Int>, CallDndImsRestoreOutcome> {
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
        val legacyMaskRestore = callDndLegacyMaskRestore(
            persisted.maskRestoreRequired,
            distinctSlots.map { it.maskChanged },
        )
        fun restoreRequired(slot: CallDndSlotSnapshot): Boolean =
            callDndSlotRestoreRequired(
                persisted.state,
                slot.restoreRequired, slot.imsDisabled,
                // Effective, not raw: a legacy pending record
                // whose only mask mark is the global flag
                // derives mask-changed for every card; the raw
                // per-slot false skipped the whole card and
                // restore reported success touching nothing.
                callDndEffectiveMaskChanged(
                    slot.maskChanged, legacyMaskRestore,
                ),
                slot.disabledPackages.isNotEmpty(),
            )
        fun maskRequired(slot: CallDndSlotSnapshot): Boolean =
            restoreRequired(slot) &&
                callDndEffectiveMaskChanged(
                    slot.maskChanged, legacyMaskRestore,
                )

        val failed = mutableSetOf<Int>()
        val commandOk = mutableSetOf<Int>()
        // Cards whose mask original is unknown restore IMS
        // but stay failed / pending-restore, never 已还原
        // and never cleared to Off.
        val maskUnknownSlots = mutableSetOf<Int>()
        for ((slot, currentSlot) in effective) {
            if (!restoreRequired(slot)) {
                // Turn-on never reached this card: restore
                // must not touch it at all.
                appendLog(
                    "slot ${slot.slot} was never restricted, " +
                        "restore leaves it alone",
                )
                continue
            }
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
                    // Unknown original: writing a guessed
                    // mask back would be a fake restore.
                    // IMS still restores; the outcome is
                    // independently unverified.
                    appendLog(
                        "slot ${slot.slot} original mask " +
                            "unknown, mask not written back, " +
                            "restore stays pending for " +
                            "this card",
                    )
                    maskUnknownSlots += slot.slot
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
                // Already counted unverified above; no
                // read-back can confirm an unknown original.
                continue
            }
            val readBack = session.execute("get-mask", currentSlot)
            // Command success first: a failed get-mask that
            // happens to print the original confirms
            // nothing, and its output is not parsed at all.
            val parsed = if (readBack.success) {
                NetworkMask.parse(readBack.stdout.trim())
            } else {
                null
            }
            if (!callDndMaskRestoreConfirmed(
                    readBack.success,
                    parsed?.let { NetworkMask.toTypes(it) },
                    NetworkMask.toTypes(original),
                )
            ) {
                appendLog(
                    "mask restore verify mismatch on slot " +
                        "${slot.slot} (now slot $currentSlot)",
                )
                failed += slot.slot
            }
        }
        // IMS 回读：重新注册是异步的，未确认前按
        // IMS_RESTORE_REREAD_DELAYS_MS 延迟复读（合计约
        // 14 秒），不立刻重发 ims-enable 打断注册；原本就没
        // 注册的卡（快照 originalImsRegistered=false）启用命令
        // 成功即回到原状，不要求它注册出一个原本没有的状态。
        // 原本注册着或原始状态不明的卡：读到已注册才确认；
        // 明确未注册是 NotRegistered 落 PendingRestore；每次
        // 读都成功但全无注册 token 的是 Unverified，按命令
        // 成功接受但单独上报、保留拨测提示与紧急还原，绝不
        // 假报恢复正常；读命令失败/超时或 token 判不了是
        // Unreadable 落 PendingRestore，不当无状态接受。
        val allowUntagged = activeSlots.size <= 1
        val toConfirm = effective.filter { (slot, currentSlot) ->
            currentSlot != null && slot.slot in commandOk &&
                slot.slot !in failed
        }
        val readings =
            mutableMapOf<Int, MutableList<CallDndImsReadState>>()
        var attempt = 0
        while (true) {
            for ((slot, currentSlot) in toConfirm) {
                val confirmed = callDndImsRestoreConfirmed(
                    slot.originalImsRegistered,
                    readings[slot.slot].orEmpty(),
                )
                if (attempt > 0 && confirmed) continue
                readings.getOrPut(slot.slot) { mutableListOf() } +=
                    readImsState(
                        session, currentSlot!!, allowUntagged,
                        logReason = true,
                    )
            }
            val unconfirmed = toConfirm.filter { (slot, _) ->
                !callDndImsRestoreConfirmed(
                    slot.originalImsRegistered,
                    readings[slot.slot].orEmpty(),
                )
            }
            if (unconfirmed.isEmpty() ||
                attempt >= IMS_RESTORE_REREAD_DELAYS_MS.size
            ) {
                break
            }
            if (!sleepBeforeReread(
                    IMS_RESTORE_REREAD_DELAYS_MS[attempt],
                )
            ) {
                break
            }
            attempt++
        }
        val outcomes = mutableListOf<CallDndImsRestoreOutcome>()
        for ((slot, currentSlot) in toConfirm) {
            val slotReadings = readings[slot.slot].orEmpty()
            val slotOutcome = callDndImsRestoreOutcome(
                slot.originalImsRegistered, slotReadings,
            )
            outcomes += slotOutcome
            if (slotOutcome ==
                CallDndImsRestoreOutcome.Confirmed
            ) {
                appendLog(
                    "ims read-back slot ${slot.slot} " +
                        "(now slot $currentSlot): restore " +
                        "confirmed, original=" +
                        "${slot.originalImsRegistered} " +
                        "readings=$slotReadings",
                )
            } else if (slotOutcome ==
                CallDndImsRestoreOutcome.Unverified
            ) {
                // Every read succeeded and none carried a
                // registration token: this ROM exposes no
                // state to confirm with. Accepted on command
                // success, reported unverified — never as
                // confirmed normal.
                appendLog(
                    "ims read-back slot ${slot.slot} " +
                        "(now slot $currentSlot): no token, " +
                        "restore accepted unverified on " +
                        "command success; please verify by " +
                        "phone call",
                )
            } else {
                appendLog(
                    "ims read-back slot ${slot.slot} " +
                        "(now slot $currentSlot): restore " +
                        "unconfirmed (outcome=$slotOutcome), " +
                        "original=" +
                        "${slot.originalImsRegistered} " +
                        "readings=$slotReadings, pending restore " +
                        "(retry or force-clear)",
                )
                failed += slot.slot
            }
        }
        if (maskUnknownSlots.isNotEmpty()) {
            // Unknown mask original: the lock is still in
            // place and cannot be written back, so the
            // record must stay in pending-restore. Clearing
            // to Off here deleted the only record and left
            // the card locked with nothing to restore from.
            failed += maskUnknownSlots
            outcomes +=
                CallDndImsRestoreOutcome.MaskOriginalUnknown
        }
        val allSlots = distinctSlots
            .filter { restoreRequired(it) }
            .map { it.slot }.distinct().sorted()
        // Slots that never reached the IMS read-back (command
        // failed, recorded SIM gone, mask mismatch) are a
        // command failure, not an unreadable registration.
        val readBackSlots = toConfirm.map { it.first.slot }.toSet()
        for (slot in allSlots) {
            if (slot in failed && slot !in readBackSlots) {
                outcomes += CallDndImsRestoreOutcome.CommandFailed
            }
        }
        return Triple(
            allSlots.filter { it !in failed },
            allSlots.filter { it in failed },
            callDndAggregateImsRestoreOutcome(outcomes),
        )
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
     * Deadline + exact-permission state + really-armed
     * exactness the current alarm was armed for. Refresh
     * paths call scheduleAlarm freely; it only actually
     * re-schedules when this key changes (or [force] is
     * set after boot/update/early firing, where the old
     * alarm may be gone even though the key looks the
     * same), so a revoked permission falls back to
     * inexact, a granted one upgrades to exact, and
     * neither spams the log. Permission granted but the
     * exact call failed is keyed inexact, so a later
     * refresh retries exact (throttled below) instead of
     * swallowing the fallback as already scheduled.
     */
    private var scheduledAlarmKey:
        Triple<Long, Boolean, Boolean>? = null

    /** Last failed exact-alarm attempt, for retry throttling. */
    private var lastExactAlarmFailAt: Long = 0L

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
                scheduledRetryAt = null
                return
            }
            val granted = exactAlarmGranted()
            val stored = scheduledAlarmKey
            if (!force && stored != null &&
                stored.first == deadline &&
                stored.second == granted &&
                (stored.third || !granted ||
                    System.currentTimeMillis() -
                    lastExactAlarmFailAt <
                    EXACT_ALARM_RETRY_THROTTLE_MS)
            ) {
                return
            }
            val exactScheduled = granted &&
                runCatching {
                    manager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadline,
                        alarmPendingIntent(deadline),
                    )
                }.isSuccess
            if (exactScheduled) {
                lastAlarmExact = true
                scheduledAlarmKey = callDndRetryAlarmKey(
                    deadline, granted, armedExact = true,
                )
                scheduledRetryAt = null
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
                if (granted) {
                    lastExactAlarmFailAt =
                        System.currentTimeMillis()
                }
                // Only remember the key when an alarm really got
                // armed; a total failure retries on next refresh.
                // Keyed armedExact=false so the exact alarm is
                // retried after the throttle, not swallowed.
                scheduledAlarmKey = if (inexactScheduled) {
                    callDndRetryAlarmKey(
                        deadline, granted, armedExact = false,
                    )
                } else {
                    null
                }
                if (inexactScheduled) scheduledRetryAt = null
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
        scheduledRetryAt = null
    }

    /** Retry time the current alarm was armed for, if it is a
     *  restore-retry alarm rather than the auto-off alarm. */
    private var scheduledRetryAt:
        Triple<Long, Boolean, Boolean>? = null

    private var lastRetryExactAlarmFailAt: Long = 0L

    /**
     * Arms the alarm for the next automatic restore retry, so
     * the finite retry cycle runs even with the app closed
     * instead of depending on the 15-second page/home refresh
     * (which is what used to re-run restore in a loop). Same
     * PendingIntent as the auto-off alarm: firing lands in
     * [restoreFromAlarm], where the backoff/budget gate
     * decides. Idempotent for the same retry time.
     */
    private fun scheduleAutoRestoreRetryAlarm(atMillis: Long?) {
        // Idempotent per (retry time, exact permission,
        // really-armed exactness): a permission change
        // re-arms the same retry time instead of being
        // swallowed, and an inexact fallback after a
        // failed exact call retries exact after the
        // throttle instead of posing as exact.
        val granted = exactAlarmGranted()
        val stored = scheduledRetryAt
        if (atMillis == null || (stored != null &&
                stored.first == atMillis &&
                stored.second == granted &&
                (stored.third || !granted ||
                    System.currentTimeMillis() -
                    lastRetryExactAlarmFailAt <
                    EXACT_ALARM_RETRY_THROTTLE_MS))
        ) {
            return
        }
        runCatching {
            val manager = app.getSystemService(AlarmManager::class.java)
                ?: return
            val exactScheduled = granted &&
                runCatching {
                    manager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        atMillis,
                        alarmPendingIntent(atMillis),
                    )
                }.isSuccess
            val scheduled = exactScheduled ||
                runCatching {
                    manager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        atMillis,
                        alarmPendingIntent(atMillis),
                    )
                }.isSuccess
            if (granted && !exactScheduled) {
                lastRetryExactAlarmFailAt =
                    System.currentTimeMillis()
            }
            scheduledRetryAt = if (scheduled) {
                callDndRetryAlarmKey(
                    atMillis, granted, exactScheduled,
                )
            } else {
                null
            }
            if (scheduled) {
                scheduledAlarmKey = null
                appendLog(
                    "automatic restore retry alarm scheduled " +
                        "at $atMillis",
                )
            } else {
                appendLog(
                    "automatic restore retry alarm scheduling " +
                        "failed; opening the app will retry",
                )
            }
        }
    }

    /** dumpsys' own exit code, reported by the command
     *  service on stderr (the pipeline exit code is sort's). */
    private val DUMPSYS_EXIT_MARKER =
        Regex("__DUSTSKIP_DUMPSYS_EXIT__=(-?\\d+)")
    private val AWK_EXIT_MARKER =
        Regex("__DUSTSKIP_AWK_EXIT__=(-?\\d+)")

    private const val ALARM_REQUEST_CODE = 1201
    private const val MAX_LOG_CHARS = 30_000
    private const val IMS_READBACK_THROTTLE_MS = 60_000L

    /** Exact-alarm retry spacing after a failed exact call. */
    private const val EXACT_ALARM_RETRY_THROTTLE_MS =
        5 * 60_000L

    /**
     * Waits before delayed IMS re-reads on turn-on:
     * deregistration lags the disable command, so judgement
     * waits through these re-reads instead of trusting the
     * first reading.
     */
    private val IMS_REREAD_DELAYS_MS = listOf(1_500L, 3_000L)

    /**
     * Waits before delayed IMS re-reads on restore. IMS
     * re-registration after ims-enable is slower than
     * deregistration (network re-attach plus SIP register),
     * so restore waits longer — about 14 seconds across four
     * readings — before judging a slot still-not-registered
     * or unreadable, instead of failing at 4.5 seconds and
     * re-issuing ims-enable into the registration it just
     * started. Anything still unconfirmed after this is
     * retried by the spaced automatic cycle, not immediately.
     */
    private val IMS_RESTORE_REREAD_DELAYS_MS =
        listOf(2_000L, 4_000L, 8_000L)
}
