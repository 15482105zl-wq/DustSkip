package com.dustan.skipread.island

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.resources.*
import li.gkd.app.service.A11yService
import li.gkd.app.util.ToastUtils
import com.dustan.skipread.speak.SpeakEngine
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 活跃来电回放是否 offer 上岛：只有来电、勿扰没拦下、
 * 岛上还没有的才 offer。勿扰被拦的不 offer（与实时到达
 * 同口径，绕过/匹配已含在种子的 dndBlocked 里），但
 * 调用方仍登记追踪，挂断移除/名单对账照常清抑制。
 */
fun shouldOfferReplayedCall(
    seed: IslandController.ActiveNotificationSeed,
    alreadyOnIsland: Boolean,
): Boolean = seed.isCall && !seed.dndBlocked && !alreadyOnIsland

/**
 * 待附着监听去重门：同一窗口同一条只挂一次附着监听。
 * render/看门狗在窗口待附着期间会反复判定真弹，每次都
 * addOnAttachStateChangeListener 会在同一窗口叠一串监听，
 * 附着那一刻全部触发重复判定。换窗口或换条时放行重新挂
 * （调用方先摘旧监听），附着/摘除后 clear 放行下一次。
 */
class PendingAttachListenerGate {
    private var root: Any? = null
    private var key: String? = null

    /** true=这次要挂（并记下）；同窗口同条已在等返回 false。 */
    fun shouldRegister(root: Any, key: String): Boolean {
        if (this.root === root && this.key == key) return false
        this.root = root
        this.key = key
        return true
    }

    /** 监听已触发/被摘时清掉记录；不是当前记录的不动。 */
    fun clear(root: Any, key: String) {
        if (this.root === root && this.key == key) {
            this.root = null
            this.key = null
        }
    }
}

/**
 * Dust 岛悬浮窗控制器。独立包、独立存储；所有入口 try/catch，
 * 异常只收岛，绝不影响四功能与启动。不改 Application.onCreate，
 * 由 SpeakService 转发通知事件时懒启动。
 *
 * 形：顶部状态栏行黑胶囊，中心对准 DisplayCutout 挖孔中心
 * （无挖孔居中），宽/高/圆角弹簧回弹（Overshoot 近似），
 * 内容晚浮现；排队小泡独立占位在岛右侧，不压岛；
 * 听歌常驻左专辑图右声波。
 * 普通悬浮窗盖不住状态栏/锁屏：展开往下让，锁屏只念不弹。
 * 锁屏/横屏/全屏抑制统一收在 render 里判定：已显示的岛
 * 锁屏或转横屏主动收起，解锁或转回竖屏恢复。
 */
object IslandController {
    private const val TAG = "DustIsland"

    // Orphaned outcome counts older than this are pruned at
    // removal points; younger ones may be in-flight forwards.
    private const val OUTCOME_ORPHAN_GRACE_MS = 60_000L
    private val handler = Handler(Looper.getMainLooper())
    private val state = IslandLogic.State()
    private var windowManager: WindowManager? = null
    private var root: FrameLayout? = null
    private var islandView: LinearLayout? = null
    private var bubbleView: TextView? = null
    private var iconView: ImageView? = null
    private var titleView: TextView? = null
    private var bodyView: TextView? = null
    private var waveView: WaveView? = null
    // 静音/电池图标自绘，不用 emoji（字体缺字乱码、基线偏顶）。
    private var muteView: StatusIconView? = null
    // 子通知真弹登记回调：排队/抑制/建窗失败时先存着，
    // 真露面（render 成功且窗口可见）才报真弹；没露面就
    // 被移除/过期/收起则报没弹，调用方回滚占位不永久 hold。
    private class PendingShown(
        val onShown: () -> Unit,
        val onNotShown: () -> Unit,
        // Content fingerprint this callback belongs to: a
        // same-key update replacing the event must not let
        // the new content's display mark the old text as
        // shown. Null only for legacy call sites.
        val fingerprint: String? = null,
    )

    private val pendingShownCallbacks =
        mutableMapOf<String, MutableList<PendingShown>>()
    // 待附着真弹监听去重：同窗口同条只挂一次（见
    // PendingAttachListenerGate），换窗/换条先摘旧监听再挂新。
    private val pendingAttachGate = PendingAttachListenerGate()
    private var pendingAttachListener:
        View.OnAttachStateChangeListener? = null
    private var pendingAttachRoot: View? = null
    // 常驻形象（默认关）：闲时趴在小胶囊下沿偏右探头，内容来让位。
    private var mascotView: ImageView? = null
    // 手动帧循环（约 30fps）：同一时间只一条，停帧即移除回调。
    private var mascotFrameRunnable: Runnable? = null
    // 每帧只看的本地标志：动画开关缓存与抑制标志，靠设置
    // 回调/广播/insets 回调即时更新，不每帧读偏好查系统。
    private var mascotAnimationEnabledCache = false
    private var mascotSuppressedCache = false
    // 手动帧相位起点：重画重启循环不重置，相位连续不跳变。
    private var mascotAnimationStartedAt = 0L
    // 呼吸启动代次：启动推迟到窗口附着后，期间停动画/重画
    // 递增作废迟到的启动，不让旧启动抢占新状态。
    private var mascotAnimationGeneration = 0
    private var mascotBitmap: Bitmap? = null
    private var mascotBitmapKind: Int = IslandLogic.MASCOT_OFF
    // 自定义图缓存戳（文件修改时间+大小）：只按 kind 命中会让
    // 第二次选图仍显示旧图，换图后戳变了必须重新解码。
    private var mascotBitmapStamp: Long = 0L
    // 系统动画关了又开的恢复巡检（呼吸/声波），见
    // scheduleAnimationRecovery。
    private var animationRecoveryPending = false
    // 待回收旧形象图队列：连续切形象时多张旧图都排队回收，
    // 单槽会被后一张覆盖漏掉前一张不回收。
    private val pendingRecycleBitmaps = mutableListOf<Bitmap>()
    // 实际显示中的形象（触摸区按它判定，不按偏好：
    // 设置刚改、画面还没换的一帧不误判触摸范围）。
    private var displayedMascotKind: Int = IslandLogic.MASCOT_OFF
    // 上滑收起本轮标记：下一条通知或开关/形象设置变化恢复。
    private var mascotDismissedThisRound = false
    // 闲置形象正显示：render 据此先清闲置布局再画真实内容。
    // render 据此先清闲置布局再画真实内容。
    private var idleMascotShowing = false
    // 胶囊上方顶部预留（px）：按所选形象恒定（Waller B
    // 才有），闲置/内容/预览都保留，内容来走胶囊不跳位，
    // 负偏移时窗口顶钳 0、胶囊落在预留高度，头不裁。
    private var topReservePx = 0
    private var params: WindowManager.LayoutParams? = null
    private var appContext: Context? = null
    private var dismissRunnable: Runnable? = null
    // dismissRunnable 属于哪条当前条：非空不等于当前条计时还在
    // （已触发的旧 runnable、被抢占条的计时都可能残留），
    // 看门狗据此判断要不要补排。
    private var dismissRunnableForKey: String? = null
    // 卡死自恢复看门狗：当前条/预览/充电条在时每秒对账一次。
    private var watchdogRunnable: Runnable? = null
    // 已排看门狗的档位延迟：新当前条/预览进来档位变快时
    // 提前重排，不等慢档（充电 15 秒）到点才对账。
    private var watchdogScheduledDelayMs: Long? = null
    // 音乐常驻属于哪个媒体会话（token），同包名多会话时
    // 旧会话暂停不清新会话的常驻。
    private var musicSessionToken: Any? = null
    private var mediaController: MediaController? = null
    private var mediaCallback: MediaController.Callback? = null
    private var albumBitmap: Bitmap? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var wasPlugged = false
    // Manifest 电源接收器拉起时强制算一次插电过渡（进程刚被拉起，
    // wasPlugged 初始 false 且 sticky 初始值不算过渡，弹一下会漏）。
    private var forcePlugTransition = false
    // 两路插电广播（Manifest + 动态电量）同一次插电只弹一次。
    private val chargingPopGate = IslandLogic.ChargingPopGate()
    // 全屏避让：见过状态栏可见后它消失=竖屏全屏视频/游戏，抑制岛。
    private var seenStatusBarVisible = false
    private var fullscreenSuppressed = false
    private var suppressionRecheck: Runnable? = null
    // 动画管理：宽度动画与内容淡入回调都保存，统一取消防串扰。
    private var widthAnimator: ValueAnimator? = null
    private var fadeRunnable: Runnable? = null
    // 当前大小倍率，positionWindow 算小泡占位要用。
    private var islandScale = 1f
    // 试弹预览与真实队列隔离：不进 State，单独一份，结束即清。
    private var previewEvent: IslandLogic.Event? = null
    // 点岛回应用：通知 contentIntent 按 key 存（优先打开通知指向的
    // 页面，无则启动应用）；听歌存媒体会话 sessionActivity。
    // 点岛不停朗读，朗读靠音量键/晃动停（boss 定）。
    private val contentIntents = mutableMapOf<String, PendingIntent>()
    private var musicSessionActivity: PendingIntent? = null
    private var previewDismissRunnable: Runnable? = null
    // 悬浮窗权限被撤销标记：撤销期间清状态，恢复后对账充电/媒体。
    private var permissionRevoked = false
    /** 当前窗口层级类型，切无障碍/普通悬浮窗时据此重建窗口。 */
    private var currentWindowType: Int? = null
    private var queuePruneRunnable: Runnable? = null
    // 上次渲染签名：内容没变不整岛重画，只调宽度/小泡，防闪烁。
    private var lastRenderSignature: String? = null
    // 预览截止时刻：切层重建窗口只按剩余时长续排，绝不重置倒计时。
    private var previewDeadlineAt: Long? = null
    // 通知监听连接代次：断开/重连同步递增，旧连接排队的 post
    // 醒来时发现代次已变就作废，不清新连接的 provider/条目，
    // 也不拿旧会话名单覆盖新连接的状态。
    @Volatile
    private var listenerEpoch = 0L
    @Volatile
    private var listenerConnected = false
    // 显示代次：每次真正画出岛递增。异步 hide 捕获调用时的代次，
    // 执行时若已画过新岛则作废，不藏新岛。
    private var displayGeneration = 0L
    // 无障碍层 addView 失败记忆：按服务 instance 记，同一 instance
    // 不反复拆窗重试无障碍层，直接退普通层（或无普通权限时不重试）；
    // instance 变化或无障碍悬浮窗开关变化时清掉。
    private var failedA11yInstance: Any? = null
    private var failedA11yOverlayPref: Boolean? = null
    // removeView 失败的孤儿窗口：先藏起来记下，后续建窗/拆窗时
    // 反复尽力移除，不留可见孤儿。
    private val orphanWindows = mutableListOf<View>()
    // 刚 addView 的时刻：traversal 前 isAttachedToWindow 可能
    // 还是 false，这段时间内不误判成被系统摘掉而另建第二窗
    // （第一窗冻结可见成孤儿的根因）。
    private var windowAddedAt = 0L
    private var musicTransientSince = 0L

    private fun windowPendingAttach(view: View?): Boolean =
        view != null && !view.isAttachedToWindow &&
            windowAddedAt > 0L && now() - windowAddedAt < 1_500L
    // 已见种子：权限恢复/撤销期间记下的活跃通知 key+指纹，
    // 活跃期间不过期（不走 State 的 60 秒已见 TTL），通知移除
    // 或对账确认不活跃才清。指纹为 null 表示只知 key（重连名单）。
    private val seededActive = mutableMapOf<String, String?>()
    // 见过的来电 key（含手动收起被抑制的）：周期/事件对账时
    // 不在活跃名单就移除并清抑制，配合逻辑层抑制不靠 TTL 过期。
    private val trackedCallKeys = mutableSetOf<String>()
    // 来电 willSpeak 覆盖：逻辑层同 key 来电一律 UNCHANGED，
    // 声波标记变化靠这里覆盖渲染，不重置任何计时。
    private val callWillSpeakOverrides = mutableMapOf<String, Boolean>()
    private var callReconcileRunnable: Runnable? = null
    private var lastCallReconcileAt = 0L
    private var lastMusicWatchdogAt = 0L
    // 最近一次媒体会话名单：选中会话暂停/销毁且 provider 不可用时
    // 拿它对账选其他在播会话（控制器对象查的是实时状态）。
    private var lastKnownMediaControllers: List<MediaController> = emptyList()
    // ensureStarted 幂等：对账 post 未执行前重复调用不叠加。
    private var ensureStartedPostPending = false
    // 窗口真状态：岛页/首页读它，不拿开关+权限推测冒充已开启。
    private val windowStatusValue =
        MutableStateFlow(IslandLogic.WindowStatus.UNKNOWN)
    val windowStatusFlow: StateFlow<IslandLogic.WindowStatus> =
        windowStatusValue
    // 最近一次置建窗失败态的时刻：恢复入口清失败态时只清
    // 入口调用之前的那次失败，入口之后新发生的建窗失败
    // （如同一条通知的 render 又失败）不被迟到的清动作
    // 抹掉变假开启。
    private var windowFailedAt = 0L
    // 内部 insets 触摸区反射失败日志限流（60 秒记一次）。
    private var lastInsetsFailureLogAt = 0L
    // 建窗失败自恢复：重试链与已重试次数（成功清零）。
    private var windowRetryRunnable: Runnable? = null
    private var windowRetryAttempt = 0
    // 建窗重试耗尽时刻：冷却满后重置次数重新一轮。
    private var windowRetryExhaustedAt = 0L
    // 活跃通知种子失败重试次数（连上/开岛时清零，上限 3 次）。
    private var seedRetryAttempt = 0
    private var seedRetryRunnable: Runnable? = null
    private var lastSeedFailed = false
    // 媒体会话名单节流：上次处理时刻与尾随待处理名单。
    private var lastMediaSessionsAt = 0L
    private var pendingMediaSessions: List<MediaController>? = null
    private var mediaSessionsRunnable: Runnable? = null

    /**
     * 活跃媒体会话提供者，由 SpeakService 连上时注册、断开时清掉。
     * 开岛/授权恢复/重连时岛靠它主动查正在播放的会话。
     */
    @Volatile
    var mediaSessionsProvider: (() -> List<MediaController>?)? = null

    /**
     * 活跃通知种子：key + 内容指纹（指纹用 [notificationFingerprint] 算）。
     * isCall 的不种子化：来电靠追踪+活跃名单对账，种子化会把
     * 重连后的来电更新挡在门外不弹。
     */
    data class ActiveNotificationSeed(
        val key: String,
        val fingerprint: String?,
        val isCall: Boolean = false,
        // 来电回放用：重连/开岛时正通话的来电靠这些字段
        // 重新上岛登记，不等下一条更新。普通种子可不填。
        val packageName: String = "",
        val appLabel: String = "",
        val title: String = "",
        val body: String = "",
        val contentIntent: PendingIntent? = null,
        // 来电回放用：构造种子时按实时勿扰口径算好
        // （渠道绕过/过滤匹配已含在内，与通知到达时
        // 同一份判定），被拦的回放不 offer 上岛。
        val dndBlocked: Boolean = false,
    )

    /**
     * 活跃通知提供者，由 SpeakService 连上时注册、断开时清掉：
     * 返回当前活跃通知的 key+指纹名单，查不到返回 null 表示未知
     * （岛不对账、不清旧条目）。来电对账兜底与权限恢复种子化
     * 都靠它；未注册时这两项只能靠重连名单与撤销期间记录。
     */
    @Volatile
    var activeNotificationsProvider: (() -> List<ActiveNotificationSeed>?)?
        = null
        set(value) {
            field = value
            // provider 重新注册时复活来电周期对账链与看门狗：
            // 链曾因 provider 为空停掉，不能等下一通来电才恢复。
            val ctx = appContext
            if (value != null && ctx != null) {
                handler.post {
                    try {
                        scheduleCallReconcile(ctx)
                        scheduleWatchdog(ctx)
                    } catch (e: Exception) {
                        logSwallowed("windowPendingAttach#1", e)
                    }
                }
            }
        }

    /**
     * 通知内容指纹：普通通知按包名+标题+正文；来电只按包名+标题
     * （通话计时等正文变化不算新来电）。SpeakService 注册
     * [activeNotificationsProvider] 时用同一函数算指纹，
     * 与岛在 onNotification 里算的保持一致。
     */
    fun notificationFingerprint(
        packageName: String,
        title: String,
        body: String,
        isCall: Boolean,
    ): String = if (isCall) {
        "$packageName|call|$title"
    } else {
        "$packageName|$title|$body"
    }

    private const val ALBUM_MAX_PX = 96


    private fun now(): Long = System.currentTimeMillis()

    private fun setWindowStatus(status: IslandLogic.WindowStatus) {
        // 已是失败态又失败一次也要刷新失败时刻，恢复入口
        // 的时间护栏才分得清新旧失败。
        if (status == IslandLogic.WindowStatus.FAILED_NO_PERMISSION) {
            windowFailedAt = now()
        }
        if (windowStatusValue.value != status) {
            windowStatusValue.value = status
            Log.i(TAG, "window status: " + status.name)
        }
    }

    /**
     * 恢复入口统一清建窗失败态：权限/开关/服务恢复后旧
     * 失败作废、待重新判定，不拿它把已恢复的岛报成
     * 显示不了（假关），重试链一并取消（恢复路径随后
     * 对账重建，建不起来会重新置失败态+排重试）。
     * [failedBeforeOrAt] 是入口调用时刻：只清那之前的
     * 失败，入口之后新发生的失败不抹。默认全清（调用方
     * 与对账在同一 handler 消息内、无交错 render 时用）。
     */
    private fun clearFailedWindowStatus(
        failedBeforeOrAt: Long = Long.MAX_VALUE,
    ) {
        if (windowStatusValue.value ==
            IslandLogic.WindowStatus.FAILED_NO_PERMISSION &&
            windowFailedAt <= failedBeforeOrAt
        ) {
            setWindowStatus(IslandLogic.WindowStatus.UNKNOWN)
            cancelWindowRetry()
        }
    }

    /** 内部 insets 反射失败限流日志：60 秒最多记一次。 */
    private fun logInsetsFailure(e: Exception) {
        val t = now()
        if (IslandLogic.insetsFailureLogDue(lastInsetsFailureLogAt, t)) {
            lastInsetsFailureLogAt = t
            Log.w(TAG, "internal insets touch region failed", e)
        }
    }

    /** 空 catch 吞掉的失败按位置限流记日志：同位置 60 秒最多一次。 */
    private val swallowedFailureLogAt = mutableMapOf<String, Long>()

    private fun logSwallowed(where: String, e: Exception) {
        val t = now()
        val due = synchronized(swallowedFailureLogAt) {
            val last = swallowedFailureLogAt[where] ?: 0L
            if (IslandLogic.swallowedFailureLogDue(last, t)) {
                swallowedFailureLogAt[where] = t
                true
            } else {
                false
            }
        }
        if (due) Log.w(TAG, "swallowed failure: $where", e)
    }

    /**
     * 建窗失败自恢复：音乐/充电常驻与闲置形象还在等显示时，
     * 按退避间隔重试建窗+对账，不一直不显示。无障碍层失败
     * 且没普通权限时重试前清失败记忆，再试一次无障碍层
     * （系统状态可能已恢复）；岛关掉或没东西要显示就停。
     */
    private fun scheduleWindowRetry(context: Context) {
        if (windowRetryRunnable != null) return
        if (!IslandLogic.windowRetryAllowed(windowRetryAttempt)) {
            // 耗尽不永久放弃：冷却满后重置重新一轮，
            // 新内容/看门狗触发都能把岛救回来。
            if (IslandLogic.windowRetryResetDue(
                    windowRetryAttempt, windowRetryExhaustedAt, now(),
                )
            ) {
                windowRetryAttempt = 0
                windowRetryExhaustedAt = 0L
            } else {
                if (windowRetryExhaustedAt == 0L) {
                    windowRetryExhaustedAt = now()
                }
                return
            }
        }
        if (!IslandPrefs.enabled(context) && previewEvent == null) return
        val ctx = context.applicationContext
        val delay = IslandLogic.windowRetryDelayMs(windowRetryAttempt)
        windowRetryAttempt++
        lateinit var r: Runnable
        r = Runnable {
            if (windowRetryRunnable === r) windowRetryRunnable = null
            try {
                if (!IslandPrefs.enabled(ctx) && previewEvent == null) {
                    return@Runnable
                }
                val wantShow = state.showing != null ||
                    previewEvent != null || idleMascotWanted(ctx)
                if (!wantShow) return@Runnable
                if (!Settings.canDrawOverlays(ctx) &&
                    a11yFallbackRemembered(ctx)
                ) {
                    // 没普通权限只能靠无障碍层：清失败记忆重试。
                    failedA11yInstance = null
                    failedA11yOverlayPref = null
                }
                if (canShow(ctx)) {
                    permissionRevoked = false
                    // 重试只试建窗，不顺带对账/重画（副作用最小）；
                    // 建成后看门狗窗口对账负责把内容画出来。
                    ensureWindow(ctx)
                    if (root?.isAttachedToWindow == true) {
                        scheduleWatchdog(ctx)
                    }
                }
                // 还没建起来就继续退避重试，建起来由
                // ensureWindow 成功清零次数并取消链。
                if (root?.isAttachedToWindow != true) {
                    scheduleWindowRetry(ctx)
                }
            } catch (e: Exception) {
                logSwallowed("scheduleWindowRetry#empty1", e)
                scheduleWindowRetry(ctx)
            }
        }
        windowRetryRunnable = r
        handler.postDelayed(r, delay)
    }

    private fun cancelWindowRetry() {
        windowRetryRunnable?.let { handler.removeCallbacks(it) }
        windowRetryRunnable = null
        windowRetryAttempt = 0
        windowRetryExhaustedAt = 0L
    }

    /**
     * 抑制状态同步到逻辑层暂停：锁屏/横屏/全屏/熄屏期间
     * 当前条计时与排队 TTL 冻结，恢复时平移截止时刻并
     * 补排计时，不在看不见时把队列烧完。暂停切换时取消
     * 已排的自灭/排队清理计时，恢复切换时补排。
     */
    private fun syncSuppressionPause(context: Context) {
        val suppressed = isSuppressed(context)
        val changed = state.setPaused(suppressed, now())
        if (!changed) return
        if (suppressed) {
            cancelDismissTimer()
            cancelQueuePrune()
        } else {
            ensureCurrentTimer(context)
            scheduleQueuePrune(context)
            scheduleWatchdog(context)
        }
    }

