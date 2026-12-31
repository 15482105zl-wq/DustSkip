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
    ChainTurnedOff,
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
        liveCheck()
    }

    private var liveCheckRunning = false

    /**
     * Page poll read-back: while the page is open, re-read the
     * real component state from the system instead of showing
     * the last operation's snapshot forever. Silent (no toast, no
     * busy spinner) and merged: a poll that lands while a check
     * or a manual action is running is dropped.
     */
    private fun liveCheck() {
        if (busy.value || liveCheckRunning) return
        if (shizukuStatus.value != CallDndShizukuStatus.Ready) return
        val current = snapshot.value
        if (!current.supported) return
        liveCheckRunning = true
        scope.launch {
            try {
                carrierQuietCheck()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Read-back failure keeps the last snapshot; the
                // next poll tries again.
            } finally {
                liveCheckRunning = false
                shizukuStatus.value = callDndShizukuStatus()
            }
        }
    }

    /** Suspending refresh for click decisions: the snapshot read
     *  right after is fresh, never the one a queued refresh had
     *  not replaced yet. */
    private suspend fun refreshStatusAwait() {
        shizukuStatus.value = callDndShizukuStatus()
        carrierQuietRefreshInstalledAwait()
    }

    /**
     * Runs a click decision after a suspending refresh. busy is
     * set before launching so a second tap cannot queue another
     * decision behind the refresh; it stays set while the action
     * the decision started runs (runAction clears it), and is
     * cleared here when the decision started no action.
     */
    private fun decideAfterRefresh(
        onMessage: (CarrierQuietMessage) -> Unit,
        decide: ((CarrierQuietMessage) -> Unit) -> Boolean,
    ) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            var actionStarted = false
            try {
                refreshStatusAwait()
                actionStarted = decide(onMessage)
            } finally {
                if (!actionStarted) busy.value = false
            }
        }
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
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                // Turning off always has an exit, even when every
                // component was uninstalled meanwhile: the
                // controller writes the switch off then.
                current.restoreIncomplete ->
                    return@decideAfterRefresh turnOff(message)
                current.enabled ->
                    return@decideAfterRefresh turnOff(message)
                !current.anyInstalled ->
                    message(CarrierQuietMessage.NoComponent)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready ->
                    if (current.firstConfirmSeen) {
                        return@decideAfterRefresh turnOn(message)
                    } else {
                        showFirstConfirm.value = true
                    }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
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

    /** Returns true when an action was started (busy stays set
     *  until runAction clears it). */
    private fun turnOn(
        onMessage: (CarrierQuietMessage) -> Unit,
    ): Boolean {
        runAction(
            action = { carrierQuietTurnOn() },
            success = CarrierQuietMessage.TurnedOn,
            onMessage = onMessage,
        )
        return true
    }

    private fun turnOff(
        onMessage: (CarrierQuietMessage) -> Unit,
    ): Boolean {
        // Nothing executable left to restore (all uninstalled or
        // system-skipped): turning off needs no Shizuku.
        if (snapshot.value.anyExecutableInstalled &&
            shizukuStatus.value != CallDndShizukuStatus.Ready
        ) {
            notReadyDialog.value = shizukuStatus.value
            return false
        }
        runAction(
            action = { carrierQuietTurnOff() },
            success = CarrierQuietMessage.TurnedOff,
            onMessage = onMessage,
        )
        return true
    }

    /**
     * 重新执行: switch already on but not fully silenced. Silences
     * again directly; the original permission record is kept.
     */
    fun rerun(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.anyInstalled ->
                    message(CarrierQuietMessage.NoComponent)
                !current.enabled -> Unit
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready -> {
                    runAction(
                        action = { carrierQuietRerun() },
                        success = CarrierQuietMessage.TurnedOn,
                        onMessage = message,
                    )
                    return@decideAfterRefresh true
                }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    /**
     * 再次关闭恢复: the switch displays off but the last restore
     * was not confirmed complete. Runs the restore again with the
     * kept original-permission records.
     */
    fun retryRestore(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.restoreIncomplete -> Unit
                // Retry stays available with no component left:
                // that is how the switch gets written off.
                !current.anyExecutableInstalled ->
                    return@decideAfterRefresh turnOff(message)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready ->
                    return@decideAfterRefresh turnOff(message)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    fun check(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.anyInstalled ->
                    message(CarrierQuietMessage.NoComponent)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready -> {
                    runAction(
                        action = { carrierQuietCheck() },
                        success = CarrierQuietMessage.Checked,
                        onMessage = message,
                    )
                    return@decideAfterRefresh true
                }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    /**
     * 关闭联网限制总开关： only offered after a completed
     * restore while the master switch is still on. The page
     * confirms first, with the other-programs explanation.
     */
    fun chainOff(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.showChainOff -> Unit
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready -> {
                    runAction(
                        action = { carrierQuietChainOff() },
                        success = CarrierQuietMessage.ChainTurnedOff,
                        onMessage = message,
                    )
                    return@decideAfterRefresh true
                }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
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
