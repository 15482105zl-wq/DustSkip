package li.gkd.app.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.ui.state.BaseViewModel

/** One-shot messages the page turns into toasts. */
enum class CarrierQuietMessage {
    TurnedOn,
    TurnedOff,
    Checked,
    Partial,
    RestoreIncomplete,
    Failed,
    NoComponent,
    Unsupported,
}

class CarrierQuietViewModel : BaseViewModel() {
    val shizukuStatus: StateFlow<CallDndShizukuStatus>
        field = MutableStateFlow(callDndShizukuStatus())

    val snapshot: StateFlow<CarrierQuietUiSnapshot> =
        carrierQuietStateFlow()

    val busy: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Non-null while the not-ready dialog for this status is showing. */
    val notReadyDialog: StateFlow<CallDndShizukuStatus?>
        field = MutableStateFlow(null)

    val showFirstConfirm: StateFlow<Boolean>
        field = MutableStateFlow(false)

    init {
        carrierQuietRefreshInstalled()
    }

    fun refreshStatus() {
        shizukuStatus.value = callDndShizukuStatus()
        carrierQuietRefreshInstalled()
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

    /** Master switch: on silences, off restores. */
    fun onToggleClick(onMessage: (CarrierQuietMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        val current = snapshot.value
        when {
            !current.supported ->
                onMessage(CarrierQuietMessage.Unsupported)
            !current.anyInstalled ->
                onMessage(CarrierQuietMessage.NoComponent)
            // Switch already displays off but the restore is
            // unfinished: tapping it retries the restore instead
            // of turning back on.
            current.restoreIncomplete -> turnOff(onMessage)
            current.enabled -> turnOff(onMessage)
            shizukuStatus.value == CallDndShizukuStatus.Ready ->
                if (current.firstConfirmSeen) {
                    turnOn(onMessage)
                } else {
                    showFirstConfirm.value = true
                }
            shizukuStatus.value == CallDndShizukuStatus.Unsupported ->
                onMessage(CarrierQuietMessage.Unsupported)
            else -> notReadyDialog.value = shizukuStatus.value
        }
    }

    fun confirmFirstTurnOn(onMessage: (CarrierQuietMessage) -> Unit) {
        showFirstConfirm.value = false
        carrierQuietMarkFirstConfirmSeen()
        turnOn(onMessage)
    }

    fun dismissFirstConfirm() {
        showFirstConfirm.value = false
    }

    private fun turnOn(onMessage: (CarrierQuietMessage) -> Unit) {
        runAction(
            action = { carrierQuietTurnOn() },
            success = CarrierQuietMessage.TurnedOn,
            onMessage = onMessage,
        )
    }

    private fun turnOff(onMessage: (CarrierQuietMessage) -> Unit) {
        if (shizukuStatus.value != CallDndShizukuStatus.Ready) {
            notReadyDialog.value = shizukuStatus.value
            return
        }
        runAction(
            action = { carrierQuietTurnOff() },
            success = CarrierQuietMessage.TurnedOff,
            onMessage = onMessage,
        )
    }

    /**
     * 重新执行: switch already on but not fully silenced. Silences
     * again directly; the original permission record is kept.
     */
    fun rerun(onMessage: (CarrierQuietMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        val current = snapshot.value
        when {
            !current.supported ->
                onMessage(CarrierQuietMessage.Unsupported)
            !current.anyInstalled ->
                onMessage(CarrierQuietMessage.NoComponent)
            !current.enabled -> Unit
            shizukuStatus.value == CallDndShizukuStatus.Ready ->
                runAction(
                    action = { carrierQuietRerun() },
                    success = CarrierQuietMessage.TurnedOn,
                    onMessage = onMessage,
                )
            shizukuStatus.value == CallDndShizukuStatus.Unsupported ->
                onMessage(CarrierQuietMessage.Unsupported)
            else -> notReadyDialog.value = shizukuStatus.value
        }
    }

    /**
     * 再次关闭恢复: the switch displays off but the last restore
     * was not confirmed complete. Runs the restore again with the
     * kept original-permission records.
     */
    fun retryRestore(onMessage: (CarrierQuietMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        val current = snapshot.value
        when {
            !current.supported ->
                onMessage(CarrierQuietMessage.Unsupported)
            !current.anyInstalled ->
                onMessage(CarrierQuietMessage.NoComponent)
            !current.restoreIncomplete -> Unit
            shizukuStatus.value == CallDndShizukuStatus.Ready ->
                turnOff(onMessage)
            shizukuStatus.value == CallDndShizukuStatus.Unsupported ->
                onMessage(CarrierQuietMessage.Unsupported)
            else -> notReadyDialog.value = shizukuStatus.value
        }
    }

    fun check(onMessage: (CarrierQuietMessage) -> Unit) {
        if (busy.value) return
        refreshStatus()
        val current = snapshot.value
        when {
            !current.supported ->
                onMessage(CarrierQuietMessage.Unsupported)
            !current.anyInstalled ->
                onMessage(CarrierQuietMessage.NoComponent)
            shizukuStatus.value == CallDndShizukuStatus.Ready ->
                runAction(
                    action = { carrierQuietCheck() },
                    success = CarrierQuietMessage.Checked,
                    onMessage = onMessage,
                )
            shizukuStatus.value == CallDndShizukuStatus.Unsupported ->
                onMessage(CarrierQuietMessage.Unsupported)
            else -> notReadyDialog.value = shizukuStatus.value
        }
    }

    private fun runAction(
        action: suspend () -> CarrierQuietActionResult,
        success: CarrierQuietMessage,
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        busy.value = true
        scope.launch {
            try {
                val result = action()
                onMessage(
                    when {
                        result.success -> success
                        result.error ==
                            CarrierQuietActionError.NoComponent ->
                            CarrierQuietMessage.NoComponent
                        result.error ==
                            CarrierQuietActionError.Unsupported ->
                            CarrierQuietMessage.Unsupported
                        result.error ==
                            CarrierQuietActionError.ShizukuNotReady -> {
                            notReadyDialog.value = callDndShizukuStatus()
                            CarrierQuietMessage.Failed
                        }
                        result.error ==
                            CarrierQuietActionError.RestoreIncomplete ->
                            CarrierQuietMessage.RestoreIncomplete
                        snapshot.value.attention ->
                            CarrierQuietMessage.Partial
                        else -> CarrierQuietMessage.Failed
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CarrierQuietMessage.Failed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }
}
