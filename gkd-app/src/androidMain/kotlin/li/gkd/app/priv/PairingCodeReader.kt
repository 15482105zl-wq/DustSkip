package li.gkd.app.priv

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import li.gkd.app.META
import li.gkd.app.logging.LogUtils
import li.gkd.app.resources.*
import li.gkd.app.util.ToastUtils
import priv.kit.ui.PrivilegeUi

/**
 * 配对时从系统设置的弹窗里读 6 位配对码，填进本应用配对通知的回复框。
 * 只有配对通知正在等输入时才读屏。
 * 授权时在设置/Shizuku 的应用列表里自动滚动定位到本应用项，只滚动不点击。
 */
object PairingCodeReader {
    private const val CHANNEL_ID = "priv_ui_adb_pairing"
    private const val MAX_NODES = 300
    private const val MAX_SCROLL_NODES = 600
    private const val MAX_SCROLL_ATTEMPTS = 30
    private const val SCROLL_INTERVAL_MILLIS = 700L
    private val CODE = Regex("""\d{6}""")
    private val ENDPOINT = Regex("""\d{1,3}(\.\d{1,3}){3}\s*[:：]\s*\d{2,5}""")
    private val LIST_MARKERS =
        listOf(
            "已安装的应用",
            "已安装服务",
            "无障碍服务",
            "已授权应用",
            "授权应用",
            "应用列表",
            "Installed apps",
            "Installed services",
            "Accessibility services",
        )

    private var job: Job? = null
    private var lastCode: String? = null
    private var scrollPackage: String? = null
    private var scrollDone = false
    private var scrollAttempts = 0
    private var lastScrollAt = 0L

    fun onEvent(service: AccessibilityService, scope: CoroutineScope, event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        val isSettings = packageName.contains("settings", ignoreCase = true)
        val isShizuku = packageName.contains("shizuku", ignoreCase = true)
        if (!isSettings && !isShizuku) return
        if (isSettings) readPairingCode(service, scope)
        scrollToApp(service, packageName, isShizuku)
    }

    private fun readPairingCode(service: AccessibilityService, scope: CoroutineScope) {
        if (replyAction(service) == null) {
            // 配对通知不再等输入：本轮配对已结束（成功、手动输完或被滑掉），
            // 下次同一码再出现时允许重新自动填，不再被 lastCode 拦住。
            lastCode = null
            return
        }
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
            // 三次都提交了，通知还在等输入：自动填没落袋（比如对方的
            // result key 对不上），别静默失败，提示用户手动输；
            // 同时清掉 lastCode，配对弹窗再出现时同一码可以重试。
            delay(3000L)
            if (replyAction(service) != null) {
                lastCode = null
                ToastUtils.show(Res.string.pairing_code_autofill_failed.getSync())
            }
        }
    }

    /**
     * 授权进行中（配对通知在等输入，或想要特权服务但还没连上）时，
     * 在应用列表里把本应用项滚到可见处；定位到一次就停，不跟用户抢滚动。
     */
    private fun scrollToApp(service: AccessibilityService, packageName: String, isShizuku: Boolean) {
        if (packageName != scrollPackage) {
            scrollPackage = packageName
            scrollDone = false
            scrollAttempts = 0
        }
        if (scrollDone) return
        val pairingWaiting = replyAction(service) != null
        val authWanted =
            runCatching { PrivilegeUi.desiredEnabled.value }.getOrDefault(false) &&
                privilegeContextFlow.value == null
        if (!pairingWaiting && !authWanted) return
        val root = service.rootInActiveWindow ?: return
        val appNames =
            setOfNotNull(runCatching { META.appName }.getOrNull(), "DustSkip")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var target: AccessibilityNodeInfo? = null
        var scrollable: AccessibilityNodeInfo? = null
        var scrollableHeight = -1
        var isAppList = isShizuku
        while (queue.isNotEmpty() && visited < MAX_SCROLL_NODES) {
            val node = queue.removeFirst()
            visited++
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text in appNames || desc in appNames) target = node
            if (!isAppList && LIST_MARKERS.any { it in text }) isAppList = true
            if (
                node.isScrollable &&
                    node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    }
            ) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (bounds.height() > scrollableHeight) {
                    scrollableHeight = bounds.height()
                    scrollable = node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::add)
            }
        }
        if (target != null) {
            if (target.isVisibleToUser) {
                scrollDone = true
            } else if (
                target.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id,
                    )
            ) {
                scrollDone = true
            }
            return
        }
        // 列表里还没滚到本应用项（虚拟列表屏外项不在节点树里）：
        // 只在确认是应用列表页时才向前滚，避免乱滚设置主页。
        if (!isAppList || scrollable == null) return
        val now = System.currentTimeMillis()
        if (now - lastScrollAt < SCROLL_INTERVAL_MILLIS) return
        if (scrollAttempts >= MAX_SCROLL_ATTEMPTS) {
            scrollDone = true
            return
        }
        lastScrollAt = now
        scrollAttempts++
        if (!scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            // 已滚到底还没找到，停下不再抢滚动。
            scrollDone = true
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
