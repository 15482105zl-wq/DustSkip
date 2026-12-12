package li.gkd.app.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.ui.state.BaseViewModel

class CallDndViewModel : BaseViewModel() {
    val shizukuStatus: StateFlow<CallDndShizukuStatus>
        field = MutableStateFlow(callDndShizukuStatus())

    val probeRunning: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val probeReport: StateFlow<String?>
        field = MutableStateFlow(null)

    val probeError: StateFlow<String?>
        field = MutableStateFlow(null)

    /** Non-null while the not-ready dialog for this status is showing. */
    val notReadyDialog: StateFlow<CallDndShizukuStatus?>
        field = MutableStateFlow(null)

    fun refreshStatus() {
        shizukuStatus.value = callDndShizukuStatus()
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

    /** Probe phase: the round button only runs the read-only probe. */
    fun onProbeButtonClick() {
        if (probeRunning.value) return
        refreshStatus()
        when (val status = shizukuStatus.value) {
            CallDndShizukuStatus.Ready -> runProbe()
            CallDndShizukuStatus.Unsupported -> Unit
            else -> notReadyDialog.value = status
        }
    }

    private fun runProbe() {
        probeRunning.value = true
        probeError.value = null
        scope.launch {
            try {
                probeReport.value = callDndRunProbe()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                probeError.value = error.message ?: error.javaClass.simpleName
            } finally {
                probeRunning.value = false
                refreshStatus()
            }
        }
    }
}
