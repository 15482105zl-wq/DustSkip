package li.gkd.app.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.ui.state.BaseViewModel

/** One-shot messages the page turns into toasts. */
enum class CallDndMessage {
    RestoreSuccess,
    RestoreFailed,
    SelfCheckFailed,
    NoSim,
    CommandFailed,
    PendingRestore,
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

    /** Round button: turn on when off, turn off when on, blocked when pending. */
    fun onToggleClick(onMessage: (CallDndMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        when (snapshot.value.state) {
            CallDndFeatureState.On -> restore(onMessage)
            CallDndFeatureState.PendingRestore -> onMessage(CallDndMessage.PendingRestore)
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

    /** Guide dismissed either way: turn on proceeds, fallback if ungranted. */
    fun dismissExactAlarmGuide(openSettings: Boolean) {
        showExactAlarmGuide.value = false
        if (openSettings) callDndOpenExactAlarmSettings()
        val next = pendingTurnOn
        pendingTurnOn = null
        if (next != null) turnOn(next)
    }

    private fun turnOn(onMessage: (CallDndMessage) -> Unit) {
        busy.value = true
        scope.launch {
            try {
                val result = callDndTurnOn()
                if (!result.success) {
                    onMessage(
                        when (result.error) {
                            CallDndActionError.SelfCheckFailed ->
                                CallDndMessage.SelfCheckFailed
                            CallDndActionError.NoSim -> CallDndMessage.NoSim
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
                    if (result.success) CallDndMessage.RestoreSuccess
                    else CallDndMessage.RestoreFailed,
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

    fun setMode(mode: CallDndMode) {
        callDndSetMode(mode)
    }

    fun setSimSelection(selection: CallDndSimSelection) {
        callDndSetSimSelection(selection)
    }

    fun setAutoOff(autoOff: CallDndAutoOff) {
        callDndSetAutoOff(autoOff)
        refreshStatus()
    }
}
