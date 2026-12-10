package li.gkd.app.priv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 系统无线调试配对码通知里截到的最新配对码。
 *
 * 由 [PairingCodeListenerService] 写入，特权服务页读到后喂给 priv-ui 的配对框。
 * 只存最新一条；特权服务页每次最多喂一次，喂完即清；超过有效期不再喂。
 */
data class CapturedPairingCode(
    val code: String,
    val capturedAtMillis: Long,
)

object PairingCodeAutofill {
    /** 配对码有效期：系统配对码几分钟就过期，只喂刚截到的码。 */
    const val MAX_AGE_MILLIS = 3 * 60 * 1000L

    private val capturedCodeFlow = MutableStateFlow<CapturedPairingCode?>(null)

    val capturedCode: StateFlow<CapturedPairingCode?> = capturedCodeFlow

    fun capture(code: String) {
        capturedCodeFlow.value = CapturedPairingCode(code, System.currentTimeMillis())
    }

    fun consume() {
        capturedCodeFlow.value = null
    }
}