    /**
     * 真露面才触发登记回调；没露面继续存着等下次 render。
     * 附着只认 isAttachedToWindow：刚 addView 还没 traversal
     * 的「待附着」窗口可能下一刻就被系统摘掉/建窗失败，
     * 那时报真弹会让调用方把没露过面的通知登记成已显示。
     * 只差附着一步时挂一次性附着监听，真附着那一刻再判定
     * （届时可能已换条/被抑制，判定会重新过一遍），不靠
     * 下一次通知更新碰运气补报。
     */
    private fun fireShownCallbackIfVisible(
        context: Context,
        key: String?,
    ) {
        if (key == null || pendingShownCallbacks.isEmpty()) return
        val rootView = root ?: return
        val fire = IslandLogic.shouldFireShownCallback(
            isCurrent = state.current?.key == key,
            previewShowing = previewEvent != null,
            rootVisible = rootView.visibility == View.VISIBLE,
            attachedOrPending = rootView.isAttachedToWindow,
            suppressed = isSuppressed(context),
        )
        if (!fire) {
            val onlyWaitingAttach =
                IslandLogic.shouldFireShownCallback(
                    isCurrent = state.current?.key == key,
                    previewShowing = previewEvent != null,
                    rootVisible =
                        rootView.visibility == View.VISIBLE,
                    attachedOrPending = true,
                    suppressed = isSuppressed(context),
                ) && !rootView.isAttachedToWindow
            if (onlyWaitingAttach &&
                pendingAttachGate.shouldRegister(rootView, key)
            ) {
                // 换窗/换条：旧监听先摘掉，不留在旧窗口上
                // 迟到触发、也不与新监听叠挂。
                pendingAttachListener?.let { old ->
                    pendingAttachRoot
                        ?.removeOnAttachStateChangeListener(old)
                }
                val ctx = context.applicationContext
                lateinit var listener: View.OnAttachStateChangeListener
                listener = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(
                        v: View,
                    ) {
                        v.removeOnAttachStateChangeListener(this)
                        if (pendingAttachListener === listener) {
                            pendingAttachListener = null
                            pendingAttachRoot = null
                        }
                        pendingAttachGate.clear(v, key)
                        handler.post {
                            fireShownCallbackIfVisible(ctx, key)
                        }
                    }

                    override fun onViewDetachedFromWindow(
                        v: View,
                    ) {
                        v.removeOnAttachStateChangeListener(this)
                        if (pendingAttachListener === listener) {
                            pendingAttachListener = null
                            pendingAttachRoot = null
                        }
                        pendingAttachGate.clear(v, key)
                    }
                }
                pendingAttachListener = listener
                pendingAttachRoot = rootView
                rootView.addOnAttachStateChangeListener(listener)
            }
            return
        }
        val callbacks = pendingShownCallbacks.remove(key) ?: return
        val current = state.current
        val currentFingerprint = current?.let {
            notificationFingerprint(
                it.packageName, it.title, it.body,
                it.kind == IslandLogic.Kind.CALL,
            )
        }
        callbacks.forEach { callback ->
            runCatching {
                if (callback.fingerprint == null ||
                    callback.fingerprint == currentFingerprint
                ) {
                    callback.onShown.invoke()
                } else {
                    // Same key, different content now shows:
                    // the old text never displayed, roll it
                    // back instead of registering it shown.
                    callback.onNotShown.invoke()
                }
            }
        }
    }

    /** 没真弹就清掉一条登记回调并回报没显示。 */
    private fun dropPendingShown(key: String?) {
        if (key == null) return
        val callbacks = pendingShownCallbacks.remove(key) ?: return
        callbacks.forEach { runCatching { it.onNotShown.invoke() } }
    }

    /** 全部没真弹的登记回调清掉并回报没显示（断开/撤销/关岛）。 */
    private fun dropAllPendingShown() {
        if (pendingShownCallbacks.isNotEmpty()) {
            val all = pendingShownCallbacks.values.flatten()
            pendingShownCallbacks.clear()
            all.forEach {
                runCatching { it.onNotShown.invoke() }
            }
        }
        // Same orphan prune as pruneShownCallbacks: after a
        // disconnect nothing is kept, so aged counts go.
        pendingOutcomes.pruneOrphans(
            emptySet(), now(), OUTCOME_ORPHAN_GRACE_MS,
        )
    }

    /** 清掉已不在当前/排队里的登记回调并回报没显示。 */
    private fun pruneShownCallbacks() {
        val keep = mutableSetOf<String>()
        state.current?.key?.let { keep.add(it) }
        keep.addAll(state.queuedKeys())
        if (pendingShownCallbacks.isNotEmpty()) {
            val stale = pendingShownCallbacks.keys
                .filter { it !in keep }
            stale.forEach { dropPendingShown(it) }
        }
        // Removal point for orphaned outcome counts: a lost
        // callback must not keep hasPendingEvent true forever
        // and defeat the caller's placeholder expiry. Keys
        // still current/queued/callbacked are kept however
        // old; younger entries may be in-flight forwards
        // whose post has not run yet.
        val keepOutcomes = keep + pendingShownCallbacks.keys
        pendingOutcomes.pruneOrphans(
            keepOutcomes, now(), OUTCOME_ORPHAN_GRACE_MS,
        )
    }

    /**
     * 活跃通知种子失败（provider 查不到/抛错）重试：最多
     * 3 次、间隔 3 秒，成功清零。种子没种上时旧通知更新
     * 可能误弹，重试把窗口关小；仍失败只记日志，下次
     * 重连/开岛对账还会再种。
     */
    private fun scheduleSeedRetry(context: Context) {
        if (seedRetryRunnable != null || seedRetryAttempt >= 3) return
        if (activeNotificationsProvider == null) return
        val ctx = context.applicationContext
        seedRetryAttempt++
        lateinit var r: Runnable
        r = Runnable {
            if (seedRetryRunnable === r) seedRetryRunnable = null
            try {
                if (!IslandPrefs.enabled(ctx)) return@Runnable
                seedActiveNotifications()
                if (lastSeedFailed) scheduleSeedRetry(ctx)
            } catch (e: Exception) {
                logSwallowed("scheduleSeedRetry#1", e)
            }
        }
        seedRetryRunnable = r
        handler.postDelayed(r, 3_000L)
    }

    private fun expandedOf(event: IslandLogic.Event?): Boolean =
        event?.let { IslandLogic.isExpanded(it) } ?: false

    /**
     * 冷启动叫醒（幂等，可重复调用）：注册充电/屏幕接收器，
     * 并对账充电常驻、媒体会话与活跃通知（种子化已见+来电兜底），
     * 不等下一条通知。调用方应在 SpeakService.onListenerConnected
     * 注册完两个 provider 后调用，也可在应用打开时调用；
     * 重复调用不重复注册接收器、不叠加对账 post。
     */
    fun ensureStarted(context: Context) {
        try {
            if (!IslandPrefs.enabled(context)) return
            appContext = context.applicationContext
            ensureReceivers(context)
            if (canShow(context)) {
                if (ensureStartedPostPending) return
                ensureStartedPostPending = true
                val epoch = listenerEpoch
                val entryAt = now()
                handler.post {
                    ensureStartedPostPending = false
                    try {
                        // 排队期间监听已断开：冷启动对账作废，
                        // 不拿旧状态复活条目；重连自带对账。
                        if (epoch != listenerEpoch && !listenerConnected) {
                            return@post
                        }
                        if (!canShow(context)) {
                            checkPermissionAtEntry(context)
                            return@post
                        }
                        permissionRevoked = false
                        // 打开应用/重连也是恢复入口：清旧建窗
                        // 失败态待对账重新判定，不残留假关；
                        // 只清入口之前的失败。
                        clearFailedWindowStatus(entryAt)
                        reconcileResidents(context)
                    } catch (e: Exception) {
                        logSwallowed("ensureStarted#1", e)
                    }
                }
            } else {
                checkPermissionAtEntry(context)
            }
        } catch (e: Exception) {
            logSwallowed("ensureStarted#2", e)
        }
    }

    /**
     * 悬浮窗权限可能变了（授权页返回、页面恢复、权限轮询发现翻转）：
     * 恢复就对账充电常住与媒体会话立即生效；被撤销就清状态，
     * 撤销期间拔电/暂停的常驻恢复后不复活。
     */
    fun onPermissionMaybeChanged(context: Context) {
        handler.post {
            try {
                if (!IslandPrefs.enabled(context)) return@post
                if (hasWindowPermission(context)) {
                    val wasRevoked = permissionRevoked
                    permissionRevoked = false
                    // 权限已恢复：旧的建窗失败状态作废待重新判定，
                    // 不拿它把已授权的岛报成显示不了。
                    clearFailedWindowStatus()
                    ensureReceivers(context)
                    if (wasRevoked || root?.isAttachedToWindow != true ||
                        batteryReceiver == null
                    ) {
                        reconcileResidents(context)
                    }
                } else {
                    cleanupForPermissionRevoked()
                }
            } catch (e: Exception) {
                logSwallowed("onPermissionMaybeChanged#1", e)
            }
        }
    }

    /** 入口权限检查：撤销清状态，恢复排对账（排在后续 offer 之前）。 */
    fun checkPermissionAtEntry(context: Context) {
        if (!IslandPrefs.enabled(context)) return
        if (!hasWindowPermission(context)) {
            if (!permissionRevoked) {
                handler.post {
                    try {
                        cleanupForPermissionRevoked()
                    } catch (e: Exception) {
                        logSwallowed("checkPermissionAtEntry#1", e)
                    }
                }
            }
        } else if (permissionRevoked) {
            // 与 onPermissionMaybeChanged 同一恢复口径：清旧
            // 建窗失败态。只清入口调用之前的失败——本条
            // 通知随后 render 若又建窗失败，那次新失败不被
            // 这个迟到的 post 抹掉。
            val entryAt = now()
            handler.post {
                try {
                    permissionRevoked = false
                    clearFailedWindowStatus(entryAt)
                    ensureReceivers(context)
                    reconcileResidents(context)
                } catch (e: Exception) {
                    logSwallowed("checkPermissionAtEntry#2", e)
                }
            }
        }
    }

    /** 权限撤销清理：当前/排队记已见后清，常驻条清但保留手动抑制。 */
    private fun cleanupForPermissionRevoked() {
        permissionRevoked = true
        val ctx = appContext
        // 撤销这一刻仍活跃的通知先种子化：恢复后这些旧通知的
        // 更新/repost 不再弹（活跃不过期，移除才清种子）。
        seedActiveNotifications()
        state.clearTransientForDisconnect(now())
        state.clearResidentsKeepSuppression()
        cancelPreview()
        cancelDismissTimer()
        cancelQueuePrune()
        cancelCallReconcile()
        cancelWatchdog()
        // 撤销期间来电追踪/声波覆盖一并清：状态已清，追踪留着
        // 只会让周期对账对着不存在的条空转；恢复后来电更新
        // 会重新登记追踪，旧来电靠状态里的抑制不重弹。
        trackedCallKeys.clear()
        callWillSpeakOverrides.clear()
        contentIntents.clear()
        dropAllPendingShown()
        musicSessionToken = null
        musicSessionActivity = null
        albumBitmap = null
        unregisterMediaCallback()
        teardownAll()
        // 真状态在全拆之后定：teardown 的统一重置/取消重试
        // 不把这里的失败状态与重试链冲掉。
        if (ctx != null && IslandPrefs.a11yOverlay(ctx) &&
            !Settings.canDrawOverlays(ctx) &&
            a11yFallbackRemembered(ctx)
        ) {
            setWindowStatus(IslandLogic.WindowStatus.FAILED_NO_PERMISSION)
            scheduleWindowRetry(ctx)
        }
    }

    /**
     * 种子化已见：把当前活跃通知的 key+指纹记入种子表。
     * provider 查不到（null）时保留已有种子、不清不增；
     * 查得到则以活跃名单为准修剪（不活跃的种子清掉，
     * 之后同 key 新通知能正常弹），已有指纹优先保留
     * （撤销期间实测记录比 provider 现算更准）。
     */
    /** 返回是否有当前条被对账移除（调用方负责重画/计时）。 */
    private fun seedActiveNotifications(
        providedSeeds: List<ActiveNotificationSeed>? = null,
        useProvidedSeeds: Boolean = false,
    ): Boolean {
        val provider = activeNotificationsProvider
        if (provider == null && !useProvidedSeeds) {
            lastSeedFailed = false
            return false
        }
        val seeds = if (useProvidedSeeds) {
            providedSeeds
        } else {
            try {
                provider?.invoke()
            } catch (e: Exception) {
                logSwallowed("seedActiveNotifications#empty1", e)
                null
            }
        }
        if (seeds == null) {
            // 种子失败留痕+重试：旧通知更新可能误弹，
            // 3 秒后重种，最多 3 次（见 scheduleSeedRetry）。
            lastSeedFailed = true
            Log.w(TAG, "seed active notifications failed, will retry")
            appContext?.let { scheduleSeedRetry(it) }
            return false
        }
        lastSeedFailed = false
        seedRetryAttempt = 0
        val activeKeys = seeds.map { it.key }.toSet()
        // 名单快照可能落后于刚到的通知：岛上正显示/排队且
        // 刚到的条受保护，不清意图、不当过期来电移除。
        val protectedKeys = state.recentKeysSince(now() - 10_000L)
        seededActive.keys.retainAll(activeKeys + protectedKeys)
        // 对账同步清点岛意图：不在活跃名单的旧意图删掉，
        // 不留指向已划掉通知的 PendingIntent。
        contentIntents.keys.retainAll(activeKeys + protectedKeys)
        for (seed in seeds) {
            if (seed.isCall) {
                // 生产来电不种子化（见 ActiveNotificationSeed）。
                seededActive.remove(seed.key)
            } else if (state.containsKey(seed.key)) {
                // 已在岛上的条不种子化：种子会挡它自己的
                // 同内容更新与消失后 repost（重连误杀同源）。
                seededActive.remove(seed.key)
            } else if (seed.key !in seededActive ||
                seededActive[seed.key] == null
            ) {
                seededActive[seed.key] = seed.fingerprint
            }
        }
        // 来电追踪同步修剪：不活跃的来电走移除清抑制。
        var currentRemoved = false
        val staleCalls = trackedCallKeys.filter {
            it !in activeKeys && it !in protectedKeys
        }
        for (key in staleCalls) {
            if (removeStaleCallKey(key) == IslandLogic.RemoveResult.CURRENT) {
                currentRemoved = true
            }
        }
        return currentRemoved
    }

    /**
     * 活跃来电回放登记（boss 定版：重连/开岛正通话弹岛）：
     * 名单里是来电、岛上还没有的，登记追踪并 offer 上岛；
     * 勿扰被拦的（种子 dndBlocked）只登记追踪、不 offer，
     * 与实时到达被拦不弹同口径。手动上滑收起过的本通
     * 仍被逻辑层抑制挡住不复活，追踪保留到挂断移除/
     * 名单对账清抑制。回放不朗读
     * （willSpeak=false，声音靠通知到达时那一遍）。
     * 返回有没有立即显示的新来电（调用方负责重画/计时，
     * 这里已处理 render 与计时，返回仅供日志口径）。
     */
    private fun replayActiveCalls(
        context: Context,
        seeds: List<ActiveNotificationSeed>? = null,
    ): Boolean {
        val list = seeds ?: try {
            activeNotificationsProvider?.invoke()
        } catch (e: Exception) {
            logSwallowed("replayActiveCalls#empty1", e)
            null
        } ?: return false
        var shown = false
        for (seed in list) {
            if (!seed.isCall) continue
            trackedCallKeys.add(seed.key)
            if (!shouldOfferReplayedCall(
                    seed, state.containsKey(seed.key)
                )
            ) continue
            val event = IslandLogic.Event(
                key = seed.key,
                packageName = seed.packageName,
                appLabel = seed.appLabel.ifBlank { seed.packageName },
                title = seed.title,
                body = seed.body,
                willSpeak = false,
                kind = IslandLogic.Kind.CALL,
                at = now(),
            )
            if (seed.contentIntent != null) {
                contentIntents[seed.key] = seed.contentIntent
            } else {
                // 空值删旧：这次回放没带意图，不留上次的旧意图。
                contentIntents.remove(seed.key)
            }
            when (state.offer(event, now())) {
                IslandLogic.OfferResult.IMMEDIATE -> {
                    shown = true
                    cancelPreview()
                    try {
                        render(context, expanded = true)
                    } finally {
                        scheduleDismiss(context, event)
                    }
                }
                IslandLogic.OfferResult.QUEUED -> renderBubble(resize = true)
                else -> Unit
            }
        }
        if (trackedCallKeys.isNotEmpty()) scheduleCallReconcile(context)
        return shown
    }

    /** 恢复对账：充电、媒体、活跃通知都按此刻真实状态重查。 */
    private fun reconcileResidents(context: Context) {
        if (!canShow(context)) return
        ensureReceivers(context)
        // 先种子化再对账常驻：恢复瞬间旧通知更新不抢弹。
        seedActiveNotifications()
        // 开岛/打开应用/授权恢复时正通话：来电回放上岛登记。
        replayActiveCalls(context)
        // 过期当前条/排队条先清（计时丢失/睡眠暂停的卡死条），
        // 电量按 sticky 真值对账（拔电漏广播也清充电条）。
        state.pruneExpiredOnWake(now())
        refreshBattery(context, plugTransition = false)
        pullMediaSessions(context)
        reconcileCallEntries(context, force = true)
        if (previewEvent == null) {
            val showing = state.showing
            if (showing == null) {
                hide()
            } else {
                try {
                    render(context, expanded = expandedOf(showing))
                } finally {
                    // 无条件按绝对截止时刻补排计时：旧 runnable
                    // 非空不代表当前条计时还在，补排不延长寿命。
                    ensureCurrentTimer(context)
                }
            }
        } else {
            ensureCurrentTimer(context)
        }
        // provider 恢复/打开应用时复活周期对账链与看门狗。
        scheduleCallReconcile(context)
        scheduleWatchdog(context)
    }

    /** 主动查活跃会话对账；provider 缺失/查不到返回 false。 */
    private fun pullMediaSessions(context: Context): Boolean {
        val provider = mediaSessionsProvider ?: return false
        val sessions = try {
            provider()
        } catch (e: Exception) {
            logSwallowed("pullMediaSessions#empty1", e)
            null
        } ?: return false
        processMediaSessions(context, sessions)
        return true
    }

    /**
     * 通知监听断开：清当前/排队/音乐旧条目，充电常驻保留；
     * 重连靠 onListenerReconnected 对账，不弹断开期间的旧条目。
     */
    fun onListenerDisconnected(context: Context) {
        // 只留 applicationContext：断开 post 延迟执行时服务
        // 可能已销毁，绝不长期持有服务本身。
        val context = context.applicationContext
        // 同步递增代次：快速重连后这个 post 醒来时已过期，
        // 不清新连接注册的 provider、不清新连接的条目。
        val epoch = ++listenerEpoch
        listenerConnected = false
        handler.post {
            if (epoch != listenerEpoch) return@post
            try {
                mediaSessionsProvider = null
                activeNotificationsProvider = null
                unregisterMediaCallback()
                lastKnownMediaControllers = emptyList()
                state.clearTransientForDisconnect(now())
                state.clearMusicEventKeepSuppression()
                contentIntents.clear()
                dropAllPendingShown()
                musicSessionActivity = null
                albumBitmap = null
                cancelDismissTimer()
                cancelQueuePrune()
                cancelCallReconcile()
                if (previewEvent == null) {
                    val showing = state.showing
                    if (showing == null) hide()
                    else render(context, expanded = expandedOf(showing))
                } else {
                    renderBubble(resize = true)
                }
            } catch (e: Exception) {
                logSwallowed("onListenerDisconnected#empty1", e)
                hide()
            }
        }
    }

    /**
     * 通知监听重连对账：不在活跃名单的旧条目删掉（断开期间
     * 划掉的通知、结束的来电不弹），媒体与充电按真实状态重查。
     */
    fun onListenerReconnected(
        context: Context,
        activeSeeds: List<ActiveNotificationSeed>?,
        sessions: List<MediaController>?,
    ) {
        // 活跃名单查不到传 null 表示未知：不清旧条目、不清种子，
        // 只查到名单才对账（空名单与查不到不是一回事）。
        // 名单是调用方先前拍的快照：快照之后刚到的通知不在
        // 名单里，靠 snapshotAt 前后窗口保护，不误杀刚到的条。
        val snapshotAt = now()
        // 同步递增代次并标记已连：断开的旧 post 不再清新状态；
        // 本次重连若又被更新的断开/重连取代，post 醒来作废。
        val epoch = ++listenerEpoch
        listenerConnected = true
        seedRetryAttempt = 0
        handler.post {
            if (epoch != listenerEpoch) return@post
            try {
                if (!IslandPrefs.enabled(context)) return@post
                ensureReceivers(context)
                // 刚到保护：快照拍摄前后 10 秒内进岛的条目，
                // 不在快照名单里也保留（名单拍完到 post 执行
                // 之间到的通知正是被误杀的那批）。
                val protectedKeys =
                    state.recentKeysSince(snapshotAt - 10_000L)
                // 名单以此刻 provider 新鲜查询为准，查不到才
                // 退回调用方快照；新鲜名单含刚到的通知。
                val freshSeeds = try {
                    activeNotificationsProvider?.invoke()
                } catch (e: Exception) {
                    logSwallowed("onListenerReconnected#empty1", e)
                    null
                }
                val effectiveSeeds = freshSeeds ?: activeSeeds
                val activeKeys = effectiveSeeds?.map { it.key }?.toSet()
                // 重连名单即活跃种子：断开前/期间的旧通知恢复后
                // 更新不重弹；provider 有指纹时种子化补全指纹。
                // 已在岛上显示的刚到条不种子化，免得挡它自己的
                // 同内容更新与消失后 repost。
                if (effectiveSeeds != null && activeKeys != null) {
                    seededActive.keys.retainAll(activeKeys + protectedKeys)
                    for (seed in effectiveSeeds) {
                        if (seed.isCall) {
                            seededActive.remove(seed.key)
                        } else if (seed.key in protectedKeys &&
                            state.containsKey(seed.key)
                        ) {
                            seededActive.remove(seed.key)
                        } else if (seed.key !in seededActive ||
                            seededActive[seed.key] == null
                        ) {
                            seededActive[seed.key] = seed.fingerprint
                        }
                    }
                }
                val seedRemovedCurrent = seedActiveNotifications(
                    providedSeeds = freshSeeds,
                    useProvidedSeeds = freshSeeds != null,
                )
                if (!canShow(context)) {
                    cleanupForPermissionRevoked()
                    return@post
                }
                permissionRevoked = false
                // 重连也是恢复入口：清旧建窗失败态待对账
                // 重新判定，不残留假关。
                clearFailedWindowStatus()
                // 活跃名单查不到（null）不清旧条目，只查到才对账。
                if (activeKeys != null) {
                    contentIntents.keys.retainAll(activeKeys + protectedKeys)
                }
                val retainResult = activeKeys?.let {
                    state.retainKeys(it, now(), protectedKeys)
                } ?: IslandLogic.RemoveResult.NONE
                when (if (seedRemovedCurrent) {
                    IslandLogic.RemoveResult.CURRENT
                } else {
                    retainResult
                }) {
                    IslandLogic.RemoveResult.CURRENT -> {
                        cancelDismissTimer()
                        if (previewEvent == null) showShowing(context)
                        else renderBubble(resize = true)
                    }
                    IslandLogic.RemoveResult.QUEUED -> renderBubble(resize = true)
                    IslandLogic.RemoveResult.NONE -> Unit
                }
                if (activeKeys != null) {
                    val staleCalls = trackedCallKeys
                        .filter { it !in activeKeys && it !in protectedKeys }
                    for (key in staleCalls) removeStaleCallKey(key)
                }
                state.pruneExpiredOnWake(now())
                // 重连时正通话：活跃来电回放上岛并登记追踪，
                // 不等拨号器下一条更新（可能永远不来）。
                replayActiveCalls(context, effectiveSeeds)
                refreshBattery(context, plugTransition = false)
                if (sessions != null) processMediaSessions(context, sessions)
                scheduleQueuePrune(context)
                scheduleCallReconcile(context)
                ensureCurrentTimer(context)
                scheduleWatchdog(context)
            } catch (e: Exception) {
                logSwallowed("onListenerReconnected#empty2", e)
                hide()
            }
        }
    }

    /**
     * 来电对账兜底（周期+事件）：查活跃通知名单，来电条
     * 不在名单里就移除（挂断移除事件漏了也不永驻）。
     * provider 未注册/查不到（null）时不动条目；
     * 事件触发限频，周期触发 force。
     */
    private fun reconcileCallEntries(context: Context, force: Boolean = false) {
        // 只留 applicationContext：周期对账链不持有服务/Activity。
        val context = context.applicationContext
        syncTrackedCallsFromState()
        if (trackedCallKeys.isEmpty()) return
        val t = now()
        if (!force && t - lastCallReconcileAt < 5_000L) return
        val provider = activeNotificationsProvider ?: return
        val seeds = try {
            provider()
        } catch (e: Exception) {
            logSwallowed("reconcileCallEntries#empty1", e)
            null
        } ?: return
        lastCallReconcileAt = t
        val activeKeys = seeds.map { it.key }.toSet()
        // 活跃名单是快照：刚到（10 秒内）的来电不在名单里
        // 也不能误杀，与普通通知对账同一保护。
        val protectedKeys = state.recentKeysSince(t - 10_000L)
        seededActive.keys.retainAll(activeKeys + protectedKeys)
        // 活跃名单确认还在通话的来电：续 10 分钟硬上限并
        // 更新正文（通话计时），长通话不中途消失。内容变了
        // 且正显示才重画，计时按新上限补排。
        var callContentChanged = false
        for (seed in seeds) {
            if (!seed.isCall || seed.key !in trackedCallKeys) continue
            val old = state.eventOfKey(seed.key) ?: continue
            val changed = state.updateCall(
                old.copy(
                    title = seed.title.ifBlank { old.title },
                    body = seed.body,
                    appLabel = seed.appLabel.ifBlank { old.appLabel },
                ),
                t,
            )
            if (changed && state.current?.key == seed.key) {
                callContentChanged = true
            }
        }
        if (callContentChanged && previewEvent == null) {
            render(context, expanded = true)
        }
        if (state.current?.kind == IslandLogic.Kind.CALL) {
            ensureCurrentTimer(context)
        }
        val stale = trackedCallKeys.filter {
            it !in activeKeys && it !in protectedKeys
        }
        if (stale.isEmpty()) return
        var currentRemoved = false
        var queuedRemoved = false
        for (key in stale) {
            when (removeStaleCallKey(key)) {
                IslandLogic.RemoveResult.CURRENT -> currentRemoved = true
                IslandLogic.RemoveResult.QUEUED -> queuedRemoved = true
                IslandLogic.RemoveResult.NONE -> Unit
            }
        }
        when {
            currentRemoved -> {
                cancelDismissTimer()
                if (previewEvent == null) showShowing(context)
                else renderBubble(resize = true)
            }
            queuedRemoved -> renderBubble(resize = true)
            else -> Unit
        }
        scheduleQueuePrune(context)
    }

    /** 状态里有来电条但追踪丢了（撤销清理等）时补登记。 */
    private fun syncTrackedCallsFromState() {
        state.current?.takeIf { it.kind == IslandLogic.Kind.CALL }
            ?.let { trackedCallKeys.add(it.key) }
        for (key in state.queuedKeys()) {
            if (state.kindOfKey(key) == IslandLogic.Kind.CALL) {
                trackedCallKeys.add(key)
            }
        }
    }

    /**
     * 移除一条已确认不活跃的来电：清追踪/声波覆盖/种子，
     * 并走逻辑层 removeByKey 清手动抑制（抑制不靠 TTL，
     * 靠确认不活跃这一刻清，下一通同 key 能再弹）。
     */
    private fun removeStaleCallKey(key: String): IslandLogic.RemoveResult {
        trackedCallKeys.remove(key)
        callWillSpeakOverrides.remove(key)
        seededActive.remove(key)
        contentIntents.remove(key)
        return state.removeByKey(key, now())
    }

    private fun cancelCallReconcile() {
        callReconcileRunnable?.let { handler.removeCallbacks(it) }
        callReconcileRunnable = null
    }

    /** 有来电追踪时周期对账；来电全清后自停，不空转。 */
    private fun scheduleCallReconcile(context: Context) {
        val context = context.applicationContext
        cancelCallReconcile()
        syncTrackedCallsFromState()
        if (trackedCallKeys.isEmpty()) return
        val epoch = listenerEpoch
        val r = Runnable {
            callReconcileRunnable = null
            try {
                if (epoch == listenerEpoch &&
                    IslandPrefs.enabled(context)
                ) {
                    reconcileCallEntries(context, force = true)
                }
            } catch (e: Exception) {
                logSwallowed("scheduleCallReconcile#1", e)
            } finally {
                // 续排进 finally：对账抛异常/epoch 变化都不
                // 断链。provider 暂时为空也保留链，注册回来
                // 自动恢复；追踪清空或岛关后自停不空转。
                if (trackedCallKeys.isNotEmpty() &&
                    IslandPrefs.enabled(context)
                ) {
                    scheduleCallReconcile(context)
                }
            }
        }
        callReconcileRunnable = r
        handler.postDelayed(r, IslandLogic.CALL_RECONCILE_INTERVAL_MS)
    }

    private fun cancelQueuePrune() {
        queuePruneRunnable?.let { handler.removeCallbacks(it) }
        queuePruneRunnable = null
    }

    /** 排队 TTL 清理计时：到点丢过期条并刷新小泡/岛宽。 */
    private fun scheduleQueuePrune(context: Context) {
        cancelQueuePrune()
        // 抑制暂停期间排队 TTL 冻结，不排清理计时烧队列；
        // 恢复时 syncSuppressionPause 补排。
        if (isSuppressed(context)) {
            syncSuppressionPause(context)
            return
        }
        val expiry = state.nextQueueExpiryAt() ?: return
        val delay = (expiry - now()).coerceAtLeast(0L) + 50L
        val r = Runnable {
            try {
                if (isSuppressed(context)) {
                    syncSuppressionPause(context)
                    return@Runnable
                }
                if (state.pruneQueue(now())) renderBubble(resize = true)
                pruneContentIntents()
                pruneShownCallbacks()
                scheduleQueuePrune(context)
            } catch (e: Exception) {
                logSwallowed("scheduleQueuePrune#1", e)
            }
        }
        queuePruneRunnable = r
        handler.postDelayed(r, delay)
    }

    /**
     * Manifest 电源接收器转发：进程被杀后插电拉起岛。
     * 尊重岛开关/充电一直显示/手动收起抑制（内部判定），
     * 只在插电瞬间工作，不轮询。与动态电量广播靠
     * chargingPopGate 去重，同一次插电只弹一次。
     */
    fun onPowerConnected(context: Context) {
        handler.post {
            try {
                if (!canShow(context)) {
                    // 撤销/关着时插电只记状态，授权恢复后不补弹一下。
                    wasPlugged = true
                    forcePlugTransition = false
                    checkPermissionAtEntry(context)
                    return@post
                }
                forcePlugTransition = true
                ensureReceivers(context)
                refreshBattery(context, plugTransition = true)
                // 进程被杀后靠电源广播拉起：顺带对账常驻与
                // 闲置形象，只开岛不开朗读也能回来，不等开应用。
                ensureStarted(context)
            } catch (e: Exception) {
                logSwallowed("onPowerConnected#1", e)
            }
        }
    }

    /**
     * 开机/应用更新后拉起（Manifest 接收器转发）：只开岛
     * 不开朗读时，形象与充电常驻靠这里对账回来，不依赖
     * 打开应用，也不改 Application.onCreate。锁屏抑制与
     * 解锁恢复走已有屏幕接收器。
     */
    fun onBootOrReplaced(context: Context) {
        try {
            appContext = context.applicationContext
            ensureStarted(context)
        } catch (e: Exception) {
            logSwallowed("onBootOrReplaced#1", e)
        }
    }

    fun onPowerDisconnected(context: Context) {
        handler.post {
            try {
                // 拔电必收：先清插电标记，再把充电常驻/排队/
                // 当前弹一下一并清掉，不等电量广播、不看 sticky
                // 是否还滞后报充电。岛关着/撤销期间也清状态，
                // 恢复后不复活已拔电的充电条。
                forcePlugTransition = false
                wasPlugged = false
                chargingPopGate.onUnplugged()
                if (canShow(context)) {
                    ensureReceivers(context)
                    clearChargingEverywhere(context)
                    // 同插电：拔电拉起也把闲置形象对账回来。
                    ensureStarted(context)
                } else {
                    state.clearChargingAll(now())
                    checkPermissionAtEntry(context)
                }
            } catch (e: Exception) {
                logSwallowed("onPowerDisconnected#1", e)
            }
        }
    }

    // 无障碍服务连接状态（onAccessibilityChanged 同步更新）：
    // false 时即使 instance 还没清也按无障碍层不可用处理。
    @Volatile
    private var a11yServiceConnected: Boolean? = null

    /**
     * 是否走无障碍层：开关开、无障碍服务在跑且未报断开。
     * instance 只读一次快照传入，同一轮判定/建窗/记失败
     * 用同一份，不读到中途换掉的新 instance。
     */
    private fun useA11yLayer(
        context: Context,
        instance: Any? = A11yService.instance,
    ): Boolean =
        IslandPrefs.a11yOverlay(context) && instance != null &&
            a11yServiceConnected != false

    /**
     * 无障碍层失败记忆是否仍有效：同一 instance 且开关没变才有效；
     * instance 变化或开关变化即清记忆，允许重新试无障碍层。
     */
    private fun a11yFallbackRemembered(
        context: Context,
        instance: Any? = A11yService.instance,
    ): Boolean {
        val failed = failedA11yInstance ?: return false
        if (failed !== instance ||
            failedA11yOverlayPref != IslandPrefs.a11yOverlay(context)
        ) {
            failedA11yInstance = null
            failedA11yOverlayPref = null
            return false
        }
        return true
    }

    private fun ordinaryWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    /** 目标窗口层级：无障碍层失败被记住时直接退普通层，不反复拆窗重试。 */
    private fun desiredWindowType(
        context: Context,
        instance: Any? = A11yService.instance,
    ): Int =
        if (useA11yLayer(context, instance) &&
            !a11yFallbackRemembered(context, instance)
        ) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            ordinaryWindowType()
        }

    /** 窗口权限：普通悬浮窗授权，或无障碍层可用，二者有一即可。 */
    private fun hasWindowPermission(
        context: Context,
        instance: Any? = A11yService.instance,
    ): Boolean =
        Settings.canDrawOverlays(context) ||
            (useA11yLayer(context, instance) &&
                !a11yFallbackRemembered(context, instance))

    fun canShow(context: Context): Boolean =
        IslandPrefs.enabled(context) && hasWindowPermission(context)

    /** 预览计时只在缺失时按剩余时长补排，已有计时原样保留。 */
    private fun ensurePreviewTimer(context: Context) {
        if (previewEvent == null || previewDismissRunnable != null) return
        val remaining = ((previewDeadlineAt ?: (now() + IslandLogic.SHOW_MS)) -
            now()).coerceAtLeast(0L)
        val r = Runnable { endPreview(context) }
        previewDismissRunnable = r
        handler.postDelayed(r, remaining)
    }

    /**
     * 切层重建窗口：只拆窗（destroyWindowOnly），当前条计时、
     * 预览剩余时长、排队 TTL 计时全部保留，正显示的接着显示。
     * 切完无任何窗口权限则按权限撤销清理（种子化已见）。
     */
    private fun rebuildWindowPreservingTimers(context: Context) {
        destroyWindowOnly()
        // 切层重建也是恢复入口（无障碍开关变化/服务生死）：
        // 有窗口权限时旧建窗失败态作废待重建重新判定，
        // 不残留假关；重建再失败会重新置失败态。
        if (hasWindowPermission(context)) {
            clearFailedWindowStatus()
        }
        val preview = previewEvent
        if (preview != null) {
            if (!hasWindowPermission(context)) {
                cancelPreview()
                if (IslandPrefs.enabled(context)) {
                    cleanupForPermissionRevoked()
                }
                return
            }
            try {
                render(context, expanded = true, eventOverride = preview)
            } finally {
                ensurePreviewTimer(context)
            }
            return
        }
        if (!IslandPrefs.enabled(context)) return
        ensureReceivers(context)
        if (canShow(context)) {
            permissionRevoked = false
            val showing = state.showing
            if (showing != null) {
                try {
                    render(context, expanded = expandedOf(showing))
                } finally {
                    // 切层保计时：按绝对截止时刻补排，
                    // 不延长寿命，也不管旧 runnable 是否残留。
                    ensureCurrentTimer(context)
                    scheduleWatchdog(context)
                }
            } else {
                reconcileResidents(context)
            }
        } else {
            cleanupForPermissionRevoked()
        }
    }

    /** 无障碍悬浮窗开关变化：清失败记忆，拆旧窗口按新层级重建，保计时。 */
    fun onA11yOverlayChanged(context: Context) {
        handler.post {
            try {
                failedA11yInstance = null
                failedA11yOverlayPref = null
                rebuildWindowPreservingTimers(context)
            } catch (e: Exception) {
                logSwallowed("onA11yOverlayChanged#1", e)
            }
        }
    }

    /**
     * 无障碍服务生死（供 A11yService 调用）：连上时岛对账重建到
     * 无障碍层，断开时退回普通层（无普通权限则按撤销清理）。
     * 切层保当前条计时与预览剩余时长。调用约定：连上时先设
     * A11yService.instance 再调 connected=true；断开时先清
     * instance 再调 connected=false（本函数也会按 connected
     * 参数判定，不完全依赖 instance 清理顺序）。
     */
    fun onAccessibilityChanged(context: Context, connected: Boolean) {
        a11yServiceConnected = connected
        handler.post {
            try {
                // instance 快照：本轮判定只读一次。
                val instanceSnapshot = A11yService.instance
                // instance 变化清失败记忆（a11yFallbackRemembered
                // 内部判定），新 instance 允许重新试无障碍层。
                a11yFallbackRemembered(context, instanceSnapshot)
                if (!IslandPrefs.enabled(context) && previewEvent == null) {
                    if (currentWindowType ==
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    ) {
                        destroyWindowOnly()
                    }
                    return@post
                }
                // 服务生死变化也是恢复入口：旧建窗失败态清掉
                // 待切层重建重新判定（建不起来会重新置失败态）。
                if (hasWindowPermission(context, instanceSnapshot)) {
                    clearFailedWindowStatus()
                }
                val desired = desiredWindowType(context, instanceSnapshot)
                if (root?.isAttachedToWindow == true &&
                    currentWindowType == desired
                ) {
                    // 窗真附着且层级对：状态按层级回正，不留
                    // 清失败态后的 UNKNOWN。
                    updateWindowStatusForType(context, desired)
                    // 层级已对：仅在权限刚恢复时对账常驻。
                    if (permissionRevoked && canShow(context)) {
                        permissionRevoked = false
                        reconcileResidents(context)
                    }
                    return@post
                }
                rebuildWindowPreservingTimers(context)
            } catch (e: Exception) {
                logSwallowed("onAccessibilityChanged#1", e)
            }
        }
    }

    /**
     * SpeakService 转发：标题/正文/应用名/willSpeak 都由朗读那份
     * 共享提取与判定算好传进来，岛不另提取、不另判定，
     * 内容与声波标记和朗读一致。过滤在 IslandLogic。
     */
    /**
     * Event keys whose shown/not-shown outcome has not been
     * reported yet (queued, suppressed, or showing). Counted
     * because the same key can be forwarded twice. Callers
     * holding a dedupe placeholder ask [hasPendingEvent]
     * before expiring it: expiring while the event is still
     * queued on the island would release a held duplicate
     * to pop the same notification a second time.
     */
    private val pendingOutcomes =
        IslandLogic.PendingOutcomeTracker()

    fun hasPendingEvent(key: String): Boolean =
        pendingOutcomes.has(key)

    fun onNotification(
        context: Context,
        sbn: StatusBarNotification,
        title: String,
        body: String,
        appLabel: String,
        willSpeak: Boolean,
        groupHasChildren: Boolean = false,
        dndBlocked: Boolean = false,
        onShown: (() -> Unit)? = null,
        onNotShown: (() -> Unit)? = null,
    ) {
        // 真显示/没显示只报一次：调用方靠它提交或回滚
        // 去重登记（如短信双包占位），漏报会把另一包
        // 永久 hold 住，重复报会误回滚已提交登记。
        var outcomeReported = false
        val outcomeKey = sbn.key ?: "${sbn.packageName}:${sbn.id}"
        // Token-bound: this outcome's late callback can
        // only deduct its own acquire, never a newer
        // forward of the same key.
        val outcomeToken =
            if (onShown != null || onNotShown != null) {
                pendingOutcomes.acquire(outcomeKey, now())
            } else {
                null
            }
        fun releaseOutcome() {
            outcomeToken?.let {
                pendingOutcomes.release(outcomeKey, it)
            }
        }
        // Callback first, release after: releasing first opened
        // a window where hasPendingEvent already read false
        // but the caller had not yet committed (shown) or
        // rolled back (not shown) its placeholder, so a held
        // duplicate could expire/retry and pop a second time.
        fun reportShown() {
            if (outcomeReported) return
            outcomeReported = true
            try {
                runCatching { onShown?.invoke() }
            } finally {
                releaseOutcome()
            }
        }
        fun reportNotShown() {
            if (outcomeReported) return
            outcomeReported = true
            try {
                runCatching { onNotShown?.invoke() }
            } finally {
                releaseOutcome()
            }
        }
        try {
            val n = sbn.notification ?: run {
                reportNotShown()
                return
            }
            val extras = n.extras ?: run {
                reportNotShown()
                return
            }
            if (IslandLogic.isSystemOverlayReminder(sbn.packageName, title, body)) {
                reportNotShown()
                return
            }
            val isCall = n.category == "call"
            val show = IslandLogic.shouldShow(
                isOngoing = sbn.isOngoing,
                isGroupSummary = (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0,
                hasProgress = extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX, 0) > 0,
                category = n.category,
                isOwnPackage = sbn.packageName == context.packageName,
                hasContent = title.isNotBlank() || body.isNotBlank(),
                groupHasChildren = groupHasChildren,
                dndBlocked = dndBlocked,
            )
            if (!show) {
                reportNotShown()
                return
            }
            val event = IslandLogic.Event(
                key = sbn.key ?: "${sbn.packageName}:${sbn.id}",
                packageName = sbn.packageName,
                appLabel = appLabel,
                title = title,
                body = body,
                willSpeak = willSpeak,
                kind = if (isCall) IslandLogic.Kind.CALL else IslandLogic.Kind.NOTIFICATION,
                at = now(),
                groupKey = sbn.groupKey,
                isGroupSummary = (n.flags and
                    android.app.Notification.FLAG_GROUP_SUMMARY) != 0,
            )
            // 意图只捕获不写表：写挪到主线程 post 内，
            // 与移除/对账的删改同线程同步，不跨线程竞态。
            val capturedIntent = n.contentIntent
            val fingerprint = notificationFingerprint(
                sbn.packageName, title, body, isCall,
            )
            val epoch = listenerEpoch
            handler.post {
                // 旧连接排队的通知不进新连接状态。
                if (epoch != listenerEpoch) {
                    reportNotShown()
                    return@post
                }
                try {
                    if (capturedIntent != null) {
                        contentIntents[event.key] = capturedIntent
                    } else {
                        // 空值删旧：更新没带意图不留旧意图。
                        contentIntents.remove(event.key)
                    }
                    // 旧通知更新不恢复上滑收起的形象：只有真正
                    // 新进岛（立即显示/排队）才恢复，见 offer 处。
                    if (!canShow(context)) {
                        // 撤销期间不弹、但记种子：恢复后这条旧
                        // 通知的更新/repost 不补弹（活跃不过期）。
                        if (IslandPrefs.enabled(context)) {
                            // 来电不种子化，只登记追踪。
                            if (isCall) trackedCallKeys.add(event.key)
                            else seededActive[event.key] = fingerprint
                        }
                        checkPermissionAtEntry(context)
                        reportNotShown()
                        return@post
                    }
                    checkPermissionAtEntry(context)
                    ensureReceivers(context)
                    // 抑制期入队先冻结计时：锁屏/横屏/全屏
                    // 到的通知排队等恢复，不烧 TTL。
                    syncSuppressionPause(context)
                    // 事件对账兜底：先清已结束的旧来电、到期
                    // 卡死条再收新条，队列不被堵死。
                    reconcileCallEntries(context)
                    expireDueBeforeShow(context)
                    if (isCall) {
                        trackedCallKeys.add(event.key)
                        scheduleCallReconcile(context)
                        val oldWillSpeak = callWillSpeakOverrides[event.key]
                        callWillSpeakOverrides[event.key] = willSpeak
                        if (state.kindOfKey(event.key) ==
                            IslandLogic.Kind.CALL
                        ) {
                            // 已在显示/排队的来电：同 key 更新
                            // 不重弹，但正文（通话计时）要刷新、
                            // 10 分钟硬上限从这次更新重新算，
                            // 长通话不中途消失；willSpeak 变化
                            // 靠覆盖重画声波。同 key 普通条升级
                            // 来电不在这里短路，落到 offer 走升级。
                            val contentChanged =
                                state.updateCall(event, now())
                            if ((contentChanged ||
                                    oldWillSpeak != willSpeak) &&
                                state.current?.key == event.key &&
                                previewEvent == null
                            ) {
                                render(context, expanded = true)
                            }
                            ensureCurrentTimer(context)
                            // 同 key 来电已在岛上不等于真露过面：
                            // 可能还排着队、被抑制藏着、预览占屏
                            // 或窗口没真附着。登记回调先存进
                            // pending，真露面（当前条+窗口真附着
                            // 可见+未抑制）才报 shown；没露面就
                            // 被移除/过期则报 notShown 回滚占位，
                            // 和普通通知同一套，不直接 reportShown
                            // 把没露面的来电登记成已显示。
                            if (onShown != null ||
                                onNotShown != null
                            ) {
                                pendingShownCallbacks
                                    .getOrPut(event.key) {
                                        mutableListOf()
                                    }
                                    .add(
                                        PendingShown(
                                            onShown = {
                                                reportShown()
                                            },
                                            onNotShown = {
                                                reportNotShown()
                                            },
                                            fingerprint = fingerprint,
                                        ),
                                    )
                            }
                            fireShownCallbackIfVisible(
                                context, event.key,
                            )
                            pruneShownCallbacks()
                            return@post
                        }
                    }
                    // 已见种子：同 key 同指纹是恢复前就活跃的旧
                    // 通知，不弹；指纹变了是新内容，清种子正常弹。
                    if (event.key in seededActive) {
                        val seedFingerprint = seededActive[event.key]
                        if (seedFingerprint == null ||
                            seedFingerprint == fingerprint
                        ) {
                            reportNotShown()
                            return@post
                        }
                        seededActive.remove(event.key)
                    }
                    val beforeQueued = state.queuedCount
                    // 真弹登记不提前：先存回调，render 真露面
                    // 才触发；排队/抑制/建窗失败都等真显示，
                    // 被丢弃/移除则清掉不登记。只关心没显示
                    // 的调用方也要存，露面时才知道不用回滚。
                    val shownCallback = PendingShown(
                        onShown = { reportShown() },
                        onNotShown = { reportNotShown() },
                        fingerprint = fingerprint,
                    )
                    if (onShown != null || onNotShown != null) {
                        pendingShownCallbacks
                            .getOrPut(event.key) { mutableListOf() }
                            .add(shownCallback)
                    }
                    when (state.offer(event, now())) {
                        IslandLogic.OfferResult.IMMEDIATE -> {
                            mascotDismissedThisRound = false
                            try {
                                cancelPreview()
                                render(context, expanded = true)
                            } finally {
                                // render 异常计时也要排上。
                                scheduleDismiss(context, event)
                            }
                            fireShownCallbackIfVisible(context, event.key)
                        }
                        // 排队只刷新小泡并缩岛宽，绝不设计时；顶上来时才计时。
                        IslandLogic.OfferResult.QUEUED -> {
                            mascotDismissedThisRound = false
                            renderBubble(resize = true)
                        }
                        IslandLogic.OfferResult.UNCHANGED -> {
                            // 已在岛上：正显示就补登记，排队中
                            // 继续等顶上来真露面。
                            fireShownCallbackIfVisible(context, event.key)
                            if (state.queuedCount != beforeQueued) {
                                renderBubble(resize = true)
                            }
                        }
                        IslandLogic.OfferResult.DROPPED -> {
                            // 没弹成不登记：清掉刚存的回调，
                            // 回报没显示让调用方回滚占位。
                            pendingShownCallbacks[event.key]
                                ?.remove(shownCallback)
                            if (pendingShownCallbacks[event.key]
                                    ?.isEmpty() == true
                            ) {
                                pendingShownCallbacks.remove(event.key)
                            }
                            reportNotShown()
                            if (state.queuedCount != beforeQueued) {
                                renderBubble(resize = true)
                            }
                        }
                    }
                    pruneShownCallbacks()
                    scheduleQueuePrune(context)
                    // 排队/未变/被丢也要确保当前条计时还在：
                    // 新通知进队不能堵在一条没计时的当前条后面。
                    ensureCurrentTimer(context)
                } catch (e: Exception) {
                    logSwallowed("onNotification#empty1", e)
                    reportNotShown()
                    hide()
                }
            }
        } catch (e: Exception) {
            logSwallowed("onNotification#empty2", e)
            reportNotShown()
            // 岛出错只收岛
        }
    }

    /** SpeakService 转发通知移除：按 key 删岛。入口先 canShow。 */
    fun onNotificationRemoved(context: Context, key: String) {
        try {
            val epoch = listenerEpoch
            handler.post {
                if (epoch != listenerEpoch) return@post
                try {
                    // 移除即清种子/来电追踪/声波覆盖，岛关着或
                    // 撤销期间也清，恢复后同 key 新通知能弹。
                    seededActive.remove(key)
                    trackedCallKeys.remove(key)
                    callWillSpeakOverrides.remove(key)
                    contentIntents.remove(key)
                    // 没真弹就被移除：回报没显示回滚占位。
                    dropPendingShown(key)
                    pruneShownCallbacks()
                    if (!IslandPrefs.enabled(context)) {
                        state.removeByKey(key, now())
                        scheduleCallReconcile(context)
                        return@post
                    }
                    if (!canShow(context)) {
                        // 撤销期间移除也要清抑制/已见对账。
                        state.removeByKey(key, now())
                        cleanupForPermissionRevoked()
                        return@post
                    }
                    when (state.removeByKey(key, now())) {
                        IslandLogic.RemoveResult.CURRENT -> {
                            // 当前条被划掉：取消它的计时，下一条顶上重新计时。
                            cancelDismissTimer()
                            if (previewEvent != null) {
                                // 预览占着屏幕，真实下一条等预览结束再显示计时。
                                renderBubble(resize = true)
                            } else {
                                showShowing(context)
                            }
                        }
                        IslandLogic.RemoveResult.QUEUED -> renderBubble(resize = true)
                        IslandLogic.RemoveResult.NONE -> Unit
                    }
                    scheduleQueuePrune(context)
                    scheduleCallReconcile(context)
                    ensureCurrentTimer(context)
                } catch (e: Exception) {
                    logSwallowed("onNotificationRemoved#empty1", e)
                    hide()
                }
            }
        } catch (e: Exception) {
            logSwallowed("onNotificationRemoved#1", e)
        }
    }

    /** 显示 state.showing 并按类型设计时；没有就收起。 */
    private fun showShowing(context: Context) {
        val next = state.showing
        if (next == null) {
            hide()
            return
        }
        try {
            render(context, expanded = expandedOf(next))
        } finally {
            // 来电按硬上限、普通条按封顶剩余计时；
            // render 异常计时也要排上。
            ensureCurrentTimer(context)
        }
        scheduleQueuePrune(context)
        scheduleWatchdog(context)
    }

    /** SpeakService 转发活跃媒体会话：听歌常驻。入口先 canShow。 */
    fun onMediaSessions(context: Context, controllers: List<MediaController>) {
        try {
            if (!canShow(context)) {
                checkPermissionAtEntry(context)
                return
            }
            checkPermissionAtEntry(context)
            ensureReceivers(context)
            val epoch = listenerEpoch
            handler.post {
                // 旧连接的会话名单不覆盖新连接状态。
                if (epoch != listenerEpoch) return@post
                try {
                    // 通知洪泛时转发方每条都查会话名单：岛这边
                    // 800ms 节流，只保留最新名单尾随处理一次，
                    // 不每条在主线程查媒体会话耗电卡顿。播放/
                    // 暂停即时性靠媒体回调，不靠这条名单路。
                    if (!IslandLogic.mediaSessionsDue(
                            lastMediaSessionsAt, now(),
                        )
                    ) {
                        pendingMediaSessions = controllers
                        if (mediaSessionsRunnable == null) {
                            lateinit var r: Runnable
                            r = Runnable {
                                if (mediaSessionsRunnable === r) {
                                    mediaSessionsRunnable = null
                                }
                                val pending = pendingMediaSessions
                                pendingMediaSessions = null
                                if (pending != null &&
                                    epoch == listenerEpoch
                                ) {
                                    try {
                                        lastMediaSessionsAt = now()
                                        processMediaSessions(context, pending)
                                    } catch (e: Exception) {
                                        logSwallowed("onMediaSessions#empty1", e)
                                        hide()
                                    }
                                }
                            }
                            mediaSessionsRunnable = r
                            handler.postDelayed(
                                r,
                                IslandLogic.MEDIA_SESSIONS_THROTTLE_MS,
                            )
                        }
                        return@post
                    }
                    lastMediaSessionsAt = now()
                    reconcileCallEntries(context)
                    processMediaSessions(context, controllers)
                } catch (e: Exception) {
                    logSwallowed("onMediaSessions#empty2", e)
                    hide()
                }
            }
        } catch (e: Exception) {
            logSwallowed("onMediaSessions#1", e)
        }
    }

    /**
     * 媒体会话对账（主线程）：多会话选正在播放且最近更新的；
     * 没人在播但有缓冲等过渡会话时给过渡会话注册回调
     * （转入播放靠回调立刻刷新，不等活跃名单变化），
     * 常驻与手动抑制保持原样；真暂停/无会话才清常驻与抑制。
     */
    private fun processMediaSessions(
        context: Context,
        controllers: List<MediaController>,
    ) {
        if (!canShow(context)) return
        lastKnownMediaControllers = controllers
        val registered = mediaController
        if (registered != null &&
            controllers.none { it.sessionToken == registered.sessionToken }
        ) {
            unregisterMediaCallback()
        }
        val states = controllers.map {
            it.playbackState?.state ?: PlaybackState.STATE_NONE
        }
        val updateTimes = controllers.map {
            it.playbackState?.lastPositionUpdateTime ?: 0L
        }
        val playingIdx = IslandLogic.selectPlayingIndex(states, updateTimes)
        if (playingIdx >= 0) {
            musicTransientSince = 0L
            val playing = controllers[playingIdx]
            registerMediaCallback(context, playing)
            refreshMusic(context, playing)
            return
        }
        // 过渡态选最近更新的会话注册回调；已注册的会话若在
        // 过渡名单里优先保留，避免回调在多会话间来回跳。
        var transientIdx = -1
        for (i in states.indices) {
            if (!IslandLogic.isTransientPlaybackState(states[i])) continue
            if (transientIdx < 0 ||
                updateTimes[i] > updateTimes[transientIdx]
            ) {
                transientIdx = i
            }
        }
        if (transientIdx >= 0) {
            val current = mediaController
            val keepIdx = if (current != null) {
                controllers.indexOfFirst {
                    it.sessionToken == current.sessionToken &&
                        IslandLogic.isTransientPlaybackState(
                            it.playbackState?.state
                                ?: PlaybackState.STATE_NONE,
                        )
                }
            } else {
                -1
            }
            val target = controllers[if (keepIdx >= 0) keepIdx else transientIdx]
            // 缓冲计时从第一次见到过渡态算，看门狗超时收常驻。
            if (musicTransientSince == 0L) musicTransientSince = now()
            registerMediaCallback(context, target)
            // 过渡态只补专辑图，不新弹常驻、不复活手动收起。
            refreshMusic(context, target)
            return
        }
        musicTransientSince = 0L
        albumBitmap = null
        unregisterMediaCallback()
        musicSessionToken = null
        musicSessionActivity = null
        state.clearMusic()
        if (previewEvent == null) {
            val showing = state.showing
            if (showing == null) hide()
            else render(context, expanded = expandedOf(showing))
        }
    }

    /**
     * 按媒体控制器当前元数据刷新听歌常驻。key 带歌名+歌手，
     * 同 key 同内容不重画；专辑图降采样到约 96px 再存，
     * 专辑图迟到/变化只更新当前音乐条的图标，不整岛闪烁。
     * 缓冲等过渡状态也刷新元数据，但手动抑制在 State 里挡着，
     * 不会复活手动收起的常驻；真暂停不刷新。
     */
    private fun refreshMusic(context: Context, controller: MediaController) {
        if (!canShow(context)) return
        checkPermissionAtEntry(context)
        val playback = controller.playbackState?.state ?: PlaybackState.STATE_NONE
        if (playback != PlaybackState.STATE_PLAYING &&
            !IslandLogic.isTransientPlaybackState(playback)
        ) {
            return
        }
        // 缓冲计时：真播放清零，过渡态第一次见到记起点。
        if (playback == PlaybackState.STATE_PLAYING) {
            musicTransientSince = 0L
        } else if (musicTransientSince == 0L) {
            musicTransientSince = now()
        }
        // 缓冲等过渡状态只补专辑图，不新弹常驻、不复活手动收起。
        val meta = controller.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val appLabel = try {
            val pm = context.packageManager
            pm.getApplicationLabel(
                pm.getApplicationInfo(controller.packageName, 0),
            ).toString()
        } catch (e: Exception) {
            logSwallowed("refreshMusic#empty1", e)
            controller.packageName
        }
        val event = IslandLogic.Event(
            // key 不带 mediaId：元数据补全改 mediaId 会被当
            // 新歌复活上滑收起；歌名歌手定一首歌足够。
            key = "music:${controller.packageName}:$title:$artist",
            packageName = controller.packageName,
            appLabel = appLabel,
            title = title,
            body = artist,
            willSpeak = false,
            kind = IslandLogic.Kind.MUSIC,
            at = now(),
        )
        val rawAlbum = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val newAlbum = downsampleAlbum(rawAlbum)
        val albumChanged = when {
            newAlbum == null -> false
            albumBitmap == null -> true
            else -> !newAlbum.sameAs(albumBitmap)
        }
        if (playback != PlaybackState.STATE_PLAYING) {
            if (albumChanged) {
                albumBitmap = newAlbum
                if (state.showing?.kind == IslandLogic.Kind.MUSIC &&
                    previewEvent == null
                ) {
                    render(context, expanded = false)
                }
            }
            return
        }
        musicSessionToken = controller.sessionToken
        musicSessionActivity = controller.sessionActivity
        // 音乐刷新不恢复上滑收起的形象：同歌刷新/专辑图迟到
        // 都走 UNCHANGED，只有真新歌上岛/入队才恢复。
        // 元数据空白→填上是同歌补全（key 变了会走 IMMEDIATE/
        // QUEUED 更新显示），不算新歌，不清除形象收起标记；
        // 手动收起的音乐补全在 State 里走 UNCHANGED 不复活，
        // 看门狗对账送入同样不绕过。
        val prevMusic = state.music
        val metadataCompletion = prevMusic != null &&
            IslandLogic.isMusicMetadataCompletion(prevMusic, event)
        // 无封面新歌不串旧封面：换歌且没封面先清旧图，
        // 排队/未变分支也不留旧图等通知结束露出来。
        if (IslandLogic.shouldClearAlbum(
                prevMusic?.key, event.key, newAlbum == null,
            )
        ) {
            albumBitmap = null
        }
        val beforeQueued = state.queuedCount
        when (state.offer(event, now())) {
            IslandLogic.OfferResult.IMMEDIATE -> {
                if (!metadataCompletion) mascotDismissedThisRound = false
                if (albumChanged || newAlbum == null) albumBitmap = newAlbum
                if (previewEvent == null) render(context, expanded = false)
            }
            IslandLogic.OfferResult.QUEUED -> {
                if (!metadataCompletion) mascotDismissedThisRound = false
                // 通知盖着音乐时只更新底态与专辑图，不抢画面。
                if (albumChanged) albumBitmap = newAlbum
                if (state.queuedCount != beforeQueued) renderBubble(resize = true)
            }
            IslandLogic.OfferResult.UNCHANGED,
            IslandLogic.OfferResult.DROPPED,
            -> {
                // 内容没变不重画；专辑图迟到/换图只补图标那一下。
                if (albumChanged) {
                    albumBitmap = newAlbum
                    if (state.showing?.kind == IslandLogic.Kind.MUSIC &&
                        previewEvent == null
                    ) {
                        render(context, expanded = false)
                    }
                }
                if (state.queuedCount != beforeQueued) renderBubble(resize = true)
            }
        }
        // 纯音乐常驻也要看门狗兜底（回调漏停时收残留）。
        scheduleWatchdog(context)
    }

    private fun downsampleAlbum(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null) return null
        val maxDim = max(bitmap.width, bitmap.height)
        if (maxDim <= ALBUM_MAX_PX) return bitmap
        val ratio = ALBUM_MAX_PX.toFloat() / maxDim
        return try {
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * ratio).toInt()),
                max(1, (bitmap.height * ratio).toInt()),
                true,
            )
        } catch (e: Exception) {
            logSwallowed("downsampleAlbum#empty1", e)
            bitmap
        }
    }

    /**
     * 试弹预览：与真实队列隔离，不进 State；正显示真实内容或
     * 已在试弹时返回 false 让界面给提示，不抢画面。
     * 开关关着也能试位置（需悬浮窗权限），试完销毁窗口。
     */
    fun preview(context: Context, title: String, body: String): Boolean =
        previewWithReason(context, title, body) ==
            IslandLogic.PreviewResult.OK

    /** 试弹并说明被挡原因（常驻/真实内容占屏、抑制、没权限）。 */
    fun previewWithReason(
        context: Context,
        title: String,
        body: String,
    ): IslandLogic.PreviewResult {
        if (!hasWindowPermission(context)) {
            return IslandLogic.PreviewResult.NO_PERMISSION
        }
        // 授权刚恢复先对账，常驻该显示的先显示，试弹不假成功。
        if (permissionRevoked && IslandPrefs.enabled(context)) {
            try {
                permissionRevoked = false
                clearFailedWindowStatus()
                reconcileResidents(context)
            } catch (e: Exception) {
                logSwallowed("previewWithReason#1", e)
            }
        }
        // 锁屏/横屏/熄屏/全屏抑制时明说，不假成功。
        if (isSuppressed(context)) {
            return IslandLogic.PreviewResult.SUPPRESSED
        }
        if (previewEvent != null) {
            return IslandLogic.PreviewResult.ALREADY_PREVIEWING
        }
        // 常驻（音乐/充电）与真实通知/来电占屏时明说被挡，
        // 不抢画面也不给笼统失败。
        if (state.showing != null) {
            return IslandLogic.PreviewResult.BLOCKED_BY_CONTENT
        }
        val event = IslandLogic.Event(
            key = "preview",
            packageName = context.packageName,
            appLabel = title,
            title = title,
            body = body,
            willSpeak = true,
            kind = IslandLogic.Kind.NOTIFICATION,
            at = now(),
        )
        // 先占位再 post，连续点试弹第二次同步就返回 false。
        previewEvent = event
        handler.post {
            try {
                if (previewEvent !== event) return@post
                if (state.showing != null) {
                    previewEvent = null
                    return@post
                }
                previewDeadlineAt = now() + IslandLogic.SHOW_MS
                try {
                    render(context, expanded = true, eventOverride = event)
                } finally {
                    // render 异常预览计时也要排上，到点自动收尾；
                    // 切层重建只按 previewDeadlineAt 剩余时长续排。
                    if (previewEvent === event) ensurePreviewTimer(context)
                    scheduleWatchdog(context)
                }
            } catch (e: Exception) {
                logSwallowed("previewWithReason#empty1", e)
                if (previewEvent === event && previewDismissRunnable == null) {
                    previewEvent = null
                    previewDeadlineAt = null
                }
                hide()
            }
        }
        return IslandLogic.PreviewResult.OK
    }

    private fun cancelPreview() {
        previewDismissRunnable?.let { handler.removeCallbacks(it) }
        previewDismissRunnable = null
        previewEvent = null
        previewDeadlineAt = null
    }

    /** 试弹结束：清预览；有真实内容接着显示；岛关着就销毁窗口。 */
    private fun endPreview(context: Context) {
        try {
            cancelPreview()
            if (state.showing != null) {
                state.restartCurrentTimer(now())
                showShowing(context)
            } else if (!IslandPrefs.enabled(context)) {
                teardownAll()
            } else {
                hide()
            }
        } catch (e: Exception) {
            logSwallowed("endPreview#empty1", e)
            hide()
        }
    }

    /** 微调实时生效：岛正显示时立即挪位置。 */
    fun onOffsetChanged(context: Context) {
        handler.post {
            try {
                if (root != null) {
                    val width = context.resources.displayMetrics.widthPixels
                    positionWindow(context, width)
                }
            } catch (e: Exception) {
                logSwallowed("onOffsetChanged#1", e)
            }
        }
    }

    /** 大小档位变化：岛正显示时立刻按新倍率重画。 */
    fun onSizeChanged(context: Context) {
        handler.post {
            try {
                val preview = previewEvent
                if (preview != null && root?.visibility == View.VISIBLE) {
                    render(context, expanded = true, eventOverride = preview)
                } else if (state.showing != null && root?.visibility == View.VISIBLE) {
                    render(context, expanded = expandedOf(state.showing))
                } else if (idleMascotShowing) {
                    renderIdleMascot(context)
                }
            } catch (e: Exception) {
                logSwallowed("onSizeChanged#1", e)
            }
        }
    }

    fun onEnabledChanged(context: Context) {
        handler.post {
            try {
                // 开关变化先重置全屏抑制判定，旧状态不带到新一轮。
                fullscreenSuppressed = false
                seenStatusBarVisible = false
                // 开关变化恢复上滑收起的闲置形象。
                mascotDismissedThisRound = false
                if (!IslandPrefs.enabled(context)) {
                    permissionRevoked = false
                    cancelWindowRetry()
                    setWindowStatus(IslandLogic.WindowStatus.UNKNOWN)
                    state.clearAll()
                    cancelPreview()
                    cancelDismissTimer()
                    cancelQueuePrune()
                    cancelCallReconcile()
                    cancelWatchdog()
                    musicSessionToken = null
                    musicSessionActivity = null
                    contentIntents.clear()
                    seededActive.clear()
                    trackedCallKeys.clear()
                    callWillSpeakOverrides.clear()
                    lastKnownMediaControllers = emptyList()
                    failedA11yInstance = null
                    failedA11yOverlayPref = null
                    wasPlugged = false
                    forcePlugTransition = false
                    chargingPopGate.onUnplugged()
                    albumBitmap = null
                    unregisterReceivers()
                    unregisterMediaCallback()
                    teardownAll()
                } else if (!hasWindowPermission(context)) {
                    // 开了但没悬浮窗权限：接收器先注册记充电状态，
                    // 授权恢复时对账立即生效。
                    ensureReceivers(context)
                    cleanupForPermissionRevoked()
                } else {
                    // 开岛立即对账：正听歌/正充电常住马上出现。
                    // 旧建窗失败态一并清，待对账重新判定。
                    permissionRevoked = false
                    clearFailedWindowStatus()
                    ensureReceivers(context)
                    reconcileResidents(context)
                }
            } catch (e: Exception) {
                logSwallowed("onEnabledChanged#empty1", e)
                hide()
            }
        }
    }

    /**
     * 充电常住开关变化：开着且正充电立刻常住；关了收起常住
     * （下次插电弹一下）。两种切换都删排队的充电弹一下，
     * 不让它之后再顶上来重复弹。
     */
    fun onChargingResidentChanged(context: Context) {
        handler.post {
            try {
                if (!canShow(context)) {
                    state.removeQueuedByKey("charging-transient")
                    checkPermissionAtEntry(context)
                    return@post
                }
                ensureReceivers(context)
                val removedQueued = state.removeQueuedByKey("charging-transient")
                if (!IslandPrefs.chargingResident(context)) {
                    val wasShowing = state.showing?.kind == IslandLogic.Kind.CHARGING
                    state.clearCharging()
                    if (previewEvent != null) {
                        if (removedQueued) renderBubble(resize = true)
                    } else if (wasShowing) {
                        val showing = state.showing
                        if (showing == null) hide()
                        else render(context, expanded = expandedOf(showing))
                    } else if (removedQueued) {
                        renderBubble(resize = true)
                    }
                } else {
                    refreshBattery(context, plugTransition = false)
                    if (removedQueued && previewEvent == null &&
                        state.showing != null
                    ) {
                        render(context, expanded = expandedOf(state.showing))
                    } else if (removedQueued) {
                        renderBubble(resize = true)
                    }
                }
                scheduleQueuePrune(context)
            } catch (e: Exception) {
                logSwallowed("onChargingResidentChanged#empty1", e)
                hide()
            }
        }
    }

    private fun ensureReceivers(context: Context) {
        ensureBatteryReceiver(context)
        ensureScreenReceiver(context)
    }

    private fun unregisterReceivers() {
        val ctx = appContext
        try {
            batteryReceiver?.let { ctx?.unregisterReceiver(it) }
        } catch (e: Exception) {
            logSwallowed("unregisterReceivers#1", e)
        }
        batteryReceiver = null
        try {
            screenReceiver?.let { ctx?.unregisterReceiver(it) }
        } catch (e: Exception) {
            logSwallowed("unregisterReceivers#2", e)
        }
        screenReceiver = null
    }

    private fun ensureBatteryReceiver(context: Context) {
        if (batteryReceiver != null) return
        try {
            val ctx = context.applicationContext
            appContext = ctx
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    handler.post {
                        try {
                            onBatteryIntent(c, intent)
                        } catch (e: Exception) {
                            logSwallowed("onReceive#1", e)
                        }
                    }
                }
            }
            val sticky = ctx.registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            batteryReceiver = receiver
            // 注册即拿到当前电量：已在充电且常住开着，立刻显示。
            if (sticky != null) {
                handler.post {
                    try {
                        onBatteryIntent(ctx, sticky, initial = true)
                    } catch (e: Exception) {
                        logSwallowed("onReceive#2", e)
                    }
                }
            }
        } catch (e: Exception) {
            logSwallowed("onReceive#3", e)
        }
    }

    /**
     * 锁屏/解锁/转屏监听：已显示的岛熄屏或转横屏主动收起，
     * 解锁或转回竖屏恢复常住。岛关时反注册。
     */
    private fun ensureScreenReceiver(context: Context) {
        if (screenReceiver != null) return
        try {
            val ctx = context.applicationContext
            appContext = ctx
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    handler.post {
                        try {
                            if (!canShow(c)) {
                                cancelAnimations()
                                waveView?.stop()
                                clearIdleMascotLayout()
                                root?.visibility = View.GONE
                                checkPermissionAtEntry(c)
                                return@post
                            }
                            checkPermissionAtEntry(c)
                            when (intent.action) {
                                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                                    val save = try {
                                        (c.getSystemService(
                                            Context.POWER_SERVICE,
                                        ) as PowerManager).isPowerSaveMode
                                    } catch (e: Exception) {
                                        false
                                    }
                                    if (save) {
                                        Log.i(TAG, "power save on: mascot animation paused")
                                        stopMascotAnimation()
                                        waveView?.stop()
                                    } else if (idleMascotShowing) {
                                        Log.i(TAG, "power save off: mascot animation resumes")
                                        renderIdleMascot(c)
                                    } else {
                                        // 关省电恢复声波：音乐/通知
                                        // 显示中声波别静态到下一首。
                                        val shown = previewEvent
                                            ?: state.showing
                                        val speaking = shown != null &&
                                            IslandLogic.waveAnimationAllowed(
                                                willSpeak = shown.willSpeak,
                                                isMusic = shown.kind ==
                                                    IslandLogic.Kind.MUSIC,
                                                isPreview =
                                                    previewEvent != null,
                                                actuallySpeaking =
                                                    SpeakEngine
                                                        .speakingState.value,
                                            )
                                        if (IslandLogic.shouldStartWave(
                                                speaking,
                                                powerSave = false,
                                                animatorsEnabled =
                                                    animationsEnabled(),
                                            ) &&
                                            waveView?.visibility ==
                                            View.VISIBLE
                                        ) {
                                            waveView?.start()
                                        }
                                    }
                                }
                                Intent.ACTION_SCREEN_OFF -> {
                                    mascotSuppressedCache = true
                                    // 息屏冻结当前条计时与排队 TTL，
                                    // 不在看不见时烧完队列；充电条
                                    // 按电量真值对账，解锁恢复计时。
                                    syncSuppressionPause(c)
                                    refreshBattery(c, plugTransition = false)
                                    cancelAnimations()
                                    waveView?.stop()
                                    clearIdleMascotLayout()
                                    root?.visibility = View.GONE
                                    ensureCurrentTimer(c)
                                }
                                Intent.ACTION_USER_PRESENT,
                                Intent.ACTION_SCREEN_ON,
                                Intent.ACTION_CONFIGURATION_CHANGED,
                                -> {
                                    // 解锁/亮屏/转屏对账：睡眠暂停的
                                    // 计时到期条、排队过期条、拔电
                                    // 漏广播的充电条、已结束来电，
                                    // 一并清掉再画，不把卡死条原样
                                    // 恢复显示。Handler 计时在深睡
                                    // 时按 uptime 暂停，只靠它不够。
                                    mascotSuppressedCache =
                                        suppressedNow(c)
                                    // 解锁/转回竖屏先恢复冻结计时
                                    // （平移截止时刻），再清真到期条。
                                    syncSuppressionPause(c)
                                    refreshBattery(c, plugTransition = false)
                                    expireDueBeforeShow(c)
                                    reconcileCallEntries(c, force = true)
                                    val preview = previewEvent
                                    if (preview != null) {
                                        if (previewDeadlineAt != null &&
                                            now() >= (previewDeadlineAt ?: 0L)
                                        ) {
                                            endPreview(c)
                                        } else {
                                            render(c, expanded = true, eventOverride = preview)
                                            ensurePreviewTimer(c)
                                        }
                                    } else if (state.showing != null) {
                                        render(c, expanded = expandedOf(state.showing))
                                    } else {
                                        hide()
                                    }
                                    ensureCurrentTimer(c)
                                    scheduleCallReconcile(c)
                                    scheduleWatchdog(c)
                                }
                            }
                        } catch (e: Exception) {
                            logSwallowed("onReceive#4", e)
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                // 省电模式开关感知：开省电立刻停形象呼吸，
                // 关省电闲置形象恢复动画，不等下次重画。
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            ctx.registerReceiver(receiver, filter)
            screenReceiver = receiver
        } catch (e: Exception) {
            logSwallowed("onReceive#5", e)
        }
    }

    private fun refreshBattery(context: Context, plugTransition: Boolean) {
        try {
            val sticky = context.applicationContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            if (sticky != null) onBatteryIntent(context, sticky, initial = !plugTransition)
        } catch (e: Exception) {
            logSwallowed("refreshBattery#1", e)
        }
    }

    /**
     * 充电岛：常住开=充电期间一直显示电量，充满显示已充满，拔电收起；
     * 常住关=插电那一下弹绿色电池+电量几秒收回。优先级低于来电/通知/听歌。
     * 内容没变不重画；弹一下排队时不设计时，顶上来才计时；
     * 两路插电广播靠 chargingPopGate 去重。
     */
    private fun onBatteryIntent(context: Context, intent: Intent, initial: Boolean = false) {
        try {
            onBatteryIntentInternal(context, intent, initial)
        } catch (e: Exception) {
            logSwallowed("onBatteryIntent#empty1", e)
            // 电量 sticky/广播回调异常只丢这一次电量更新，不拖岛。
        }
    }

    private fun onBatteryIntentInternal(
        context: Context,
        intent: Intent,
        initial: Boolean = false,
    ) {
        // 电量真值以此刻 sticky 为准，不信排队中的旧 intent：
        // 插电时的旧广播 post 迟到执行（息屏/队列积压）会把
        // 已拔电清掉的充电条重新 offer 回来卡住。sticky 查
        // 不到才退回 intent 本身。
        val sticky = try {
            context.applicationContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
        } catch (e: Exception) {
            logSwallowed("onBatteryIntentInternal#empty1", e)
            null
        }
        val effective = sticky ?: intent
        val plugged =
            effective.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (!canShow(context)) {
            // 撤销/关着期间也记插拔：拔电清全部充电条，
            // 插电不补弹，授权恢复按真实状态定不复活。
            wasPlugged = plugged
            forcePlugTransition = false
            if (!plugged) {
                chargingPopGate.onUnplugged()
                state.clearChargingAll(now())
            }
            checkPermissionAtEntry(context)
            return
        }
        checkPermissionAtEntry(context)
        val level = effective.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = effective.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val status = effective.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val full = status == BatteryManager.BATTERY_STATUS_FULL || pct >= 100
        val plugTransition = plugged &&
            (forcePlugTransition || (!wasPlugged && !initial))
        if (plugTransition) mascotDismissedThisRound = false
        if (plugged) forcePlugTransition = false
        wasPlugged = plugged
        if (!plugged) {
            // 电量广播报非充电也对账必收：常驻/排队/当前
            // 弹一下一并清，下一条顶上重新计时。
            chargingPopGate.onUnplugged()
            clearChargingEverywhere(context)
            return
        }
        val title = if (full) "已充满" else "充电中"
        val body = if (pct >= 0) "$pct%" else ""
        if (IslandPrefs.chargingResident(context)) {
            val event = IslandLogic.Event(
                key = "charging",
                packageName = context.packageName,
                appLabel = title,
                title = title,
                body = body,
                willSpeak = false,
                kind = IslandLogic.Kind.CHARGING,
                at = now(),
            )
            val beforeQueued = state.queuedCount
            when (state.offer(event, now())) {
                IslandLogic.OfferResult.IMMEDIATE ->
                    if (previewEvent == null) render(context, expanded = false)
                IslandLogic.OfferResult.QUEUED,
                IslandLogic.OfferResult.UNCHANGED,
                IslandLogic.OfferResult.DROPPED,
                -> if (state.queuedCount != beforeQueued) {
                    renderBubble(resize = true)
                }
            }
        } else if (chargingPopGate.tryPop(plugTransition)) {
            // 弹一下：走当前条队列，通知/来电在时排队等，完了回常驻。
            val event = IslandLogic.Event(
                key = "charging-transient",
                packageName = context.packageName,
                appLabel = title,
                title = title,
                body = body,
                willSpeak = false,
                kind = IslandLogic.Kind.NOTIFICATION,
                at = now(),
            )
            val beforeQueued = state.queuedCount
            when (state.offer(event, now())) {
                IslandLogic.OfferResult.IMMEDIATE -> {
                    try {
                        cancelPreview()
                        render(context, expanded = false)
                    } finally {
                        scheduleDismiss(context, event)
                    }
                }
                // 排队只刷新小泡并缩岛宽，不设计时。
                IslandLogic.OfferResult.QUEUED -> renderBubble(resize = true)
                IslandLogic.OfferResult.UNCHANGED,
                IslandLogic.OfferResult.DROPPED,
                -> if (state.queuedCount != beforeQueued) {
                    renderBubble(resize = true)
                }
            }
            scheduleQueuePrune(context)
        }
        ensureCurrentTimer(context)
        scheduleWatchdog(context)
    }

    private fun isLocked(context: Context): Boolean = try {
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    } catch (e: Exception) {
        logSwallowed("isLocked#empty1", e)
        false
    }

    private fun isScreenOff(context: Context): Boolean = try {
        !(context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    } catch (e: Exception) {
        logSwallowed("isScreenOff#empty1", e)
        false
    }

    private fun isLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * 统一抑制判定：锁屏/熄屏/横屏/全屏避让任一成立就不显示。
     * 全屏抑制恢复不只靠 insets 回调：render 前主动查一次
     * 状态栏 insets，状态栏已回来就解除。
     */
    /** 状态栏此刻是否可见（窗口 insets 实查，旧系统走 insetTop）。 */
    private fun statusBarVisibleNow(): Boolean = try {
        val insets = root?.rootWindowInsets
        when {
            insets == null -> false
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                insets.isVisible(android.view.WindowInsets.Type.statusBars())
            else -> @Suppress("DEPRECATION") insets.systemWindowInsetTop > 0
        }
    } catch (e: Exception) {
        logSwallowed("statusBarVisibleNow#empty1", e)
        false
    }

    /**
     * 全屏抑制期间保证隐藏窗口在：切层/撤销拆窗后 root 没了，
     * render 若先判抑制直接返回，窗口永不重建、insets 永不
     * 回调，退出全屏岛也恢复不了（死锁）。抑制时仍建窗
     * 藏着收 insets 并主动请求派发，状态栏回来即解除。
     */
    private fun ensureSuppressionWindow(context: Context) {
        if (!fullscreenSuppressed) return
        if (root?.isAttachedToWindow == true) {
            root?.visibility = View.GONE
            // 已附着也主动请求 insets 派发：退出全屏的信号
            // 不只靠系统主动回调，漏了也能靠这次请求解除。
            root?.requestApplyInsets()
            return
        }
        if (!canShow(context)) return
        if (ensureWindow(context)) {
            root?.visibility = View.GONE
            root?.requestApplyInsets()
        }
    }

    private fun isSuppressed(context: Context): Boolean {
        if (fullscreenSuppressed) {
            // 窗口不在就先建隐藏窗收 insets，不拿缺失判据
            // 维持抑制空转。
            ensureSuppressionWindow(context)
            if (statusBarVisibleNow()) {
                fullscreenSuppressed = false
                seenStatusBarVisible = true
                cancelSuppressionRecheck()
            }
        }
        val suppressed = fullscreenSuppressed || isLocked(context) ||
            isScreenOff(context) || isLandscape(context)
        // 同步本地抑制标志，帧循环每帧只看它不查系统。
        mascotSuppressedCache = suppressed
        return suppressed
    }

    private fun cancelSuppressionRecheck() {
        suppressionRecheck?.let { handler.removeCallbacks(it) }
        suppressionRecheck = null
    }

    /** 全屏抑制期间超时复查：insets 回调漏了也能自己恢复。 */
    private fun scheduleSuppressionRecheck(context: Context) {
        cancelSuppressionRecheck()
        val r = Runnable {
            try {
                if (!fullscreenSuppressed) return@Runnable
                if (state.showing == null && previewEvent == null &&
                    !idleMascotWanted(context)
                ) return@Runnable
                // 复查先保证隐藏窗在并请求 insets 派发，
                // 判据与 render 同源但窗口缺失时不再空转。
                ensureSuppressionWindow(context)
                root?.requestApplyInsets()
                val preview = previewEvent
                if (preview != null) {
                    render(context, expanded = true, eventOverride = preview)
                } else if (state.showing != null) {
                    render(context, expanded = expandedOf(state.showing))
                } else {
                    // 只有闲置形象：抑制解除后趴回来。
                    hide()
                }
                if (fullscreenSuppressed) scheduleSuppressionRecheck(context)
            } catch (e: Exception) {
                logSwallowed("scheduleSuppressionRecheck#1", e)
            }
        }
        suppressionRecheck = r
        handler.postDelayed(r, 5000L)
    }

    private fun cancelDismissTimer() {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = null
        dismissRunnableForKey = null
    }

    /**
     * 确保当前条计时在排：按绝对截止时刻（普通 deadline/
     * 15 秒硬上限、来电 10 分钟硬上限）补排，补排不延长
     * 寿命。任何入口（新通知、解锁、打开应用、看门狗）
     * 都可调用，计时丢失的卡死条靠它自恢复。
     */
    private fun ensureCurrentTimer(context: Context) {
        val cur = state.current ?: return
        scheduleDismiss(context, cur)
    }

    /** 到期当前条/排队过期条清掉并重画下一条；没到期不动。 */
    private fun expireDueBeforeShow(context: Context) {
        syncSuppressionPause(context)
        if (state.isPaused) return
        if (!state.pruneExpiredOnWake(now())) return
        cancelDismissTimer()
        if (previewEvent != null) {
            renderBubble(resize = true)
        } else {
            showShowing(context)
        }
        scheduleQueuePrune(context)
    }

    /**
     * 拔电必收：充电常驻、排队/当前弹一下一并清并重画。
     * 预览占屏时只清状态刷新小泡，预览结束显示下一条。
     */
    private fun clearChargingEverywhere(context: Context) {
        val wasShowingCharging =
            state.showing?.kind == IslandLogic.Kind.CHARGING ||
                state.current?.key == "charging-transient"
        val removed = state.clearChargingAll(now())
        when {
            removed == IslandLogic.RemoveResult.CURRENT -> {
                cancelDismissTimer()
                if (previewEvent != null) renderBubble(resize = true)
                else showShowing(context)
            }
            removed == IslandLogic.RemoveResult.QUEUED ->
                renderBubble(resize = true)
            wasShowingCharging -> {
                val showing = state.showing
                if (previewEvent != null) renderBubble(resize = true)
                else if (showing == null) hide()
                else render(context, expanded = expandedOf(showing))
            }
        }
        scheduleQueuePrune(context)
        ensureCurrentTimer(context)
        scheduleWatchdog(context)
    }

    /** 此刻是否真插着电（sticky 真值）；查不到返回 null。 */
    private fun isPluggedNow(context: Context): Boolean? = try {
        val sticky = context.applicationContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )
        sticky?.let {
            it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        }
    } catch (e: Exception) {
        logSwallowed("isPluggedNow#empty1", e)
        null
    }

    /** 淘汰/过期后清无主 contentIntents，不留旧意图误开。 */
    private fun pruneContentIntents() {
        val keep = mutableSetOf<String>()
        state.current?.key?.let { keep.add(it) }
        keep.addAll(state.queuedKeys())
        state.music?.key?.let { keep.add(it) }
        state.charging?.key?.let { keep.add(it) }
        keep.addAll(seededActive.keys)
        keep.addAll(trackedCallKeys)
        contentIntents.keys.retainAll(keep)
    }

    private fun cancelWatchdog() {
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        watchdogRunnable = null
        watchdogScheduledDelayMs = null
    }

    /**
     * 卡死自恢复看门狗：当前条/预览/充电条在时每秒对账——
     * 到期强制收、计时缺失或归属不对补排、预览超时结束、
     * 无电充电条清掉、来电活跃名单对账。什么都不在时自停，
     * 不空转耗电。深睡时 Handler 暂停，解锁对账补这一刀。
     */
    private fun scheduleWatchdog(context: Context) {
        // 只留 applicationContext：看门狗链不持有服务/Activity。
        val context = context.applicationContext
        // 岛关着不排看门狗（预览超时由 tick 前置处理兜底）。
        if (!IslandPrefs.enabled(context) && previewEvent == null) {
            cancelWatchdog()
            return
        }
        // 纯音乐常驻也要看门狗：会话停了回调漏掉时靠它收残留。
        // 闲置形象进慢档：被系统摘掉后靠对账重画回来，
        // 纯闲置不 1 秒常查。
        val delay = IslandLogic.watchdogDelayMs(
            hasCurrentOrPreview = previewEvent != null ||
                (state.current != null &&
                    state.current?.kind != IslandLogic.Kind.CALL),
            hasCallOnly = previewEvent == null &&
                state.current?.kind == IslandLogic.Kind.CALL,
            hasMusic = state.music != null,
            hasCharging = state.charging != null ||
                "charging-transient" in state.queuedKeys(),
            hasVisibleWindow = root?.visibility == View.VISIBLE ||
                orphanWindows.any { it.visibility == View.VISIBLE },
            hasIdleMascot = idleMascotWanted(context),
        ) ?: return
        val existingDelay = watchdogScheduledDelayMs
        if (watchdogRunnable != null && existingDelay != null) {
            if (delay >= existingDelay) return
            // 分档升级：充电慢档（15 秒）排着时新当前条/预览
            // 进来，取消慢档按快档重排，不等慢档到点才对账。
            cancelWatchdog()
        }
        lateinit var r: Runnable
        r = Runnable {
            if (watchdogRunnable === r) {
                watchdogRunnable = null
                watchdogScheduledDelayMs = null
            }
            try {
                watchdogTick(context)
            } catch (e: Exception) {
                logSwallowed("scheduleWatchdog#1", e)
            }
            scheduleWatchdog(context)
        }
        watchdogRunnable = r
        watchdogScheduledDelayMs = delay
        // 轮询降档：当前条/预览 1 秒对账；音乐常驻 5 秒查
        // 会话；只有充电常驻/闲置形象 15 秒对账（拔电广播
        // 是主路、形象被摘靠慢档重画），常驻几小时不频繁唤醒。
        handler.postDelayed(r, delay)
    }

    /**
     * 看门狗窗口对账：状态空但窗口可见（孤儿冻结帧）收掉；
     * 有预览/当前条但窗口没真显示就重画。没真显示含
     * detached（被系统摘掉但 View 仍 VISIBLE，只查
     * visibility 会漏），刚 addView 的 1.5 秒附着待定期
     * 豁免不误判。判定走 IslandLogic.watchdogWindowAction
     * 纯函数。孤儿先尽力移除。
     */
    private fun reconcileWatchdogWindow(context: Context) {
        retryOrphanRemoval()
        orphanWindows.forEach {
            try { it.visibility = View.GONE } catch (e: Exception) {
                logSwallowed("reconcileWatchdogWindow#1", e)
            }
        }
        val preview = previewEvent
        val showing = state.showing
        val rootView = root
        val visible = rootView?.visibility == View.VISIBLE
        val attached = rootView?.isAttachedToWindow == true
        val pendingAttach = windowPendingAttach(rootView)
        val usable = visible && (attached || pendingAttach)
        // isSuppressed 有副作用（全屏时建隐藏窗收 insets），
        // 只在真可能重画时查，与旧短路口径一致。
        val idleWanted = idleMascotWanted(context)
        val suppressed =
            if ((preview != null || showing != null || idleWanted) &&
                !usable
            ) {
                isSuppressed(context)
            } else {
                false
            }
        // 预览岛关着也能弹：权限口径只看窗口权限不看开关；
        // 真实内容必须岛开着且有权限（canShow）。
        val canShowWindow =
            if (preview != null) hasWindowPermission(context)
            else canShow(context)
        when (
            IslandLogic.watchdogWindowAction(
                hasPreview = preview != null,
                hasShowing = showing != null,
                idleMascotWanted = idleWanted,
                windowVisible = visible,
                windowAttached = attached,
                pendingAttach = pendingAttach,
                suppressed = suppressed,
                canShow = canShowWindow,
            )
        ) {
            IslandLogic.WatchdogWindowAction.HIDE ->
                root?.visibility = View.GONE
            IslandLogic.WatchdogWindowAction.RENDER_PREVIEW ->
                preview?.let {
                    render(context, expanded = true, eventOverride = it)
                }
            IslandLogic.WatchdogWindowAction.RENDER_SHOWING ->
                showing?.let {
                    render(context, expanded = expandedOf(it))
                }
            IslandLogic.WatchdogWindowAction.RENDER_IDLE ->
                renderIdleMascot(context)
            IslandLogic.WatchdogWindowAction.NONE -> Unit
        }
    }

    private fun watchdogTick(context: Context) {
        val context = context.applicationContext
        val t = now()
        // 预览超时前置：岛关着也要结束预览，不占屏卡死。
        val preview = previewEvent
        if (preview != null) {
            val deadline = previewDeadlineAt
            if (deadline != null && t >= deadline) {
                endPreview(context)
                return
            }
            if (previewDismissRunnable == null) ensurePreviewTimer(context)
            // 预览窗口对账岛关着也要做：预览窗被系统摘掉
            // （detached 但仍 VISIBLE）靠这里重画，不等超时。
            reconcileWatchdogWindow(context)
        }
        if (!IslandPrefs.enabled(context)) return
        // 抑制进出同步暂停/恢复，恢复补排计时。
        syncSuppressionPause(context)
        // 建窗重试耗尽后靠看门狗冷却复活：还有内容/形象
        // 等显示但窗口没附着时触发重试链（冷却判定在
        // scheduleWindowRetry 内），不永久不显示。
        if ((state.showing != null || previewEvent != null ||
                idleMascotWanted(context)) &&
            root?.isAttachedToWindow != true &&
            !windowPendingAttach(root) && !state.isPaused &&
            (canShow(context) || previewEvent != null)
        ) {
            scheduleWindowRetry(context)
        }
        // 声波认真出声对账：预测念的条真念起来补启动，
        // 念完/被拦停下，不靠预测一直跳。
        val shownForWave = previewEvent ?: state.showing
        if (shownForWave != null &&
            waveView?.visibility == View.VISIBLE &&
            root?.visibility == View.VISIBLE
        ) {
            val animate = IslandLogic.waveAnimationAllowed(
                willSpeak = shownForWave.willSpeak,
                isMusic = shownForWave.kind == IslandLogic.Kind.MUSIC,
                isPreview = previewEvent != null,
                actuallySpeaking = SpeakEngine.speakingState.value,
            )
            if (animate && waveView?.isRunning() != true &&
                IslandLogic.shouldStartWave(
                    true, powerSaveMode(context), animationsEnabled(),
                )
            ) {
                waveView?.start()
            } else if (!animate && waveView?.isRunning() == true) {
                waveView?.stop()
            }
        }
        // 无电充电条清掉（拔电广播全漏也收）。
        val hasCharging = state.charging != null ||
            state.current?.key == "charging-transient" ||
            "charging-transient" in state.queuedKeys()
        if (hasCharging && isPluggedNow(context) == false) {
            wasPlugged = false
            chargingPopGate.onUnplugged()
            clearChargingEverywhere(context)
        }
        // 当前条到期强制收；没到期但计时缺失/归属不对补排。
        val cur = state.current
        if (cur != null) {
            if (state.isCurrentExpired(t)) {
                advanceCurrent(context)
            } else if (dismissRunnable == null ||
                dismissRunnableForKey != cur.key
            ) {
                scheduleDismiss(context, cur)
            }
        }
        if (state.pruneQueue(t)) renderBubble(resize = true)
        pruneContentIntents()
        pruneShownCallbacks()
        // 纯音乐常驻兜底（5 秒节流）：主动查会话对账，
        // provider 不可用时看已注册控制器的实时播放状态，
        // 已暂停/停止/销毁就清残留，不等回调。缓冲等过渡
        // 状态超时收常驻不分 provider 可用与否：provider
        // 可用时过渡态对账只保留常驻，超时不清会永驻。
        if (state.music != null && t - lastMusicWatchdogAt >= 5_000L) {
            lastMusicWatchdogAt = t
            val pulled = pullMediaSessions(context)
            if (state.music != null) {
                val playback = try {
                    mediaController?.playbackState?.state
                } catch (e: Exception) {
                    logSwallowed("watchdogTick#empty1", e)
                    null
                }
                when {
                    playback != null &&
                        IslandLogic.isTransientPlaybackState(playback) -> {
                        if (musicTransientSince == 0L) {
                            musicTransientSince = t
                        } else if (IslandLogic.musicTransientExpired(
                                musicTransientSince, t,
                            )
                        ) {
                            // 缓冲超 30 秒还没真播放：收常驻
                            // 不永驻。保留手动抑制与回调，
                            // 真播放回来重新上岛。
                            musicTransientSince = 0L
                            albumBitmap = null
                            musicSessionActivity = null
                            state.clearMusicEventKeepSuppression()
                            if (previewEvent == null) {
                                val showing = state.showing
                                if (showing == null) hide()
                                else render(
                                    context,
                                    expanded = expandedOf(showing),
                                )
                            }
                        }
                    }
                    playback == PlaybackState.STATE_PLAYING -> {
                        musicTransientSince = 0L
                    }
                    playback != null &&
                        IslandLogic.isEndedPlaybackState(playback) -> {
                        musicTransientSince = 0L
                        if (!pulled) {
                            albumBitmap = null
                            musicSessionToken = null
                            musicSessionActivity = null
                            state.clearMusic()
                            if (previewEvent == null) {
                                val showing = state.showing
                                if (showing == null) hide()
                                else render(
                                    context,
                                    expanded = expandedOf(showing),
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            } else {
                musicTransientSince = 0L
            }
        }
        // 窗口对账：预览已在上面对账过，这里只对真实内容。
        if (previewEvent == null) reconcileWatchdogWindow(context)
        // 来电活跃名单对账（15 秒节流，名单查无即收、确认续命）。
        syncTrackedCallsFromState()
        if (trackedCallKeys.isNotEmpty() &&
            t - lastCallReconcileAt >=
            IslandLogic.CALL_RECONCILE_INTERVAL_MS
        ) {
            reconcileCallEntries(context, force = true)
        }
    }

    /** 当前条结束推进队列（计时到点/看门狗强制收共用）。 */
    private fun advanceCurrent(context: Context) {
        // 抑制期间计时到点也不推进队列：冻结等恢复，
        // 不在锁屏/横屏/全屏时把排队条一条条烧完。
        // 来电到期兜底除外（通话结束对账/绝对上限）。
        if (isSuppressed(context) &&
            state.current?.kind != IslandLogic.Kind.CALL
        ) {
            syncSuppressionPause(context)
            cancelDismissTimer()
            return
        }
        cancelDismissTimer()
        if (previewEvent != null) {
            // 预览占着时真实条到期只推进队列，不抢画面，
            // 下一条等预览结束由 endPreview 显示并重新计时；
            // 看门狗在预览超时后也会结束预览，不会卡住。
            val dismissedKey = state.current?.key
            state.dismissCurrent(now())
            if (dismissedKey != null) {
                contentIntents.remove(dismissedKey)
                dropPendingShown(dismissedKey)
            }
            pruneShownCallbacks()
            renderBubble(resize = true)
            scheduleQueuePrune(context)
            return
        }
        val dismissedKey = state.current?.key
        val next = state.dismissCurrent(now())
        if (dismissedKey != null) {
            contentIntents.remove(dismissedKey)
            dropPendingShown(dismissedKey)
        }
        pruneShownCallbacks()
        if (next == null) {
            hide()
        } else {
            try {
                render(context, expanded = expandedOf(next))
            } finally {
                ensureCurrentTimer(context)
            }
        }
        scheduleQueuePrune(context)
        scheduleWatchdog(context)
    }

    /**
     * 当前条自灭计时：普通条按 deadline/15 秒硬上限，
     * 来电按 10 分钟硬上限（正常靠挂断移除与活跃名单
     * 对账提前收）。锁屏/横屏/全屏抑制期间普通条计时
     * 冻结不排，恢复后按剩余时长补排，不烧队列。
     * 传入条目已不是当前条时绝不取消现有计时（旧 finally
     * 拿旧条目调用会把新当前条计时误杀成永驻），
     * 改为给真正的当前条补排。
     */
    private fun scheduleDismiss(context: Context, event: IslandLogic.Event) {
        if (isSuppressed(context) &&
            state.current?.kind != IslandLogic.Kind.CALL
        ) {
            syncSuppressionPause(context)
            cancelDismissTimer()
            scheduleWatchdog(context)
            return
        }
        val cur = state.current
        if (cur == null) {
            cancelDismissTimer()
            return
        }
        if (cur.key != event.key) {
            scheduleDismiss(context, cur)
            return
        }
        cancelDismissTimer()
        val delay = state.dismissDelayMs(now()) ?: return
        lateinit var r: Runnable
        r = Runnable {
            if (dismissRunnable === r) {
                dismissRunnable = null
                dismissRunnableForKey = null
            }
            try {
                advanceCurrent(context)
            } catch (e: Exception) {
                logSwallowed("scheduleDismiss#empty1", e)
                hide()
            }
        }
        dismissRunnable = r
        dismissRunnableForKey = cur.key
        handler.postDelayed(r, delay)
        scheduleWatchdog(context)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** 省电模式实查（查不到按非省电，不误停动画）。 */
    private fun powerSaveMode(context: Context): Boolean = try {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isPowerSaveMode
    } catch (e: Exception) {
        logSwallowed("powerSaveMode#empty1", e)
        false
    }

    /**
     * 系统动画是否开着：用户在开发者选项/无障碍里关掉动画
     * （animator duration scale=0）时无限动画会空转耗电，
     * 呼吸/声波/宽度动画一律不启动，直接落到终态。
     */
    private fun animationsEnabled(): Boolean = try {
        ValueAnimator.areAnimatorsEnabled()
    } catch (e: Exception) {
        logSwallowed("animationsEnabled#empty1", e)
        true
    }

    /**
     * 系统动画被关时呼吸/声波停下静态显示；用户再打开系统动画
     * 没有广播通知，不巡检就一直静态到下一条内容。这里低频
     * 复查：还想动但动画关着就继续等，打开了立刻补启动，
     * 不想动了（收起/关岛/省电）就停巡检，不空转。
     */
    private fun scheduleAnimationRecovery() {
        if (animationRecoveryPending) return
        animationRecoveryPending = true
        handler.postDelayed({
            animationRecoveryPending = false
            try {
                val ctx = appContext ?: return@postDelayed
                // 形象手动帧不受系统动画比例影响：没在跑就补启动，
                // 不等系统动画打开。声波仍跟系统，关着继续等。
                val mascotWanted = idleMascotShowing &&
                    mascotFrameRunnable == null &&
                    IslandPrefs.mascotAnimation(ctx) &&
                    !powerSaveMode(ctx)
                val shownForWave = previewEvent ?: state.showing
                val waveWanted = root?.visibility == View.VISIBLE &&
                    waveView?.visibility == View.VISIBLE &&
                    waveView?.isRunning() != true &&
                    !powerSaveMode(ctx) &&
                    shownForWave != null &&
                    IslandLogic.waveAnimationAllowed(
                        willSpeak = shownForWave.willSpeak,
                        isMusic =
                            shownForWave.kind == IslandLogic.Kind.MUSIC,
                        isPreview = previewEvent != null,
                        actuallySpeaking =
                            SpeakEngine.speakingState.value,
                    )
                if (mascotWanted) renderIdleMascot(ctx)
                if (waveWanted) {
                    if (animationsEnabled()) {
                        waveView?.start()
                    } else {
                        scheduleAnimationRecovery()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "animation recovery failed", e)
            }
        }, 2000)
    }

    /** 顶部预留 px：按所选形象与大小档位算，恒定不随状态增减。 */
    private fun computeTopReservePx(context: Context): Int = dp(
        context,
        IslandLogic.mascotTopReserveDp(
            IslandPrefs.mascot(context),
            IslandPrefs.sizeLevel(context),
        ),
    )

    /**
     * 同步顶部预留到胶囊/小泡上边距：预留变了才改布局，
     * 宽度动画每帧调 positionWindow 不反复触发重排。
     * 胶囊在窗口内恒下移预留高度，窗口顶恒上移同样高度，
     * 内容来走胶囊屏幕位置不变。
     */
    private fun applyTopReserve(context: Context) {
        val reserve = computeTopReservePx(context)
        topReservePx = reserve
        val island = islandView
        val islandLp = island?.layoutParams as? FrameLayout.LayoutParams
        if (island != null && islandLp != null &&
            islandLp.topMargin != reserve
        ) {
            islandLp.topMargin = reserve
            island.layoutParams = islandLp
        }
        val bubble = bubbleView
        val bubbleLp = bubble?.layoutParams as? FrameLayout.LayoutParams
        if (bubble != null && bubbleLp != null &&
            bubbleLp.topMargin != reserve
        ) {
            bubbleLp.topMargin = reserve
            bubble.layoutParams = bubbleLp
        }
    }

    /**
     * 岛宽动画：系统动画关着时直接落目标宽不空转；
     * 动画回调校验岛身还是当前窗口的，旧窗动画不串新窗。
     */
    private fun animateIslandWidth(
        context: Context,
        island: LinearLayout,
        startWidth: Int,
        targetWidth: Int,
        durationMs: Long,
        screenWidth: Int,
    ) {
        if (!animationsEnabled() || startWidth <= 0 ||
            startWidth == targetWidth
        ) {
            island.layoutParams = island.layoutParams.apply {
                width = targetWidth
            }
            island.requestLayout()
            positionWindow(context, screenWidth)
            return
        }
        // 先赋值再 start：start 可能同步回调，lateinit 未赋值
        // 就读 anim 会崩（boss 真机 lateinit anim 未初始化）。
        val anim = ValueAnimator.ofInt(startWidth, targetWidth)
        widthAnimator = anim
        anim.duration = durationMs
        anim.interpolator = OvershootInterpolator(1.1f)
        anim.addUpdateListener { a ->
            if (widthAnimator !== anim || islandView !== island) {
                a.cancel()
                return@addUpdateListener
            }
            val w = a.animatedValue as Int
            island.layoutParams = island.layoutParams.apply { width = w }
            positionWindow(context, screenWidth)
            island.requestLayout()
        }
        anim.start()
    }

    /** 顶部挖孔矩形（居中/左侧都算）；无挖孔返回 null。 */
    private fun topCutoutRect(context: Context): Rect? {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    wm.currentWindowMetrics.windowInsets.displayCutout
                } else {
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay?.cutout
                }
                val rects: List<Rect> = cutout?.boundingRects.orEmpty()
                return rects.filter { it.top <= dp(context, 8) }
                    .maxByOrNull { it.width() }
                    ?.takeIf { it.width() > 0 }
            }
        } catch (e: Exception) {
            logSwallowed("cutoutCenterX#1", e)
        }
        return null
    }

    /** 挖孔中心 x（像素）；无挖孔返回屏幕中心。 */
    private fun cutoutCenterX(context: Context, screenWidth: Int): Int =
        topCutoutRect(context)?.centerX() ?: (screenWidth / 2)

    /** 按实际建成的窗口层级更新真状态（退普通层如实标注）。 */
    private fun updateWindowStatusForType(context: Context, type: Int) {
        setWindowStatus(
            when {
                type == WindowManager.LayoutParams
                    .TYPE_ACCESSIBILITY_OVERLAY ->
                    IslandLogic.WindowStatus.A11Y
                IslandPrefs.a11yOverlay(context) &&
                    a11yFallbackRemembered(context) ->
                    IslandLogic.WindowStatus.FALLBACK_ORDINARY
                else -> IslandLogic.WindowStatus.ORDINARY
            },
        )
    }

    private fun ensureWindow(context: Context): Boolean {
        retryOrphanRemoval()
        // instance 快照：本轮层级判定/建窗上下文/失败记忆
        // 全用同一份，中途换 instance 不串。
        val a11yInstance = A11yService.instance
        val desiredType = desiredWindowType(context, a11yInstance)
        val existing = root
        if (existing != null) {
            // 刚 addView 还没 traversal：附着待定期复用现有窗，
            // 绝不误判摘掉另建第二窗留冻结孤儿。
            if (windowPendingAttach(existing)) return true
            if (existing.isAttachedToWindow &&
                currentWindowType == desiredType
            ) {
                updateWindowStatusForType(context, desiredType)
                return true
            }
            // 切层只拆窗，计时/预览剩余时长保留。
            if (existing.isAttachedToWindow) {
                destroyWindowOnly()
            } else {
                // 已被系统摘掉：先藏先摘（记孤儿重试）再清引用，
                // 不直接 clearWindowRefs 留可见孤儿。
                removeWindowBestEffort(existing)
                clearWindowRefs()
            }
        }
        if (!hasWindowPermission(context, a11yInstance)) {
            if (IslandPrefs.enabled(context) &&
                IslandPrefs.a11yOverlay(context) &&
                !Settings.canDrawOverlays(context) &&
                a11yFallbackRemembered(context, a11yInstance)
            ) {
                // 无障碍层失败且没普通权限：明说显示不了，
                // 并排自恢复重试（清失败记忆再试无障碍层）。
                setWindowStatus(
                    IslandLogic.WindowStatus.FAILED_NO_PERMISSION,
                )
                scheduleWindowRetry(context)
            }
            if (IslandPrefs.enabled(context)) {
                handler.post {
                    try {
                        cleanupForPermissionRevoked()
                    } catch (e: Exception) {
                        logSwallowed("ensureWindow#1", e)
                    }
                }
            }
            return false
        }
        // 无障碍层窗口必须用无障碍服务作上下文添加，否则系统拒收；
        // 普通悬浮窗用应用上下文。
        val ctx: Context = if (desiredType ==
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        ) {
            a11yInstance ?: context.applicationContext
        } else {
            context.applicationContext
        }
        appContext = context.applicationContext
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val island = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(ctx, 28).toFloat()
                setStroke(dp(ctx, 1), Color.argb(90, 148, 180, 220))
            }
            setPadding(dp(ctx, 14), dp(ctx, 5), dp(ctx, 14), dp(ctx, 5))
        }
        val icon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(ctx, 24), dp(ctx, 24),
            ).apply { gravity = Gravity.CENTER_VERTICAL }
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                leftMargin = dp(ctx, 10)
                rightMargin = dp(ctx, 8)
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        val title = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            includeFontPadding = false
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val body = TextView(ctx).apply {
            setTextColor(Color.argb(210, 210, 220, 235))
            textSize = 12.5f
            maxLines = 1
            includeFontPadding = false
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        texts.addView(title)
        texts.addView(body)
        val wave = WaveView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(ctx, 34), dp(ctx, 22),
            ).apply { gravity = Gravity.CENTER_VERTICAL }
        }
        // 静音/电池自绘图标：固定尺寸垂直居中，不用 emoji
        // 文本（缺字乱码、基线偏顶卡在卡片上沿）。
        val mute = StatusIconView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(ctx, 24), dp(ctx, 24),
            ).apply { gravity = Gravity.CENTER_VERTICAL }
            visibility = View.GONE
        }
        island.addView(icon)
        island.addView(texts)
        island.addView(wave)
        island.addView(mute)

        val bubble = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(ctx, 1), Color.argb(90, 148, 180, 220))
            }
            visibility = View.GONE
        }
        // 常驻形象：闲时趴在胶囊下沿偏右探头，默认隐藏；
        // 窗口只包住胶囊加形象，不挡大面积触摸。
        val mascot = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            // 窗口被系统摘掉时动画自停，不空转耗电。
            addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {}
                    override fun onViewDetachedFromWindow(v: View) {
                        // 只停自己窗口的呼吸：切层重建后旧窗
                        // detach 迟到，不误杀新窗口的呼吸动画。
                        if (mascotView === v) stopMascotAnimation()
                    }
                },
            )
        }
        // 透明区不吃触摸：只岛身、形象与小泡圆内接事件，其余返回 false
        // 让事件穿过去（配合 FLAG_NOT_TOUCH_MODAL）。
        // 手势在岛身按下后，后续 MOVE/UP/CANCEL 无论落点在哪
        // 都交给岛判定：上滑抬手必然落在岛上方之外，旧逻辑
        // 按落点过滤把 UP 吞掉，上滑永远收不掉（卡死主因之一）。
        val frame = object : FrameLayout(ctx) {
            init {
                // 呼吸底部预留 padding 不裁子视图，峰值不裁底。
                clipToPadding = false
                clipChildren = false
            }
            private var gestureStartedInIsland = false
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.action == MotionEvent.ACTION_DOWN) {
                    gestureStartedInIsland = false
                } else if (gestureStartedInIsland) {
                    val done = ev.action == MotionEvent.ACTION_UP ||
                        ev.action == MotionEvent.ACTION_CANCEL
                    val handled = super.dispatchTouchEvent(ev)
                    if (done) gestureStartedInIsland = false
                    return handled
                }
                val islandV = islandView
                val bubbleV = bubbleView
                val mascotV = mascotView
                val x = ev.x
                val y = ev.y
                val inIsland = islandV != null &&
                    x >= islandV.left && x < islandV.right &&
                    y >= islandV.top && y < islandV.bottom
                // 点形象与点岛同一套手势：点按回岛页、上滑收起。
                // 触摸区按实际显示的形象判定，不按偏好（设置
                // 刚改画面未换的一帧不误判）；Waller B 头在
                // 左端，横向左界放宽到 0 不切头，其余取中间段。
                val inMascot = mascotV != null &&
                    mascotV.visibility == View.VISIBLE && run {
                        val w = mascotV.right - mascotV.left
                        val h = mascotV.bottom - mascotV.top
                        x >= mascotV.left + w *
                            IslandLogic.mascotTouchLeftFraction(
                                displayedMascotKind,
                            ) &&
                            x < mascotV.right - w * 0.2f &&
                            y >= mascotV.top + h *
                            IslandLogic.mascotTouchTopFraction(
                                displayedMascotKind,
                            ) &&
                            y < mascotV.bottom
                    }
                val inBubble = bubbleV != null &&
                    bubbleV.visibility == View.VISIBLE && run {
                        val cx = (bubbleV.left + bubbleV.right) / 2f
                        val cy = (bubbleV.top + bubbleV.bottom) / 2f
                        val rx = bubbleV.width / 2f
                        val ry = bubbleV.height / 2f
                        rx > 0 && ry > 0 &&
                            ((x - cx) * (x - cx)) / (rx * rx) +
                            ((y - cy) * (y - cy)) / (ry * ry) <= 1f
                    }
                if (!inIsland && !inBubble && !inMascot) return false
                if (inBubble && !inIsland && !inMascot) {
                    // 点排队小泡切到下一条，不再吞掉没反应。
                    if (ev.action == MotionEvent.ACTION_UP) {
                        dismissShown(ctx)
                    }
                    return true
                }
                if (ev.action == MotionEvent.ACTION_DOWN) {
                    gestureStartedInIsland = true
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        // 透明预留区不吃触摸：窗口触摸区只圈岛身/形象/小泡，
        // 预留的透明边距（左右/底部/顶部）点按与下拉都穿过去，
        // 不挡状态栏下拉与底下应用。布局变化时系统重算。
        // 内部触摸区是隐藏 API，反射调用，失败就保持整窗可触摸。
        try {
            val listenerClass = Class.forName(
                "android.view.ViewTreeObserver\$OnComputeInternalInsetsListener",
            )
            val infoClass = Class.forName(
                "android.view.ViewTreeObserver\$InternalInsetsInfo",
            )
            val listener = java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.classLoader, arrayOf(listenerClass),
            ) { _, _, args ->
                var info: Any? = null
                try {
                    info = args[0]
                    // 先把触摸区全算好，最后才切 REGION 模式：
                    // 中途异常不留下「模式已切、区域是空的」
                    // 触摸全死状态。
                    val region = android.graphics.Region()
                    fun addRect(v: View?) {
                        if (v == null || v.visibility != View.VISIBLE) return
                        if (v.right > v.left && v.bottom > v.top) {
                            region.op(
                                android.graphics.Rect(v.left, v.top, v.right, v.bottom),
                                android.graphics.Region.Op.UNION,
                            )
                        }
                    }
                    addRect(islandView)
                    val mascotV = mascotView
                    if (mascotV != null && mascotV.visibility == View.VISIBLE) {
                        val w = mascotV.right - mascotV.left
                        val h = mascotV.bottom - mascotV.top
                        val left = mascotV.left + (w *
                            IslandLogic.mascotTouchLeftFraction(displayedMascotKind)).toInt()
                        val top = mascotV.top + (h *
                            IslandLogic.mascotTouchTopFraction(displayedMascotKind)).toInt()
                        region.op(
                            android.graphics.Rect(
                                left, top,
                                mascotV.right - (w * 0.2f).toInt(), mascotV.bottom,
                            ),
                            android.graphics.Region.Op.UNION,
                        )
                    }
                    addRect(bubbleView)
                    val touchable = infoClass.getField("touchableRegion").get(info)
                        as android.graphics.Region
                    touchable.set(region)
                    // 区域填好最后切模式（3=TOUCHABLE_INSETS_REGION）。
                    infoClass.getMethod("setTouchableInsets", Int::class.java)
                        .invoke(info, 3)
                } catch (e: Exception) {
                    // 复位整窗可触摸（0=TOUCHABLE_INSETS_FRAME）：
                    // 反射失败宁可透明区也吃触摸，不让岛触摸全死；
                    // 日志限流记一次，不空吞。
                    try {
                        info?.let {
                            infoClass
                                .getMethod("setTouchableInsets", Int::class.java)
                                .invoke(it, 0)
                        }
                    } catch (e2: Exception) {
                        logInsetsFailure(e2)
                    }
                    logInsetsFailure(e)
                }
                null
            }
            frame.viewTreeObserver.javaClass
                .getMethod("addOnComputeInternalInsetsListener", listenerClass)
                .invoke(frame.viewTreeObserver, listener)
        } catch (e: Exception) {
            // 监听器装不上：保持默认整窗可触摸，限流记一次。
            logInsetsFailure(e)
        }
        frame.addView(
            island,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            )
        )
        // 小泡在窗口右端独立占位：窗口宽=岛宽+小泡位（positionWindow
        // 负责），小泡贴右端，不压岛身。
        frame.addView(
            bubble,
            FrameLayout.LayoutParams(dp(ctx, 30), dp(ctx, 30), Gravity.TOP or Gravity.END)
        )
        // 形象在岛身下沿偏右探头（闲时才显示，尺寸 renderIdle 定），
        // 避开正中上方摄像头。
        frame.addView(
            mascot,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            )
        )

        // 全屏判定：悬浮窗 insets 里状态栏从可见变不可见，
        // 说明前台进了竖屏全屏（视频/游戏藏状态栏），岛收起避让；
        // 状态栏回来恢复显示常驻。从没见过可见不抑制，防误杀。
        frame.setOnApplyWindowInsetsListener { _, insets ->
            try {
                val visible = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    insets.isVisible(android.view.WindowInsets.Type.statusBars())
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetTop > 0
                }
                if (visible) seenStatusBarVisible = true
                val suppress = IslandLogic.fullscreenSuppress(
                    seenStatusBarVisible, visible, fullscreenSuppressed,
                )
                if (suppress != fullscreenSuppressed) {
                    fullscreenSuppressed = suppress
                    // 本地抑制标志即时同步，帧循环下一帧就停。
                    mascotSuppressedCache = suppress
                    handler.post {
                        try {
                            // 全屏进出同步冻结/恢复队列计时，
                            // 全屏看视频期间不烧排队条。
                            syncSuppressionPause(ctx)
                            if (suppress) {
                                cancelAnimations()
                                waveView?.stop()
                                clearIdleMascotLayout()
                                root?.visibility = View.GONE
                                scheduleSuppressionRecheck(ctx)
                            } else {
                                cancelSuppressionRecheck()
                                val preview = previewEvent
                                if (preview != null) {
                                    render(ctx, expanded = true, eventOverride = preview)
                                } else if (state.showing != null) {
                                    render(ctx, expanded = expandedOf(state.showing))
                                } else {
                                    // 退出全屏闲置形象趴回来。
                                    hide()
                                }
                            }
                        } catch (e: Exception) {
                            logSwallowed("addRect#1", e)
                        }
                    }
                }
            } catch (e: Exception) {
                logSwallowed("addRect#2", e)
            }
            insets
        }

        var downX = 0f
        var downY = 0f
        var downAtMs = 0L
        var lastX = 0f
        var lastY = 0f
        val islandTouch = View.OnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    downAtMs = ev.eventTime
                    lastX = ev.rawX
                    lastY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = ev.rawX
                    lastY = ev.rawY
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // CANCEL（系统手势抢走）也按最后位置判定：
                    // 已经滑够上滑距离就收，不等抬手事件。
                    val endX = if (ev.action == MotionEvent.ACTION_UP) {
                        ev.rawX
                    } else {
                        lastX
                    }
                    val endY = if (ev.action == MotionEvent.ACTION_UP) {
                        ev.rawY
                    } else {
                        lastY
                    }
                    val density = ctx.resources.displayMetrics.density
                    val action = IslandLogic.touchAction(
                        (endX - downX) / density,
                        (endY - downY) / density,
                        // 长按时长判定：按住超 500ms 松手不算点按。
                        durationMs = ev.eventTime - downAtMs,
                    )
                    when (action) {
                        // 上滑必收：预览/常驻/来电/抑制残留
                        // 任何状态都收当前条（见 dismissShown）。
                        IslandLogic.TouchAction.SWIPE_UP ->
                            dismissShown(ctx, forceCurrent = true)
                        IslandLogic.TouchAction.TAP -> {
                            if (ev.action == MotionEvent.ACTION_CANCEL) {
                                Unit
                            } else {
                                // 点岛回对应应用，不停朗读（朗读靠
                                // 音量键/晃动停，和以前一样）。
                                openShownApp(ctx)
                            }
                        }
                        // 横滑/下滑/拖动不误触。
                        IslandLogic.TouchAction.IGNORE -> Unit
                    }
                    true
                }
                else -> true
            }
        }
        island.setOnTouchListener(islandTouch)
        mascot.setOnTouchListener(islandTouch)

        // 顶部预留按所选形象恒定：建窗即把胶囊/小泡下移
        // 预留高度，窗口顶相应上移，胶囊位置与闲置时一致。
        topReservePx = computeTopReservePx(context)
        (island.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.topMargin = topReservePx
            island.layoutParams = it
        }
        (bubble.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.topMargin = topReservePx
            bubble.layoutParams = it
        }
        val type = desiredType
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            // boss 定：展开态保持状态栏下面，不挡通知栏内容；
            // 常住小胶囊在状态栏行。普通悬浮窗盖不住系统横幅。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = IslandLogic.windowTopPx(
                dp(ctx, 6 + IslandPrefs.BASE_OFFSET_Y_DP + IslandPrefs.offsetYDp(ctx)),
                topReservePx,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return try {
            try {
                wm.addView(frame, lp)
            } catch (e: Exception) {
                logSwallowed("ensureWindow#addView", e)
                if (type == WindowManager.LayoutParams
                        .TYPE_ACCESSIBILITY_OVERLAY
                ) {
                    // 记住这次失败（按快照 instance）：同一
                    // instance 后续直接退普通层，不反复拆窗
                    // 重试无障碍层；instance/开关变化才清记忆。
                    failedA11yInstance = a11yInstance
                    failedA11yOverlayPref = IslandPrefs.a11yOverlay(context)
                }
                // 无障碍层添加失败且普通悬浮窗可用：退回普通层，
                // 不让岛消失。回退重建整个 frame：旧 frame 是
                // 无障碍上下文建的、可能半挂在窗口上，复用它
                // 用应用上下文重新 addView 容易再失败或留孤儿；
                // 拆掉重走 ensureWindow 按普通层新建。
                if (type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY ||
                    !Settings.canDrawOverlays(context)
                ) throw e
                removeWindowBestEffort(frame)
                clearWindowRefs()
                return ensureWindow(context)
            }
            currentWindowType = lp.type
            windowAddedAt = now()
            cancelWindowRetry()
            updateWindowStatusForType(context, lp.type)
            root = frame
            islandView = island
            bubbleView = bubble
            iconView = icon
            titleView = title
            bodyView = body
            waveView = wave
            muteView = mute
            mascotView = mascot
            params = lp
            true
        } catch (e: Exception) {
            logSwallowed("ensureWindow#empty1", e)
            // addView 半失败可能已挂上：先藏尽力移除，不留孤儿。
            removeWindowBestEffort(frame)
            root = null
            currentWindowType = null
            // 建窗失败自恢复：常驻/形象还在等显示时退避重试，
            // 不一直不显示。addView 失败一律置失败态——普通
            // 窗失败也置，不留 UNKNOWN/旧状态让首页按权限
            // 假报可用；重试成功或恢复入口会清掉重新判定。
            setWindowStatus(
                IslandLogic.WindowStatus.FAILED_NO_PERMISSION,
            )
            scheduleWindowRetry(context)
            false
        }
    }

    /**
     * 上滑/点岛没停下时的收起。forceCurrent（上滑）任何状态
     * 必收当前条：预览占屏时先清预览再收当前条/常驻，
     * 不让预览把卡死条挡在后面收不掉。点按预览只结束预览。
     */
    /**
     * 点岛回应用：通知/来电优先 contentIntent（打开通知指向的
     * 页面），无则启动对应应用；听歌打开播放器（sessionActivity
     * 优先）；预览/充电回 DustSkip 岛页（充电去向 boss 未定，
     * 先回岛页，可改无动作）。不停朗读。打开失败不卡岛，
     * 收起当前条；成功后通知条收起，常驻保留（上滑可收）。
     */
    private fun openShownApp(context: Context) {
        try {
            if (previewEvent != null) {
                endPreview(context)
                openOwnIslandPage(context)
                return
            }
            val shown = state.showing ?: run {
                // 点闲置形象/小胶囊回 DustSkip 岛页。
                if (idleMascotShowing) openOwnIslandPage(context)
                return
            }
            val opened = when {
                // 充电弹一下与充电常驻一样点按回岛页，
                // 不按普通通知去打开本应用包名了事。
                shown.kind == IslandLogic.Kind.CHARGING ||
                    shown.key == "charging-transient" ->
                    openOwnIslandPage(context)
                shown.kind == IslandLogic.Kind.MUSIC ->
                    sendPending(musicSessionActivity) ||
                        launchPackage(context, shown.packageName)
                else -> sendPending(contentIntents[shown.key]) ||
                    launchPackage(context, shown.packageName)
            }
            if (!opened) {
                ToastUtils.show(
                    Res.string.island_open_failed.getSync(),
                )
            }
            if (!opened || shown.kind == IslandLogic.Kind.CALL ||
                shown.kind == IslandLogic.Kind.NOTIFICATION
            ) {
                dismissShown(context)
            }
        } catch (e: Exception) {
            logSwallowed("openShownApp#empty1", e)
            dismissShown(context)
        }
    }

    private fun sendPending(intent: PendingIntent?): Boolean {
        if (intent == null) return false
        return try {
            intent.send()
            true
        } catch (e: Exception) {
            logSwallowed("sendPending#empty1", e)
            false
        }
    }

    private fun launchPackage(context: Context, packageName: String): Boolean {
        return try {
            val intent = context.packageManager
                .getLaunchIntentForPackage(packageName) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            logSwallowed("launchPackage#empty1", e)
            false
        }
    }

    private fun openOwnIslandPage(context: Context): Boolean {
        return try {
            val intent = Intent(
                Intent.ACTION_VIEW,
                android.net.Uri.parse("gkd://page/island"),
            ).setPackage(context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            logSwallowed("openOwnIslandPage#empty1", e)
            launchPackage(context, context.packageName)
        }
    }

    private fun dismissShown(context: Context, forceCurrent: Boolean = false) {
        try {
            // 预览上滑只关预览（boss 定版）：不连没露面的
            // 真实通知/来电一起收并抑制；预览最长几秒，
            // 关掉后真实条正常露面计时。
            if (previewEvent != null) {
                endPreview(context)
                return
            }
            if (state.showing == null) {
                // 上滑闲置形象：本轮收起，下一条通知或
                // 开关/形象设置变化恢复；窗口藏起不拆。
                if (idleMascotShowing) {
                    mascotDismissedThisRound = true
                    cancelAnimations()
                    clearIdleMascotLayout()
                    root?.visibility = View.GONE
                }
                return
            }
            cancelDismissTimer()
            val dismissedCurrentKey = state.current?.key
            val dismissedResidentKind = if (state.current == null) {
                state.showing?.kind
            } else {
                null
            }
            val next = if (state.current != null) state.dismissCurrent(now())
                else state.dismissResident()
            if (dismissedCurrentKey != null) {
                contentIntents.remove(dismissedCurrentKey)
            }
            if (dismissedResidentKind == IslandLogic.Kind.MUSIC) {
                musicSessionActivity = null
            }
            if (next == null) {
                if (!IslandPrefs.enabled(context)) teardownAll()
                else hide()
            } else {
                try {
                    render(context, expanded = expandedOf(next))
                } finally {
                    ensureCurrentTimer(context)
                }
            }
            pruneShownCallbacks()
            scheduleQueuePrune(context)
            scheduleWatchdog(context)
        } catch (e: Exception) {
            logSwallowed("dismissShown#empty1", e)
            hide()
        }
    }

    /** 取消宽度动画与淡入回调，文字透明度复位，防旧动画串到新内容。 */
    private fun cancelAnimations() {
        stopMascotAnimation()
        widthAnimator?.cancel()
        widthAnimator = null
        fadeRunnable?.let { handler.removeCallbacks(it) }
        fadeRunnable = null
        titleView?.animate()?.cancel()
        bodyView?.animate()?.cancel()
        titleView?.alpha = 1f
        bodyView?.alpha = 1f
        islandView?.alpha = 1f
    }

    private fun targetWidthPx(
        context: Context,
        expanded: Boolean,
    ): Int {
        val metrics = context.resources.displayMetrics
        val screenWidthDp = (metrics.widthPixels / metrics.density).toInt()
        val level = IslandPrefs.sizeLevel(context)
        val hasBubble = state.queuedCount > 0
        val widthDp = if (expanded) {
            IslandLogic.expandedWidthDp(
                screenWidthDp, level, hasBubble,
                IslandPrefs.widthAdjustDp(context),
            )
        } else {
            IslandLogic.residentWidthDp(
                screenWidthDp, level, hasBubble,
                IslandPrefs.widthAdjustDp(context),
            )
        }
        return dp(context, widthDp)
    }

    private fun renderSignature(
        context: Context,
        event: IslandLogic.Event,
        expanded: Boolean,
    ): String = listOf(
        event.key, event.kind.name, event.packageName, event.appLabel,
        event.title, event.body, event.willSpeak.toString(),
        expanded.toString(), IslandPrefs.sizeLevel(context).toString(),
        IslandPrefs.widthAdjustDp(context).toString(),
        // 省电/系统动画状态进签名：开关变化后同内容重画
        // 不走快路，声波该停停、该恢复恢复。
        powerSaveMode(context).toString(),
        animationsEnabled().toString(),
        // 真出声状态进签名：预测念但还没出声时声波静态，
        // 真念起来重画启动，不拿预测冒充在念。
        SpeakEngine.speakingState.value.toString(),
    ).joinToString("|")

    private fun updateIcon(context: Context, event: IslandLogic.Event) {
        try {
            val album = albumBitmap
            if (event.kind == IslandLogic.Kind.MUSIC && album != null) {
                iconView?.setImageBitmap(album)
            } else {
                iconView?.setImageDrawable(
                    context.packageManager.getApplicationIcon(event.packageName)
                )
            }
            iconView?.visibility = View.VISIBLE
        } catch (e: PackageManager.NameNotFoundException) {
            logSwallowed("updateIcon#empty1", e)
            iconView?.visibility = View.GONE
        }
    }

    /** 来电声波标记以覆盖表为准（逻辑层同 key 来电不更新内容）。 */
    private fun effectiveEvent(event: IslandLogic.Event): IslandLogic.Event {
        if (event.kind != IslandLogic.Kind.CALL) return event
        val override = callWillSpeakOverrides[event.key] ?: return event
        return if (override == event.willSpeak) event
        else event.copy(willSpeak = override)
    }

    private fun render(
        context: Context,
        expanded: Boolean,
        eventOverride: IslandLogic.Event? = null,
    ) {
        // 抑制进出先同步暂停/恢复：恢复时截止时刻平移，
        // 当前条剩余时长原样保留再画。
        syncSuppressionPause(context)
        // 窗口被系统摘掉后先对账再画，不拿旧常驻条假装还在。
        if (root != null && root?.isAttachedToWindow != true &&
            !windowPendingAttach(root)
        ) {
            root?.let { removeWindowBestEffort(it) }
            clearWindowRefs()
            if (canShow(context) && eventOverride == null) {
                permissionRevoked = false
                clearFailedWindowStatus()
                reconcileResidents(context)
                return
            }
        }
        // 真实内容来了形象让位：无条件清闲置布局（上滑收起/
        // 息屏/全屏抑制/hide 只置 false 的残留也一并清），
        // 强制整岛重画，不走签名快路把残留布局带进内容。
        val hadIdleLayout = idleMascotShowing ||
            (root?.paddingBottom ?: 0) != 0
        clearIdleMascotLayout()
        if (hadIdleLayout) lastRenderSignature = null
        val signatureEvent = (eventOverride ?: state.showing)
            ?.let { effectiveEvent(it) }
        if (signatureEvent != null && root?.visibility == View.VISIBLE &&
            root?.isAttachedToWindow == true &&
            lastRenderSignature == renderSignature(context, signatureEvent, expanded) &&
            !isSuppressed(context)
        ) {
            // 内容没变不整岛重画：只补图标（专辑图迟到）、调宽度与小泡。
            cancelAnimations()
            val ctx = appContext ?: context.applicationContext
            val chargingEvent = signatureEvent.kind == IslandLogic.Kind.CHARGING ||
                signatureEvent.key == "charging-transient"
            if (!chargingEvent) updateIcon(ctx, signatureEvent)
            val island = islandView ?: return
            val targetWidth = targetWidthPx(ctx, expanded)
            val startWidth = island.layoutParams?.width?.takeIf { it > 0 }
                ?: island.width
            if (startWidth > 0 && startWidth != targetWidth) {
                animateIslandWidth(
                    ctx, island, startWidth, targetWidth, 300,
                    ctx.resources.displayMetrics.widthPixels,
                )
            }
            displayGeneration++
            renderBubble()
            positionWindow(ctx, ctx.resources.displayMetrics.widthPixels)
            if (eventOverride == null) {
                fireShownCallbackIfVisible(context, signatureEvent.key)
            }
            return
        }
        cancelAnimations()
        // 锁屏/横屏/全屏统一在这里抑制：状态保留，恢复条件后由
        // 解锁/转屏/insets/复查触发重新 render。
        if (isSuppressed(context)) {
            waveView?.stop()
            // 全屏抑制时建隐藏窗收 insets（见 ensureSuppressionWindow），
            // 锁屏/横屏不建窗，恢复条件后由事件触发 render。
            ensureSuppressionWindow(context)
            root?.visibility = View.GONE
            if (fullscreenSuppressed) scheduleSuppressionRecheck(context)
            return
        }
        val event = effectiveEvent(
            eventOverride ?: state.showing ?: run { hide(); return },
        )
        if (!ensureWindow(context)) return
        val ctx = appContext ?: context.applicationContext
        val metrics = ctx.resources.displayMetrics
        val screenWidth = metrics.widthPixels

        // 图标：音乐用专辑图（取不到退应用图标），其余用应用图标。
        updateIcon(ctx, event)
        val chargingEvent = event.kind == IslandLogic.Kind.CHARGING ||
            event.key == "charging-transient"
        // 闲置形象藏过标题，真实内容回来恢复显示。
        titleView?.visibility = View.VISIBLE
        titleView?.text = when {
            // 充电一行显示「充电中 93%」，不占两行高度。
            chargingEvent -> listOf(event.title, event.body)
                .filter { it.isNotBlank() }.joinToString(" ")
            event.kind == IslandLogic.Kind.MUSIC -> event.title.ifBlank { event.appLabel }
            event.title.isNotBlank() -> event.title
            else -> event.appLabel
        }
        bodyView?.text = when {
            chargingEvent -> ""
            event.kind == IslandLogic.Kind.MUSIC -> event.body
            event.body.isNotBlank() -> event.body
            else -> event.appLabel
        }
        bodyView?.visibility =
            if (bodyView?.text.isNullOrBlank()) View.GONE else View.VISIBLE
        if (chargingEvent) {
            iconView?.visibility = View.GONE
            titleView?.setTextColor(Color.rgb(74, 222, 128))
        } else {
            titleView?.setTextColor(Color.WHITE)
        }
        // 静音/电池自绘图标居中显示，不用 emoji。
        val statusIcon = IslandLogic.statusIcon(
            chargingEvent, event.kind, event.willSpeak,
        )
        muteView?.mode = when (statusIcon) {
            IslandLogic.StatusIcon.BATTERY -> StatusIconView.Mode.BATTERY
            IslandLogic.StatusIcon.MUTE -> StatusIconView.Mode.MUTE
            IslandLogic.StatusIcon.NONE -> StatusIconView.Mode.NONE
        }
        muteView?.visibility =
            if (statusIcon == IslandLogic.StatusIcon.NONE) {
                View.GONE
            } else {
                View.VISIBLE
            }
        val speaking = event.willSpeak || event.kind == IslandLogic.Kind.MUSIC
        waveView?.visibility = if (speaking) View.VISIBLE else View.GONE
        // 声波动画认真出声：willSpeak 只是预测，排队等念/
        // 复查被拦时静态显示；听歌/试弹照常跳。省电/系统
        // 动画关时同样静态，关省电由广播补启动。
        val waveAnimate = IslandLogic.waveAnimationAllowed(
            willSpeak = event.willSpeak,
            isMusic = event.kind == IslandLogic.Kind.MUSIC,
            isPreview = eventOverride != null,
            actuallySpeaking = SpeakEngine.speakingState.value,
        )
        if (IslandLogic.shouldStartWave(
                waveAnimate, powerSaveMode(ctx), animationsEnabled(),
            )
        ) {
            waveView?.start()
        } else {
            waveView?.stop()
            if (waveAnimate && !powerSaveMode(ctx) &&
                !animationsEnabled()
            ) {
                // 只因系统动画关着没启动：打开后自恢复。
                scheduleAnimationRecovery()
            }
        }

        // 大小档位：大/超大宽高字号同比例放大（不超屏宽）。
        val scale = IslandLogic.sizeScale(IslandPrefs.sizeLevel(ctx))
        islandScale = scale
        fun sdp(value: Int): Int = (dp(ctx, value) * scale).toInt()
        islandView?.setPadding(sdp(14), sdp(5), sdp(14), sdp(5))
        (islandView?.background as? GradientDrawable)?.cornerRadius = sdp(28).toFloat()
        iconView?.layoutParams = LinearLayout.LayoutParams(
            sdp(24), sdp(24),
        ).apply { gravity = Gravity.CENTER_VERTICAL }
        titleView?.textSize = 14f * scale
        bodyView?.textSize = 12.5f * scale
        muteView?.layoutParams = LinearLayout.LayoutParams(
            sdp(24), sdp(24),
        ).apply { gravity = Gravity.CENTER_VERTICAL }
        waveView?.layoutParams = LinearLayout.LayoutParams(
            sdp(34), sdp(22),
        ).apply { gravity = Gravity.CENTER_VERTICAL }
        bubbleView?.layoutParams =
            FrameLayout.LayoutParams(sdp(30), sdp(30), Gravity.TOP or Gravity.END)
        bubbleView?.textSize = 12f * scale
        // 顶部预留恒定：内容态胶囊/小泡同样下移预留高度，
        // 与闲置形象态胶囊位置一致，不跳位。
        applyTopReserve(ctx)
        // 小泡独立占位：岛宽先扣掉小泡位，展开宽随档位、窄屏钳制，
        // 充电弹一下与常住同宽（expandedOf 已判）。
        val targetWidth = targetWidthPx(ctx, expanded)
        lastRenderSignature = renderSignature(ctx, event, expanded)
        val island = islandView ?: return
        // 内容晚浮现：先形状弹簧展开，内容延迟淡入。
        // 动画与淡入回调都保存，render/hide/destroy/抑制时统一取消。
        island.alpha = 1f
        val startWidth = if (island.width > 0) island.width else dp(ctx, 120)
        animateIslandWidth(ctx, island, startWidth, targetWidth, 420, screenWidth)
        if (animationsEnabled()) {
            titleView?.alpha = 0f
            bodyView?.alpha = 0f
            val fade = Runnable {
                titleView?.animate()?.alpha(1f)?.setDuration(180)?.start()
                bodyView?.animate()?.alpha(1f)?.setDuration(180)?.start()
            }
            fadeRunnable = fade
            handler.postDelayed(fade, 140)
        } else {
            // 系统动画关：内容直接可见，不等淡入回调。
            titleView?.alpha = 1f
            bodyView?.alpha = 1f
        }
        root?.visibility = View.VISIBLE
        displayGeneration++
        renderBubble()
        positionWindow(ctx, screenWidth)
        // 真露面这一刻才登记子通知真弹过。
        if (eventOverride == null) {
            fireShownCallbackIfVisible(context, event.key)
        }
    }

    private fun positionWindow(context: Context, screenWidth: Int) {
        val lp = params ?: return
        val islandWidth = islandView?.layoutParams?.width?.takeIf { it > 0 }
            ?: dp(context, 240)
        // 小泡位随大小档位缩放，窗口宽=岛宽+小泡位，小泡不压岛。
        val bubbleExtra = dp(
            context,
            IslandLogic.bubbleExtraDp(
                IslandPrefs.sizeLevel(context),
                state.queuedCount > 0,
            ),
        )
        // 闲置形象左右预留在 root padding 里：窗口加宽容纳，
        // 窗口左移一个左预留，胶囊中心位置不变；内容态
        // padding 为 0，公式退化为原样。
        val padLeft = root?.paddingLeft ?: 0
        val padRight = root?.paddingRight ?: 0
        lp.width = islandWidth + bubbleExtra + padLeft + padRight
        val center = cutoutCenterX(context, screenWidth) +
            dp(context, IslandPrefs.offsetXDp(context))
        lp.x = max(
            0,
            min(
                screenWidth - islandWidth - bubbleExtra - padLeft - padRight,
                center - islandWidth / 2 - padLeft,
            ),
        )
        // 顶部预留恒定参与定位（不分闲置/内容）：负偏移时
        // 窗口顶钳 0、胶囊落在预留高度，两种状态同位置，
        // 形象头不被屏幕顶裁掉。
        applyTopReserve(context)
        lp.y = IslandLogic.windowTopPx(
            dp(context, 6 + IslandPrefs.BASE_OFFSET_Y_DP + IslandPrefs.offsetYDp(context)),
            topReservePx,
        )
        // 挖孔避让：岛与摄像头横向重叠时，胶囊顶不高于
        // 摄像头底部+2dp，文字图标不被摄像头挡住
        // （居中/左侧挖孔同口径，用户上调偏移也不压）。
        val cutout = topCutoutRect(context)
        if (cutout != null) {
            val islandLeft = lp.x + padLeft
            val islandRight = islandLeft + islandWidth
            if (islandLeft < cutout.right && islandRight > cutout.left) {
                val minCapsuleTop = cutout.bottom + dp(context, 2)
                val capsuleTop = lp.y + topReservePx
                if (capsuleTop < minCapsuleTop) {
                    lp.y += minCapsuleTop - capsuleTop
                }
            }
        }
        try {
            windowManager?.updateViewLayout(root, lp)
        } catch (e: Exception) {
            logSwallowed("positionWindow#1", e)
        }
    }

    /**
     * 刷新小泡；resize 时连岛宽一起调（入队缩岛、队列空了放宽），
     * 内容没变走 render 的只调宽路径，不闪烁不重置计时。
     */
    private fun renderBubble(resize: Boolean = false) {
        val bubble = bubbleView
        if (bubble != null) {
            val count = state.queuedCount
            if (count > 0 && root?.visibility == View.VISIBLE) {
                bubble.text = "+$count"
                bubble.textSize = 12f * islandScale
                if (bubble.visibility != View.VISIBLE) {
                    // 先缩岛宽再显小泡：岛宽先落到扣掉小泡位后
                    // 的目标宽并定位窗口，小泡才出现，
                    // 不出现岛+小泡瞬时超宽被裁切的一帧。
                    val ctx = appContext
                    val island = islandView
                    if (ctx != null && island != null) {
                        val expanded = previewEvent != null ||
                            expandedOf(state.showing)
                        val targetWidth = targetWidthPx(ctx, expanded)
                        val currentWidth =
                            island.layoutParams?.width?.takeIf { it > 0 }
                                ?: island.width
                        if (currentWidth > targetWidth) {
                            widthAnimator?.cancel()
                            widthAnimator = null
                            island.layoutParams =
                                island.layoutParams.apply {
                                    width = targetWidth
                                }
                            island.requestLayout()
                        }
                        positionWindow(
                            ctx, ctx.resources.displayMetrics.widthPixels,
                        )
                    }
                }
                bubble.visibility = View.VISIBLE
            } else {
                // 先藏小泡，后面 resize 再放宽岛，不瞬时超宽。
                bubble.visibility = View.GONE
            }
            appContext?.let {
                positionWindow(it, it.resources.displayMetrics.widthPixels)
            }
        }
        if (resize && root?.visibility == View.VISIBLE) {
            val ctx = appContext ?: return
            val preview = previewEvent
            if (preview != null) {
                render(ctx, expanded = true, eventOverride = preview)
            } else if (state.showing != null) {
                render(ctx, expanded = expandedOf(state.showing))
            }
        }
    }


    /**
     * 形象/动画设置变化：恢复上滑收起标记；正显示真实内容时
     * 不抢画面（内容走了 hide 按新设置趴回来），闲着时立刻
     * 按新形象/动画重画，关形象立刻收窗。
     */
    fun onMascotSettingsChanged(context: Context) {
        handler.post {
            try {
                // 开关缓存即时同步：关动画下一帧就停，
                // 不等兜底实查读偏好。
                mascotAnimationEnabledCache =
                    IslandPrefs.mascotAnimation(context)
                mascotDismissedThisRound = false
                if (previewEvent != null || state.showing != null) {
                    // 内容显示中不抢画面，但顶部预留按新形象
                    // 同步：内容走了胶囊位置与新形象一致，
                    // 不留旧预留跳位。
                    applyTopReserve(context)
                    root?.let {
                        positionWindow(
                            context,
                            context.resources.displayMetrics.widthPixels,
                        )
                    }
                    return@post
                }
                if (idleMascotWanted(context)) {
                    renderIdleMascot(context)
                } else {
                    clearIdleMascotLayout()
                    root?.visibility = View.GONE
                }
            } catch (e: Exception) {
                logSwallowed("onMascotSettingsChanged#1", e)
            }
        }
    }

    /**
     * 调侃词变化：闲置形象正显示时只换黑框文字立刻上屏，
     * 不整幅重画、不重启呼吸动画；没显示时不做事，下次
     * renderIdleMascot 读新词。
     */
    fun onMascotQuipChanged(context: Context) {
        handler.post {
            try {
                if (!idleMascotShowing) return@post
                if (previewEvent != null || state.showing != null) {
                    return@post
                }
                val ctx = appContext ?: context.applicationContext
                titleView?.text = IslandLogic.mascotQuip(
                    displayedMascotKind,
                    IslandPrefs.customQuip(ctx),
                )
            } catch (e: Exception) {
                logSwallowed("onMascotQuipChanged#1", e)
            }
        }
    }

    /**
     * 闲置形象想不想显示（不含抑制判定）：岛开且有窗口权限、
     * 选了形象、无真实内容/预览、本轮未上滑收起。
     * 抑制（锁屏/横屏/全屏）在 renderIdleMascot 里判，
     * 全屏复查链靠这个 wanted 保持存活等抑制解除。
     */
    private fun idleMascotWanted(context: Context): Boolean =
        IslandLogic.shouldShowIdleMascot(
            islandEnabled = canShow(context),
            mascot = IslandPrefs.mascot(context),
            hasShowing = state.showing != null,
            hasPreview = previewEvent != null,
            suppressed = false,
            dismissedThisRound = mascotDismissedThisRound,
        )

    /** 停形象手动帧并复位位移/旋转/缩放，作废待附着启动。 */
    private fun stopMascotAnimation() {
        mascotAnimationGeneration++
        mascotFrameRunnable?.let { handler.removeCallbacks(it) }
        mascotFrameRunnable = null
        mascotView?.translationY = 0f
        mascotView?.translationX = 0f
        mascotView?.rotation = 0f
        mascotView?.scaleX = 1f
        mascotView?.scaleY = 1f
    }

    /** 系统动画时长比例（只记日志排查，不拦形象手动帧）。 */
    private fun animatorDurationScale(context: Context): Float = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    } catch (e: Exception) {
        Log.w(TAG, "read animator duration scale failed", e)
        -1f
    }

    /** 抑制实查（不触发建窗副作用）：全屏/锁屏/熄屏/横屏。 */
    private fun suppressedNow(context: Context): Boolean =
        fullscreenSuppressed || isLocked(context) ||
            isScreenOff(context) || isLandscape(context)

    /**
     * 启动常驻形象手动帧：约 30fps 按时间差算相位，
     * 系统动画比例关着也动。同一时间只一条循环（已有
     * 循环直接返回）。每帧只看本地状态（代次、开关
     * 缓存、抑制标志、窗口附着与可见、闲置显示），
     * 不做系统服务查询；熄屏/锁屏/省电/横屏/全屏/
     * 关岛/关开关靠广播与回调即时停帧并更新本地标志，
     * 恢复靠同一批回调重画重启。约 1 秒一次的兜底
     * 实查在同一条循环内计数触发（含悬浮窗权限），
     * 停帧即随循环一并取消，不出现第二条循环。
     */
    private fun startMascotFrameLoop(
        context: Context,
        mascot: ImageView,
        liftPx: Float,
        generation: Int,
    ) {
        if (mascotFrameRunnable != null) return
        if (mascotAnimationStartedAt == 0L) {
            mascotAnimationStartedAt = SystemClock.uptimeMillis()
        }
        val startedAt = mascotAnimationStartedAt
        var frameCount = 0
        lateinit var frame: Runnable
        frame = Runnable {
            try {
                if (mascotFrameRunnable !== frame) {
                    return@Runnable
                }
                frameCount++
                var reason = IslandLogic.mascotLocalBlockReason(
                    generationCurrent =
                        generation == mascotAnimationGeneration,
                    animationEnabledCache = mascotAnimationEnabledCache,
                    suppressedCache = mascotSuppressedCache,
                    attached = mascot.isAttachedToWindow &&
                        mascotView === mascot,
                    visible = mascot.visibility == View.VISIBLE,
                    idleShowing = idleMascotShowing,
                )
                if (reason == null &&
                    IslandLogic.mascotFallbackDue(frameCount)
                ) {
                    // 计数清零，长期常驻不溢出。
                    frameCount = 0
                    // 兜底实查（约 1 秒一次）：广播/回调
                    // 漏掉的关岛/撤权限/省电/抑制在这里
                    // 补停，并把本地标志对齐实查结果。
                    mascotAnimationEnabledCache =
                        IslandPrefs.mascotAnimation(context)
                    mascotSuppressedCache = suppressedNow(context)
                    reason = IslandLogic.mascotAnimationBlockReason(
                        islandEnabled = canShow(context),
                        animationEnabled = mascotAnimationEnabledCache,
                        powerSave = powerSaveMode(context),
                        suppressed = mascotSuppressedCache,
                        attached = mascot.isAttachedToWindow &&
                            mascotView === mascot,
                        visible = mascot.visibility == View.VISIBLE,
                        idleShowing = idleMascotShowing,
                    )
                }
                if (reason != null) {
                    Log.i(
                        TAG,
                        "mascot animation stopped: reason=" + reason +
                            " animatorScale=" +
                            animatorDurationScale(context),
                    )
                    stopMascotAnimation()
                    return@Runnable
                }
                val v = IslandLogic.mascotFramePhase(
                    SystemClock.uptimeMillis() - startedAt,
                )
                // A 呼吸浮动定版：上下 2.5dp、缩放 1.5%，
                // 无倾斜无左右，2.8 秒一圈。
                mascot.translationY = liftPx * v
                mascot.translationX = 0f
                mascot.rotation = 0f
                val sc = 1f + IslandLogic.MASCOT_SCALE_AMPLITUDE * v
                mascot.scaleX = sc
                mascot.scaleY = sc
                handler.postDelayed(
                    frame,
                    IslandLogic.MASCOT_FRAME_INTERVAL_MS,
                )
            } catch (e: Exception) {
                Log.w(TAG, "mascot frame failed", e)
                stopMascotAnimation()
                if (idleMascotShowing) scheduleAnimationRecovery()
            }
        }
        mascotFrameRunnable = frame
        handler.post(frame)
        Log.i(
            TAG,
            "mascot animation started: animatorScale=" +
                animatorDurationScale(context),
        )
    }

    /**
     * 清闲置布局：藏形象、岛身高度复位给真实内容。
     * 顶部预留不清：按所选形象恒定，内容态胶囊与闲置态
     * 同位置；上边距同步为预留高度而非 0。
     */
    private fun clearIdleMascotLayout() {
        stopMascotAnimation()
        idleMascotShowing = false
        displayedMascotKind = IslandLogic.MASCOT_OFF
        root?.setPadding(0, 0, 0, 0)
        mascotView?.visibility = View.GONE
        val island = islandView ?: return
        val lp = island.layoutParams as? FrameLayout.LayoutParams
            ?: return
        lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
        island.layoutParams = lp
        val ctx = appContext
        if (ctx != null) {
            applyTopReserve(ctx)
        } else {
            lp.topMargin = topReservePx
            island.layoutParams = lp
        }
    }

    /**
     * 形象图：与岛页缩略图共用同一份 Compose resources，
     * Android 打包路径为 assets/composeResources 下
     * （已按 test12 包内实际路径核对），解码后缓存一份。
     */
    private fun releaseMascotBitmap() {
        stopMascotAnimation()
        mascotView?.setImageBitmap(null)
        mascotBitmap?.let { if (!it.isRecycled) it.recycle() }
        pendingRecycleBitmaps.forEach {
            if (!it.isRecycled) it.recycle()
        }
        pendingRecycleBitmaps.clear()
        mascotBitmap = null
        mascotBitmapKind = IslandLogic.MASCOT_OFF
        mascotBitmapStamp = 0L
    }

    private fun mascotBitmapFor(context: Context, kind: Int): Bitmap? {
        // 自定义图先算文件戳：换过图（修改时间/大小变了）缓存
        // 作废重新解码；内置形象戳恒 0。
        val customFile = if (kind == IslandLogic.MASCOT_CUSTOM) {
            java.io.File(
                context.applicationContext.filesDir,
                "island_mascot_custom.img",
            )
        } else {
            null
        }
        val stamp = if (customFile != null && customFile.exists()) {
            customFile.lastModified() * 31 + customFile.length()
        } else {
            0L
        }
        // 解码失败不缓存，下次显示重试；成功才命中缓存。
        if (kind == mascotBitmapKind && mascotBitmap != null &&
            stamp == mascotBitmapStamp
        ) {
            return mascotBitmap
        }
        val name = when (kind) {
            IslandLogic.MASCOT_BOY -> "island_mascot_boy.webp"
            IslandLogic.MASCOT_WALLER_B -> "island_mascot_waller_b.webp"
            IslandLogic.MASCOT_CAT -> "island_mascot_cat.webp"
            IslandLogic.MASCOT_PEACH -> "island_mascot_peach.webp"
            IslandLogic.MASCOT_CUSTOM -> ""
            else -> return null
        }
        val decoded = try {
            if (kind == IslandLogic.MASCOT_CUSTOM) {
                // 自定义形象存本地文件；选图时已降采样，这里再
                // 按尺寸兜底降采样，旧版存的大图也不整图解码。
                val file = customFile
                if (file == null || !file.exists()) {
                    null
                } else {
                    val bounds = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (max(bounds.outWidth, bounds.outHeight) /
                        (sample * 2) >= 512
                    ) {
                        sample *= 2
                    }
                    BitmapFactory.decodeFile(
                        file.path,
                        BitmapFactory.Options().apply {
                            inSampleSize = sample
                        },
                    )
                }
            } else {
                context.applicationContext.assets.open(
                    "composeResources/li.gkd.app.resources/drawable/$name",
                ).use { BitmapFactory.decodeStream(it) }
            }
        } catch (e: Exception) {
            logSwallowed("mascotBitmapFor#empty1", e)
            null
        }
        val bitmap = decoded?.takeIf { it.width > 0 && it.height > 0 }
        if (bitmap == null) {
            decoded?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        val old = mascotBitmap
        mascotBitmap = bitmap
        mascotBitmapKind = kind
        mascotBitmapStamp = stamp
        // 旧图先不回收：mascotView 可能还引用它，提前返回
        // 路径会留已回收图；renderIdle 换上新图后再回收。
        // 多张旧图排队，连续切形象不漏回收任何一张。
        if (old != null && old !== bitmap &&
            pendingRecycleBitmaps.none { it === old }
        ) {
            pendingRecycleBitmaps.add(old)
        }
        return bitmap
    }

    /**
     * 闲置形象：小胶囊加形象趴在下沿偏右探头。窗口常驻只改可见性，
     * 不反复 add/remove 触发系统上层显示提醒；窗口只包住
     * 胶囊加形象，触摸不挡大面积。锁屏/横屏/全屏抑制时
     * 不显示，全屏靠复查链等抑制解除后趴回来。
     * 不排看门狗、不设计时，趴着不唤醒对账。
     */
    private fun renderIdleMascot(context: Context) {
        if (!idleMascotWanted(context)) {
            clearIdleMascotLayout()
            root?.visibility = View.GONE
            return
        }
        if (isSuppressed(context)) {
            cancelAnimations()
            waveView?.stop()
            clearIdleMascotLayout()
            ensureSuppressionWindow(context)
            root?.visibility = View.GONE
            if (fullscreenSuppressed) scheduleSuppressionRecheck(context)
            return
        }
        if (!ensureWindow(context)) return
        val ctx = appContext ?: context.applicationContext
        // 本地标志对齐本次实查：抑制已由 isSuppressed
        // 同步，开关缓存这里同步，帧循环每帧只看它们。
        mascotAnimationEnabledCache = IslandPrefs.mascotAnimation(ctx)
        mascotSuppressedCache = false
        val kind = IslandPrefs.mascot(ctx)
        val bitmap = mascotBitmapFor(ctx, kind)
        if (bitmap == null) {
            // 形象图解码失败不一直不显示：退避重试自恢复。
            clearIdleMascotLayout()
            root?.visibility = View.GONE
            scheduleWindowRetry(context)
            return
        }
        cancelAnimations()
        waveView?.stop()
        val scale = IslandLogic.sizeScale(IslandPrefs.sizeLevel(ctx))
        islandScale = scale
        fun sdp(value: Int): Int = (dp(ctx, value) * scale).toInt()
        val wallerB = kind == IslandLogic.MASCOT_WALLER_B
        // Waller B 放大突出、完整趴在胶囊上方（头在左避开
        // 正中摄像头，下半身不被胶囊切掉）；其余形象趴下沿。
        val mascotHeight = sdp(if (wallerB) 52 else 44)
        val mascotWidth = (mascotHeight * bitmap.width / bitmap.height)
            .coerceAtMost(sdp(if (wallerB) 140 else 124))
        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val islandWidth = max(
            sdp(if (wallerB) 176 else 132),
            mascotWidth + sdp(if (wallerB) 64 else 56),
        ).coerceAtMost(
            screenWidth - dp(ctx, 24) -
                2 * dp(
                    ctx,
                    IslandLogic.mascotSideReserveDp(
                        IslandPrefs.sizeLevel(ctx),
                    ),
                ),
        )
        // 胶囊上方预留：按所选形象恒定（与内容态同一份），
        // 形象底贴胶囊底，露出胶囊上方的部分靠窗口上移
        // 容纳，胶囊屏幕位置不变、负偏移头不裁。
        val topReserve = computeTopReservePx(ctx)
        topReservePx = topReserve
        // 底部预留呼吸位移+缩放，动画不裁切形象底部；
        // 左右同样预留摇摆/旋转/放大外扩，大图不被裁。
        // 窗口宽与位置在 positionWindow 里把左右预留算进去，
        // 胶囊屏幕位置不变。
        root?.clipToPadding = false
        root?.clipChildren = false
        val sideReserve = dp(
            ctx,
            IslandLogic.mascotSideReserveDp(IslandPrefs.sizeLevel(ctx)),
        )
        root?.setPadding(sideReserve, 0, sideReserve, sdp(22))
        val island = islandView ?: return
        iconView?.visibility = View.GONE
        // 黑框里写形象对应调侃词，闲时显示。
        titleView?.visibility = View.VISIBLE
        titleView?.text = IslandLogic.mascotQuip(
            kind,
            IslandPrefs.customQuip(ctx),
        )
        titleView?.textSize = 13f * scale
        bodyView?.visibility = View.GONE
        waveView?.visibility = View.GONE
        muteView?.visibility = View.GONE
        bubbleView?.visibility = View.GONE
        island.setPadding(sdp(14), sdp(5), sdp(14), sdp(5))
        (island.background as? GradientDrawable)?.cornerRadius =
            sdp(28).toFloat()
        island.layoutParams = FrameLayout.LayoutParams(
            islandWidth,
            sdp(34),
            Gravity.TOP or Gravity.START,
        ).apply { topMargin = topReserve }
        val mascot = mascotView ?: return
        mascot.setImageBitmap(bitmap)
        displayedMascotKind = kind
        // 换上新图后回收队列里全部旧图，一张不漏。
        pendingRecycleBitmaps.forEach {
            if (it !== bitmap && !it.isRecycled) it.recycle()
        }
        pendingRecycleBitmaps.clear()
        mascot.layoutParams = FrameLayout.LayoutParams(
            mascotWidth,
            mascotHeight,
            if (wallerB) {
                Gravity.TOP or Gravity.START
            } else {
                Gravity.TOP or Gravity.END
            },
        ).apply {
            if (wallerB) {
                // 完整趴胶囊上方偏左：头在左远离摄像头，
                // 身体完整显示不被胶囊切，下沿与胶囊重叠。
                topMargin = topReserve + sdp(34) - mascotHeight + sdp(4)
                leftMargin = sdp(10)
            } else {
                // 其余形象趴胶囊下沿偏右探头，避开摄像头。
                topMargin = sdp(34) - sdp(12)
                rightMargin = sdp(18)
            }
        }
        mascot.visibility = View.VISIBLE
        idleMascotShowing = true
        lastRenderSignature = null
        root?.visibility = View.VISIBLE
        displayGeneration++
        positionWindow(ctx, screenWidth)
        if (IslandLogic.shouldStartMascotAnimation(
                IslandPrefs.mascotAnimation(ctx),
                powerSaveMode(ctx),
            )
        ) {
            // 手动帧启动推迟到窗口附着后：ensureWindow 刚
            // addView 时 isAttachedToWindow 还可能为 false。
            // View.post 未附着时排队、附着后才执行；执行前
            // 按代次与全部条件复核，期间停动画/重画/关开关
            // /省电/抑制都不启动。系统动画比例不拦手动帧。
            val liftPx = IslandLogic.MASCOT_LIFT_DP *
                ctx.resources.displayMetrics.density * scale
            val generation = ++mascotAnimationGeneration
            mascot.post {
                try {
                    if (generation != mascotAnimationGeneration) {
                        return@post
                    }
                    val reason = IslandLogic.mascotAnimationBlockReason(
                        islandEnabled = canShow(ctx),
                        animationEnabled = IslandPrefs.mascotAnimation(ctx),
                        powerSave = powerSaveMode(ctx),
                        suppressed = suppressedNow(ctx),
                        attached = mascot.isAttachedToWindow &&
                            mascotView === mascot,
                        visible = mascot.visibility == View.VISIBLE,
                        idleShowing = idleMascotShowing,
                    )
                    if (reason != null) {
                        Log.i(
                            TAG,
                            "mascot animation not started: reason=" +
                                reason + " animatorScale=" +
                                animatorDurationScale(ctx),
                        )
                        if (idleMascotShowing &&
                            mascotFrameRunnable == null &&
                            reason == "window-not-attached"
                        ) {
                            scheduleAnimationRecovery()
                        }
                        return@post
                    }
                    startMascotFrameLoop(ctx, mascot, liftPx, generation)
                } catch (e: Exception) {
                    Log.w(TAG, "mascot animation start failed", e)
                    scheduleAnimationRecovery()
                }
            }
            // 兜底巡检：post 被重画作废/没执行时 2 秒后
            // 复查，动画没起来就重画补启动，不永久静止；
            // 已起来时巡检直接放行不打扰。
            scheduleAnimationRecovery()
        } else {
            // 没启动记清原因：开关关/省电，日志可查。
            Log.i(
                TAG,
                "mascot animation not started: reason=" +
                    IslandLogic.mascotAnimationBlockReason(
                        islandEnabled = canShow(ctx),
                        animationEnabled = IslandPrefs.mascotAnimation(ctx),
                        powerSave = powerSaveMode(ctx),
                        suppressed = suppressedNow(ctx),
                        attached = mascot.isAttachedToWindow,
                        visible = mascot.visibility == View.VISIBLE,
                        idleShowing = idleMascotShowing,
                    ) + " animatorScale=" + animatorDurationScale(ctx),
            )
        }
        // 闲置形象排慢档看门狗链：窗口被系统摘掉
        // （detached）后靠对账重画回来，不等下一条通知。
        scheduleWatchdog(ctx)
    }

    /**
     * 收起只隐藏不删窗口：窗口反复 add/remove 会触发系统
     * 「正在其他应用的上层显示」提醒每次都弹。窗口常驻，
     * 显示/收起只改可见性；只有岛被关掉才真正移除。
     * hide 不取消 dismissRunnable（计时照常推进队列），
     * 只取消宽度动画与淡入回调并复位透明度。
     * 异步执行前复查显示代次：调用后又画过新岛则作废，
     * 不藏新岛。
     */
    fun hide() {
        val generation = displayGeneration
        handler.post {
            try {
                val ctx = appContext
                val preview = previewEvent
                val showing = state.showing
                if (ctx != null && (preview != null || showing != null)) {
                    // 还有内容该显示时 hide 不藏岛，改为重画：
                    // 异常路径的 hide 若把新条藏掉，要等下一条
                    // 事件才恢复；代次已变（画过新岛）同样重画
                    // 当前内容确认可见，签名相同只调宽不闪烁。
                    // 抑制状态 render 内部判定藏画面。
                    if (preview != null) {
                        render(ctx, expanded = true, eventOverride = preview)
                    } else if (showing != null) {
                        render(ctx, expanded = expandedOf(showing))
                    }
                    ensureCurrentTimer(ctx)
                    return@post
                }
                if (generation != displayGeneration) return@post
                if (ctx != null && idleMascotWanted(ctx)) {
                    // 没内容了形象趴回来（抑制判定在 renderIdle 内）。
                    renderIdleMascot(ctx)
                    return@post
                }
                cancelAnimations()
                waveView?.stop()
                clearIdleMascotLayout()
                root?.visibility = View.GONE
                orphanWindows.forEach {
                    try { it.visibility = View.GONE } catch (e: Exception) {
                        logSwallowed("hide#1", e)
                    }
                }
                retryOrphanRemoval()
            } catch (e: Exception) {
                logSwallowed("hide#empty1", e)
                // render 持续抛异常时旧视图藏不掉会永驻：
                // 异常兜底与正常 hide 同一套清理（动画/声波/
                // 闲置布局/签名），不留形象布局残留挤下一条
                // 内容；藏窗放最后单独兜，清理再抛也藏得掉。
                try {
                    cancelAnimations()
                    waveView?.stop()
                    clearIdleMascotLayout()
                    lastRenderSignature = null
                } catch (e2: Exception) {
                    logSwallowed("hide#2", e2)
                }
                try {
                    root?.visibility = View.GONE
                } catch (e2: Exception) {
                    logSwallowed("hide#3", e2)
                }
            }
        }
    }

    private fun clearWindowRefs() {
        cancelAnimations()
        waveView?.stop()
        root = null
        islandView = null
        bubbleView = null
        iconView = null
        titleView = null
        bodyView = null
        waveView = null
        muteView = null
        mascotView = null
        idleMascotShowing = false
        displayedMascotKind = IslandLogic.MASCOT_OFF
        topReservePx = 0
        params = null
        lastRenderSignature = null
        currentWindowType = null
        windowAddedAt = 0L
    }

    /**
     * 尽力移除一个窗口 View：先藏，再依次试当前 WindowManager、
     * 应用上下文、无障碍服务的 removeView/removeViewImmediate。
     * 全失败则记入孤儿表后续重试，绝不留可见孤儿。
     */
    private fun removeWindowBestEffort(view: View): Boolean {
        try {
            view.visibility = View.GONE
        } catch (e: Exception) {
            logSwallowed("removeWindowBestEffort#1", e)
        }
        if (!view.isAttachedToWindow) {
            orphanWindows.remove(view)
            return true
        }
        val managers = mutableListOf<WindowManager?>()
        managers.add(windowManager)
        try {
            managers.add(
                appContext?.getSystemService(Context.WINDOW_SERVICE)
                    as? WindowManager,
            )
        } catch (e: Exception) {
            logSwallowed("removeWindowBestEffort#2", e)
        }
        try {
            managers.add(
                A11yService.instance
                    ?.getSystemService(Context.WINDOW_SERVICE)
                    as? WindowManager,
            )
        } catch (e: Exception) {
            logSwallowed("removeWindowBestEffort#3", e)
        }
        for (wm in managers.distinct()) {
            if (wm == null) continue
            try {
                wm.removeView(view)
                orphanWindows.remove(view)
                return true
            } catch (e: Exception) {
                logSwallowed("removeWindowBestEffort#4", e)
            }
            try {
                wm.removeViewImmediate(view)
                orphanWindows.remove(view)
                return true
            } catch (e: Exception) {
                logSwallowed("removeWindowBestEffort#5", e)
            }
            if (!view.isAttachedToWindow) {
                orphanWindows.remove(view)
                return true
            }
        }
        if (view !in orphanWindows) orphanWindows.add(view)
        return false
    }

    /** 重试移除之前失败的孤儿窗口（建窗/拆窗时顺带）。 */
    private fun retryOrphanRemoval() {
        if (orphanWindows.isEmpty()) return
        for (view in orphanWindows.toList()) {
            if (view === root) continue
            removeWindowBestEffort(view)
        }
    }

    /**
     * 只拆窗：取消动画/抑制复查并移除窗口，但不取消当前条计时、
     * 预览计时与排队 TTL 计时——切层重建后计时按原截止时刻走，
     * 预览按剩余时长走。
     */
    private fun destroyWindowOnly() {
        try {
            cancelAnimations()
            cancelSuppressionRecheck()
            // 切层不重置全屏抑制：重置后新窗口 insets 因
            // 没见过状态栏可见再也判不出全屏，岛会盖在
            // 全屏视频上。抑制状态跨窗口保留，render 时
            // 状态栏回来自动解除并排复查。
            waveView?.stop()
            root?.let { removeWindowBestEffort(it) }
        } catch (e: Exception) {
            logSwallowed("destroyWindowOnly#1", e)
        }
        clearWindowRefs()
        retryOrphanRemoval()
    }

    /**
     * 全拆：拆窗并取消全部计时（当前条/预览/排队/来电对账），
     * 岛关闭、权限撤销、预览在岛关着时结束走这一档。
     */
    private fun teardownAll() {
        try {
            cancelDismissTimer()
            cancelPreview()
            cancelQueuePrune()
            cancelCallReconcile()
            cancelWatchdog()
            cancelWindowRetry()
            seedRetryRunnable?.let { handler.removeCallbacks(it) }
            seedRetryRunnable = null
            seedRetryAttempt = 0
            musicTransientSince = 0L
            if (windowStatusValue.value !=
                IslandLogic.WindowStatus.FAILED_NO_PERMISSION
            ) {
                setWindowStatus(IslandLogic.WindowStatus.UNKNOWN)
            }
            cancelSuppressionRecheck()
            contentIntents.clear()
            dropAllPendingShown()
            musicSessionActivity = null
            releaseMascotBitmap()
        } catch (e: Exception) {
            logSwallowed("teardownAll#1", e)
        }
        destroyWindowOnly()
    }

    private fun unregisterMediaCallback() {
        try {
            mediaCallback?.let { mediaController?.unregisterCallback(it) }
        } catch (e: Exception) {
            logSwallowed("unregisterMediaCallback#1", e)
        }
        mediaController = null
        mediaCallback = null
    }

    /**
     * 媒体回调：播放/切歌/元数据立刻刷新；缓冲等过渡状态不清
     * 手动抑制不复活常驻；真暂停/停止清常驻并对账其他会话；
     * 播放器被杀（会话销毁）清残留并对账。
     */
    private fun registerMediaCallback(context: Context, controller: MediaController) {
        if (mediaController?.sessionToken == controller.sessionToken &&
            mediaCallback != null
        ) {
            mediaController = controller
            return
        }
        unregisterMediaCallback()
        val token = controller.sessionToken
        lateinit var cb: MediaController.Callback
        // 回调 token 校验：旧会话回调迟到时 mediaCallback 已换人，
        // 一律作废，不覆盖新会话、不注销新回调、不清新常驻。
        fun isCurrentCallback(): Boolean =
            mediaCallback === cb && mediaController?.sessionToken == token
        fun clearOwnMusic() {
            // 按会话清：同包名多会话时旧会话暂停/销毁，
            // 不清新会话正在显示的音乐常驻。
            val owner = this@IslandController.musicSessionToken
            if (this@IslandController.state.music?.packageName ==
                controller.packageName &&
                (owner == null || owner == controller.sessionToken)
            ) {
                albumBitmap = null
                this@IslandController.musicSessionToken = null
                this@IslandController.musicSessionActivity = null
                this@IslandController.state.clearMusic()
            }
        }
        fun reconcileOtherSessions() {
            if (pullMediaSessions(context)) return
            // provider 不可用时拿最近名单对账选其他在播会话。
            val others = lastKnownMediaControllers
                .filter { it.sessionToken != token }
            if (others.isNotEmpty()) {
                processMediaSessions(context, others)
            } else if (previewEvent == null) {
                val showing = this@IslandController.state.showing
                if (showing == null) hide()
                else render(context, expanded = expandedOf(showing))
            }
        }
        cb = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                handler.post {
                    if (!isCurrentCallback()) return@post
                    try {
                        if (!canShow(context)) {
                            this@IslandController.state
                                .clearMusicEventKeepSuppression()
                            this@IslandController.musicSessionActivity = null
                            albumBitmap = null
                            checkPermissionAtEntry(context)
                            return@post
                        }
                        val playback = state?.state ?: PlaybackState.STATE_NONE
                        when {
                            playback == PlaybackState.STATE_PLAYING -> {
                                // 多会话时按名单选在播，不被单个回调抢。
                                if (!pullMediaSessions(context)) {
                                    refreshMusic(context, controller)
                                }
                            }
                            IslandLogic.isTransientPlaybackState(playback) -> {
                                // 缓冲/切歌：保持常驻与手动抑制，
                                // 只补专辑图（refreshMusic 内部判定）。
                                refreshMusic(context, controller)
                            }
                            else -> {
                                clearOwnMusic()
                                reconcileOtherSessions()
                            }
                        }
                    } catch (e: Exception) {
                        logSwallowed("onPlaybackStateChanged#1", e)
                    }
                }
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                handler.post {
                    if (!isCurrentCallback()) return@post
                    try {
                        if (!canShow(context)) {
                            checkPermissionAtEntry(context)
                            return@post
                        }
                        refreshMusic(context, controller)
                    } catch (e: Exception) {
                        logSwallowed("onMetadataChanged#1", e)
                    }
                }
            }

            override fun onSessionDestroyed() {
                handler.post {
                    if (!isCurrentCallback()) return@post
                    try {
                        // 播放器被杀：清残留常驻，再对账其他会话。
                        unregisterMediaCallback()
                        lastKnownMediaControllers =
                            lastKnownMediaControllers
                                .filter { it.sessionToken != token }
                        clearOwnMusic()
                        if (!canShow(context)) {
                            checkPermissionAtEntry(context)
                            return@post
                        }
                        reconcileOtherSessions()
                    } catch (e: Exception) {
                        logSwallowed("onSessionDestroyed#1", e)
                    }
                }
            }
        }
        try {
            controller.registerCallback(cb, handler)
            mediaController = controller
            mediaCallback = cb
        } catch (e: Exception) {
            logSwallowed("onSessionDestroyed#2", e)
        }
    }

    /**
     * 静音/电池状态图标自绘：不用 emoji 文本，字体缺字
     * 不乱码、基线不偏顶，固定尺寸在卡片里垂直居中。
     */
    class StatusIconView(context: Context) : View(context) {
        enum class Mode { NONE, MUTE, BATTERY }

        var mode: Mode = Mode.NONE
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            when (mode) {
                Mode.NONE -> Unit
                Mode.MUTE -> drawMute(canvas, w, h)
                Mode.BATTERY -> drawBattery(canvas, w, h)
            }
        }

        private fun drawMute(canvas: Canvas, w: Float, h: Float) {
            // 喇叭：小方块加喇叭口，右下斜线表示静音。
            paint.color = Color.argb(220, 210, 220, 235)
            paint.style = Paint.Style.FILL
            val speaker = Path().apply {
                moveTo(w * 0.12f, h * 0.40f)
                lineTo(w * 0.30f, h * 0.40f)
                lineTo(w * 0.52f, h * 0.22f)
                lineTo(w * 0.52f, h * 0.78f)
                lineTo(w * 0.30f, h * 0.60f)
                lineTo(w * 0.12f, h * 0.60f)
                close()
            }
            canvas.drawPath(speaker, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w * 0.09f
            paint.color = Color.rgb(248, 113, 113)
            canvas.drawLine(w * 0.62f, h * 0.36f, w * 0.88f, h * 0.64f, paint)
            canvas.drawLine(w * 0.88f, h * 0.36f, w * 0.62f, h * 0.64f, paint)
        }

        private fun drawBattery(canvas: Canvas, w: Float, h: Float) {
            // 电池：外框加电量填充加正极头，绿色。
            val green = Color.rgb(74, 222, 128)
            paint.color = green
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w * 0.08f
            val body = RectF(w * 0.08f, h * 0.30f, w * 0.80f, h * 0.70f)
            canvas.drawRoundRect(body, w * 0.10f, w * 0.10f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRect(
                RectF(w * 0.84f, h * 0.42f, w * 0.92f, h * 0.58f),
                paint,
            )
            canvas.drawRoundRect(
                RectF(w * 0.16f, h * 0.38f, w * 0.62f, h * 0.62f),
                w * 0.06f, w * 0.06f, paint,
            )
        }
    }

    /** 蓝紫声波：5 根柱子正弦跳动。 */
    class WaveView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(96, 165, 250)
            strokeCap = Paint.Cap.ROUND
        }
        private var animator: ValueAnimator? = null
        private var phase = 0f
        private var lastInvalidateAt = 0L

        fun isRunning(): Boolean = animator?.isRunning == true

        fun start() {
            if (animator?.isRunning == true) return
            // 系统动画关着不启动无限动画空转，静态显示。
            if (!ValueAnimator.areAnimatorsEnabled()) return
            val waveAnim =
                ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat())
            animator = waveAnim
            waveAnim.duration = 900
            waveAnim.repeatCount = ValueAnimator.INFINITE
            waveAnim.addUpdateListener {
                if (animator !== waveAnim ||
                    !ValueAnimator.areAnimatorsEnabled()
                ) {
                    val animationsOff =
                        !ValueAnimator.areAnimatorsEnabled()
                    it.cancel()
                    if (animator === waveAnim) animator = null
                    if (animationsOff &&
                        visibility == View.VISIBLE
                    ) {
                        scheduleAnimationRecovery()
                    }
                    return@addUpdateListener
                }
                phase = it.animatedValue as Float
                // 声波降频重绘约 15fps：柱子跳动看不出差别，
                // 长通话/听歌常驻不每帧 invalidate 耗电。
                val t = SystemClock.uptimeMillis()
                if (t - lastInvalidateAt >= 66L) {
                    lastInvalidateAt = t
                    invalidate()
                }
            }
            waveAnim.start()
        }

        fun stop() {
            animator?.cancel()
            animator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bars = 5
            val w = width.toFloat()
            val h = height.toFloat()
            paint.strokeWidth = w / 9f
            for (i in 0 until bars) {
                val x = w * (i + 0.5f) / bars
                val amp = 0.35f + 0.65f * kotlin.math.abs(sin(phase + i * 0.9f))
                val half = h / 2f * amp
                canvas.drawLine(x, h / 2f - half, x, h / 2f + half, paint)
            }
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }
    }
}
