package li.gkd.app.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.ui.state.BaseViewModel

/** One-shot messages the page turns into toasts. */
sealed interface CallDndMessage {
    data object RestoreSuccess : CallDndMessage

    /** Restore finished; names the slots that were actually restored. */
    data class RestoreSuccessSlots(val slots: List<Int>) : CallDndMessage

    /**
     * Restore accepted on command success but unverified:
     * no registration token to confirm with, test by call.
     */
    data object RestoreUnverified : CallDndMessage

    /** Some slots restored, some did not; both are named. */
    data class RestorePartial(
        val restoredSlots: List<Int>,
        val failedSlots: List<Int>,
    ) : CallDndMessage

    data object RestoreFailed : CallDndMessage
    data object RestoreNoSim : CallDndMessage
    data object NoSim : CallDndMessage
    data object SelectedSimUnavailable : CallDndMessage
    data object ForceCleared : CallDndMessage
    data object CommandFailed : CallDndMessage
    data object PendingRestore : CallDndMessage

    /** Exact-alarm guide left without granting; nothing was turned on. */
    data object ExactAlarmNotTurnedOn : CallDndMessage
}

class CallDndViewModel : BaseViewModel() {
    val shizukuStatus: StateFlow<CallDndShizukuStatus>
        field = MutableStateFlow(callDndShizukuStatus())

    val snapshot: StateFlow<CallDndUiSnapshot> = callDndStateFlow()

    val busy: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Non-null while the not-ready dialog for this status is showing. */
    val notReadyDialog: StateFlow<CallDndShizukuStatus?>
        field = MutableStateFlow(null)

    val showFirstConfirm: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val showExactAlarmGuide: StateFlow<Boolean>
        field = MutableStateFlow(false)

    init {
        callDndCheckExpiredOnOpen()
    }

    fun refreshStatus() {
        shizukuStatus.value = callDndShizukuStatus()
        callDndCheckExpiredOnOpen()
    }

    fun dismissNotReadyDialog() {
        notReadyDialog.value = null
    }

    fun requestAuthorization(onDenied: () -> Unit) {
        scope.launch {
            val status = callDndRequestShizukuAuthorization()
            shizukuStatus.value = status
            if (status == CallDndShizukuStatus.NotAuthorized) onDenied()
        }
    }

