package li.gkd.app.priv

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import li.gkd.app.logging.LogUtils

/**
 * 配对时从系统设置的弹窗里读 6 位配对码，填进本应用配对通知的回复框。
 * 只有配对通知正在等输入时才读屏。
 */
object PairingCodeReader {
    private const val CHANNEL_ID = "priv_ui_adb_pairing"
    private const val MAX_NODES = 300
    private val CODE = Regex("""\d{6}""")
    private val ENDPOINT = Regex("""\d{1,3}(\.\d{1,3}){3}\s*[:：]\s*\d{2,5}""")

    private var job: Job? = null
    private var lastCode: String? = null

    fun onEvent(service: AccessibilityService, scope: CoroutineScope, event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        if (!packageName.contains("settings", ignoreCase = true)) return
        if (replyAction(service) == null) return
        val root = service.rootInActiveWindow ?: return
        val code = findCode(root) ?: return
        if (code == lastCode) return
        lastCode = code
        job?.cancel()
        job = scope.launch {
            // 端口可能还没搜到，通知仍在等输入就再试，最多三次
            for (wait in longArrayOf(1500L, 4000L, 5000L)) {
                delay(wait)
                val action = replyAction(service) ?: return@launch
                submit(service, action, code)
            }
        }
    }

    private fun replyAction(service: AccessibilityService): Notification.Action? =
        service.getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.filter { it.notification.channelId == CHANNEL_ID }
            ?.flatMap { it.notification.actions?.toList().orEmpty() }
            ?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }

    private fun submit(service: AccessibilityService, action: Notification.Action, code: String) {
        val inputs = action.remoteInputs ?: return
        val intent = Intent()
        val results = Bundle().apply { putCharSequence(inputs[0].resultKey, code) }
        RemoteInput.addResultsToIntent(inputs, intent, results)
        try {
            action.actionIntent.send(service, 0, intent)
        } catch (e: Exception) {
            LogUtils.i("配对码提交失败: ${e.message}")
        }
    }

    /** 同一窗口里同时有“IP:端口”和单独的 6 位数，才认定是配对弹窗。 */
    private fun findCode(root: AccessibilityNodeInfo): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var code: String? = null
        var hasEndpoint = false
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val text = node.text?.toString().orEmpty()
            if (ENDPOINT.containsMatchIn(text)) hasEndpoint = true
            val compact = text.filterNot { it.isWhitespace() }
            if (CODE.matches(compact)) code = compact
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::add)
            }
        }
        return code.takeIf { hasEndpoint }
    }
}