    /**
     * Round button: turn on when off, restore when on or pending
     * restore. Pending restore always has an in-app exit, even
     * with no notification permission and auto-off set to never.
     */
    fun onToggleClick(onMessage: (CallDndMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        when (snapshot.value.state) {
            CallDndFeatureState.On,
            CallDndFeatureState.PendingRestore,
            -> restore(onMessage)
            CallDndFeatureState.Unsupported -> Unit
            CallDndFeatureState.Off -> {
                when (val status = shizukuStatus.value) {
                    CallDndShizukuStatus.Ready ->
                        if (snapshot.value.firstConfirmSeen) {
                            maybeGuideExactAlarmThenTurnOn(onMessage)
                        } else {
                            showFirstConfirm.value = true
                        }
                    CallDndShizukuStatus.Unsupported -> Unit
                    else -> notReadyDialog.value = status
                }
            }
        }
    }

    fun confirmFirstTurnOn(onMessage: (CallDndMessage) -> Unit) {
        showFirstConfirm.value = false
        callDndMarkFirstConfirmSeen()
        maybeGuideExactAlarmThenTurnOn(onMessage)
    }

    fun dismissFirstConfirm() {
        showFirstConfirm.value = false
    }

    private var pendingTurnOn: ((CallDndMessage) -> Unit)? = null

    private fun maybeGuideExactAlarmThenTurnOn(onMessage: (CallDndMessage) -> Unit) {
        val current = snapshot.value
        if (current.autoOff != CallDndAutoOff.Never && !current.exactAlarmGranted) {
            pendingTurnOn = onMessage
            showExactAlarmGuide.value = true
        } else {
            turnOn(onMessage)
        }
    }

    /**
     * Guide first, turn on after: going to settings or cancelling
     * never turns the feature on. After granting, the user taps
     * turn on again and the guide no longer shows.
     */
    fun dismissExactAlarmGuide(openSettings: Boolean) {
        showExactAlarmGuide.value = false
        if (openSettings) callDndOpenExactAlarmSettings()
        val next = pendingTurnOn
        pendingTurnOn = null
        // Going to settings: the guide text already said to come
        // back and tap again. Cancelling gets the toast instead.
        if (!openSettings) next?.invoke(CallDndMessage.ExactAlarmNotTurnedOn)
    }

    private fun turnOn(onMessage: (CallDndMessage) -> Unit) {
        busy.value = true
        scope.launch {
            try {
                val result = callDndTurnOn()
                if (!result.success) {
                    onMessage(
                        when (result.error) {
                            CallDndActionError.NoSim -> CallDndMessage.NoSim
                            CallDndActionError.SelectedSimUnavailable ->
                                CallDndMessage.SelectedSimUnavailable
                            CallDndActionError.PendingRestore ->
                                CallDndMessage.PendingRestore
                            CallDndActionError.ShizukuNotReady -> {
                                notReadyDialog.value = callDndShizukuStatus()
                                CallDndMessage.CommandFailed
                            }
                            else -> CallDndMessage.CommandFailed
                        },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CallDndMessage.CommandFailed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }

    fun restore(onMessage: (CallDndMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        if (shizukuStatus.value != CallDndShizukuStatus.Ready) {
            notReadyDialog.value = shizukuStatus.value
            return
        }
        busy.value = true
        scope.launch {
            try {
                val result = callDndRestore()
                onMessage(
                    when {
                        result.success &&
                            result.restoreOutcome ==
                            CallDndImsRestoreOutcome.Unverified ->
                            CallDndMessage.RestoreUnverified
                        result.success && result.restoredSlots.isNotEmpty() ->
                            CallDndMessage.RestoreSuccessSlots(result.restoredSlots)
                        result.success -> CallDndMessage.RestoreSuccess
                        result.error == CallDndActionError.NoSim ->
                            CallDndMessage.RestoreNoSim
                        result.restoredSlots.isNotEmpty() &&
                            result.failedSlots.isNotEmpty() ->
                            CallDndMessage.RestorePartial(
                                result.restoredSlots,
                                result.failedSlots,
                            )
                        else -> CallDndMessage.RestoreFailed
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CallDndMessage.RestoreFailed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }


    fun setSimSelection(selection: CallDndSimSelection) {
        callDndSetSimSelection(selection)
    }

    fun setSimSlots(slots: List<Int>) {
        callDndSetSimSlots(slots)
    }

    /**
     * Force-clear exit for a pending restore that cannot finish
     * (damaged record, SIM removed). Confirmed on the page first.
     */
    fun forceClearPendingRestore(onMessage: (CallDndMessage) -> Unit) {
        if (busy.value) return
        if (!callDndForceClearAllowed(
                snapshot.value.state,
                snapshot.value.restoreOutcome,
            )
        ) {
            return
        }
        busy.value = true
        scope.launch {
            try {
                if (callDndForceClearPendingRestore()) {
                    onMessage(CallDndMessage.ForceCleared)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CallDndMessage.RestoreFailed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }

    /**
     * Dial-test exit for an unverified restore: the user
     * called this phone and it rang, so the banner clears
     * instead of staying red forever on a ROM that exposes
     * no registration state to read back.
     */
    fun confirmRestoreByDialTest(onMessage: (CallDndMessage) -> Unit) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                if (callDndConfirmRestoreByDialTest()) {
                    onMessage(CallDndMessage.RestoreSuccess)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CallDndMessage.RestoreFailed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }

    fun setAutoOff(autoOff: CallDndAutoOff) {
        callDndSetAutoOff(autoOff)
        refreshStatus()
    }
}
