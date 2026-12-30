package com.dustan.skipread.island

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
import com.dustan.skipread.speak.SpeakEngine
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
    private var muteView: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var appContext: Context? = null
    private var dismissRunnable: Runnable? = null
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
    private var previewDismissRunnable: Runnable? = null

    private const val SHOW_MS = 4500L
    private const val CALL_SHOW_MS = 8000L
    private const val ALBUM_MAX_PX = 96

    /** 通知监听连上时叫醒：提前注册充电/屏幕接收器，插电不用等下一条通知。 */
    fun ensureStarted(context: Context) {
        try {
            if (canShow(context)) ensureReceivers(context)
        } catch (e: Exception) {
        }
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
                if (!canShow(context)) return@post
                forcePlugTransition = true
                ensureReceivers(context)
                refreshBattery(context, plugTransition = true)
            } catch (e: Exception) {
            }
        }
    }

    fun onPowerDisconnected(context: Context) {
        handler.post {
            try {
                // 拔电先清插电标记，岛关着也要清，免得下次插电被旧标记吞掉。
                forcePlugTransition = false
                wasPlugged = false
                chargingPopGate.onUnplugged()
                if (!canShow(context)) return@post
                ensureReceivers(context)
                refreshBattery(context, plugTransition = false)
            } catch (e: Exception) {
            }
        }
    }

    fun canShow(context: Context): Boolean =
        IslandPrefs.enabled(context) && Settings.canDrawOverlays(context)

    /** SpeakService 转发：每条通知都来，过滤在 IslandLogic。入口先 canShow。 */
    fun onNotification(context: Context, sbn: StatusBarNotification, willSpeak: Boolean) {
        try {
            if (!canShow(context)) return
            ensureReceivers(context)
            val n = sbn.notification ?: return
            val extras = n.extras ?: return
            val title = extras.getCharSequence("android.title")?.toString().orEmpty()
            val body = (extras.getCharSequence("android.bigText")
                ?: extras.getCharSequence("android.text"))?.toString().orEmpty()
            if (IslandLogic.isSystemOverlayReminder(sbn.packageName, title, body)) return
            val isCall = n.category == "call"
            val show = IslandLogic.shouldShow(
                isOngoing = sbn.isOngoing,
                isGroupSummary = (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0,
                hasProgress = extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX, 0) > 0,
                category = n.category,
                isOwnPackage = sbn.packageName == context.packageName,
                hasContent = title.isNotBlank() || body.isNotBlank(),
            )
            if (!show) return
            val label = try {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (e: Exception) {
                sbn.packageName
            }
            val event = IslandLogic.Event(
                key = sbn.key ?: "${sbn.packageName}:${sbn.id}",
                packageName = sbn.packageName,
                appLabel = label,
                title = title,
                body = body,
                willSpeak = willSpeak,
                kind = if (isCall) IslandLogic.Kind.CALL else IslandLogic.Kind.NOTIFICATION,
                at = System.currentTimeMillis(),
            )
            handler.post {
                try {
                    when (state.offer(event)) {
                        IslandLogic.OfferResult.IMMEDIATE -> {
                            cancelPreview()
                            render(context, expanded = true)
                            scheduleDismiss(context, event)
                        }
                        // 排队只刷新小泡，绝不设计时；顶上来时才计时。
                        IslandLogic.OfferResult.QUEUED -> renderBubble()
                        IslandLogic.OfferResult.UNCHANGED -> Unit
                    }
                } catch (e: Exception) {
                    hide()
                }
            }
        } catch (e: Exception) {
            // 岛出错只收岛
        }
    }

    /** SpeakService 转发通知移除：按 key 删岛。入口先 canShow。 */
    fun onNotificationRemoved(context: Context, key: String) {
        try {
            if (!canShow(context)) return
            handler.post {
                try {
                    when (state.removeByKey(key)) {
                        IslandLogic.RemoveResult.CURRENT -> {
                            // 当前条被划掉：取消它的计时，下一条顶上重新计时。
                            dismissRunnable?.let { handler.removeCallbacks(it) }
                            dismissRunnable = null
                            if (previewEvent != null) {
                                // 预览占着屏幕，真实下一条等预览结束再显示计时。
                                renderBubble()
                            } else {
                                showShowing(context)
                            }
                        }
                        IslandLogic.RemoveResult.QUEUED -> renderBubble()
                        IslandLogic.RemoveResult.NONE -> Unit
                    }
                } catch (e: Exception) {
                    hide()
                }
            }
        } catch (e: Exception) {
        }
    }

    /** 显示 state.showing 并按类型设计时；没有就收起。 */
    private fun showShowing(context: Context) {
        val next = state.showing
        if (next == null) {
            hide()
            return
        }
        val expanded = next.kind == IslandLogic.Kind.NOTIFICATION ||
            next.kind == IslandLogic.Kind.CALL
        render(context, expanded = expanded)
        if (expanded) scheduleDismiss(context, next)
    }

    /** SpeakService 转发活跃媒体会话：听歌常驻。入口先 canShow。 */
    fun onMediaSessions(context: Context, controllers: List<MediaController>) {
        try {
            if (!canShow(context)) return
            ensureReceivers(context)
            val playing = controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            handler.post {
                try {
                    if (playing == null) {
                        albumBitmap = null
                        state.clearMusic()
                        if (previewEvent == null) {
                            if (state.showing == null) hide()
                            else render(context, expanded = state.current != null)
                        }
                        return@post
                    }
                    registerMediaCallback(context, playing)
                    refreshMusic(context, playing)
                } catch (e: Exception) {
                    hide()
                }
            }
        } catch (e: Exception) {
        }
    }

    /**
     * 按媒体控制器当前元数据刷新听歌常驻。key 带歌名+歌手+mediaId，
     * 同 key 同内容不重画；专辑图降采样到约 96px 再存。
     */
    private fun refreshMusic(context: Context, controller: MediaController) {
        if (!canShow(context)) return
        if (controller.playbackState?.state != PlaybackState.STATE_PLAYING) return
        val meta = controller.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val mediaId = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
        val event = IslandLogic.Event(
            key = "music:${controller.packageName}:$title:$artist:$mediaId",
            packageName = controller.packageName,
            appLabel = artist,
            title = title,
            body = artist,
            willSpeak = false,
            kind = IslandLogic.Kind.MUSIC,
            at = System.currentTimeMillis(),
        )
        val rawAlbum = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        when (state.offer(event)) {
            IslandLogic.OfferResult.IMMEDIATE -> {
                albumBitmap = downsampleAlbum(rawAlbum)
                if (previewEvent == null) render(context, expanded = false)
            }
            IslandLogic.OfferResult.QUEUED -> {
                // 通知盖着音乐时只更新底态，不抢画面。
                albumBitmap = downsampleAlbum(rawAlbum)
            }
            IslandLogic.OfferResult.UNCHANGED -> {
                // 内容没变不重画；只有专辑图后到（之前没有）才补一次。
                if (albumBitmap == null && rawAlbum != null &&
                    state.showing?.kind == IslandLogic.Kind.MUSIC &&
                    previewEvent == null
                ) {
                    albumBitmap = downsampleAlbum(rawAlbum)
                    render(context, expanded = false)
                }
            }
        }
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
            bitmap
        }
    }

    /**
     * 试弹预览：与真实队列隔离，不进 State；正显示真实内容或
     * 已在试弹时返回 false 让界面给提示，不抢画面。
     * 开关关着也能试位置（需悬浮窗权限），试完销毁窗口。
     */
    fun preview(context: Context, title: String, body: String): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (isLocked(context) || isLandscape(context) || isScreenOff(context)) return false
        if (state.showing != null || previewEvent != null) return false
        val event = IslandLogic.Event(
            key = "preview",
            packageName = context.packageName,
            appLabel = title,
            title = title,
            body = body,
            willSpeak = true,
            kind = IslandLogic.Kind.NOTIFICATION,
            at = System.currentTimeMillis(),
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
                render(context, expanded = true, eventOverride = event)
                previewDismissRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable { endPreview(context) }
                previewDismissRunnable = r
                handler.postDelayed(r, SHOW_MS)
            } catch (e: Exception) {
                previewEvent = null
                hide()
            }
        }
        return true
    }

    private fun cancelPreview() {
        previewDismissRunnable?.let { handler.removeCallbacks(it) }
        previewDismissRunnable = null
        previewEvent = null
    }

    /** 试弹结束：清预览；有真实内容接着显示；岛关着就销毁窗口。 */
    private fun endPreview(context: Context) {
        try {
            cancelPreview()
            if (state.showing != null) {
                showShowing(context)
            } else if (!IslandPrefs.enabled(context)) {
                destroyWindow()
            } else {
                hide()
            }
        } catch (e: Exception) {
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
                    render(context, expanded = state.current != null)
                }
            } catch (e: Exception) {
            }
        }
    }

    fun onEnabledChanged(context: Context) {
        handler.post {
            try {
                // 开关变化先重置全屏抑制判定，旧状态不带到新一轮。
                fullscreenSuppressed = false
                seenStatusBarVisible = false
                if (!canShow(context)) {
                    state.clearAll()
                    cancelPreview()
                    wasPlugged = false
                    forcePlugTransition = false
                    chargingPopGate.onUnplugged()
                    albumBitmap = null
                    unregisterReceivers()
                    unregisterMediaCallback()
                    destroyWindow()
                } else {
                    ensureReceivers(context)
                }
            } catch (e: Exception) {
                hide()
            }
        }
    }

    /** 充电常住开关变化：开着且正充电立刻常住；关了收起常住（下次插电弹一下）。 */
    fun onChargingResidentChanged(context: Context) {
        handler.post {
            try {
                if (!canShow(context)) return@post
                ensureReceivers(context)
                if (!IslandPrefs.chargingResident(context)) {
                    val wasShowing = state.showing?.kind == IslandLogic.Kind.CHARGING
                    state.clearCharging()
                    if (wasShowing && previewEvent == null) {
                        if (state.showing == null) hide()
                        else render(context, expanded = state.current != null)
                    }
                } else {
                    refreshBattery(context, plugTransition = false)
                }
            } catch (e: Exception) {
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
        }
        batteryReceiver = null
        try {
            screenReceiver?.let { ctx?.unregisterReceiver(it) }
        } catch (e: Exception) {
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
            if (sticky != null) handler.post { onBatteryIntent(ctx, sticky, initial = true) }
        } catch (e: Exception) {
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
                            if (!canShow(c)) return@post
                            when (intent.action) {
                                Intent.ACTION_SCREEN_OFF -> {
                                    cancelAnimations()
                                    waveView?.stop()
                                    root?.visibility = View.GONE
                                }
                                Intent.ACTION_USER_PRESENT,
                                Intent.ACTION_SCREEN_ON,
                                Intent.ACTION_CONFIGURATION_CHANGED,
                                -> {
                                    val preview = previewEvent
                                    if (preview != null) {
                                        render(c, expanded = true, eventOverride = preview)
                                    } else if (state.showing != null) {
                                        render(c, expanded = state.current != null)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            }
            ctx.registerReceiver(receiver, filter)
            screenReceiver = receiver
        } catch (e: Exception) {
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
        }
    }

    /**
     * 充电岛：常住开=充电期间一直显示电量，充满显示已充满，拔电收起；
     * 常住关=插电那一下弹绿色电池+电量几秒收回。优先级低于来电/通知/听歌。
     * 内容没变不重画；弹一下排队时不设计时，顶上来才计时；
     * 两路插电广播靠 chargingPopGate 去重。
     */
    private fun onBatteryIntent(context: Context, intent: Intent, initial: Boolean = false) {
        if (!canShow(context)) return
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val full = status == BatteryManager.BATTERY_STATUS_FULL || pct >= 100
        val plugTransition = plugged &&
            (forcePlugTransition || (!wasPlugged && !initial))
        if (plugged) forcePlugTransition = false
        wasPlugged = plugged
        if (!plugged) {
            chargingPopGate.onUnplugged()
            val wasShowing = state.showing?.kind == IslandLogic.Kind.CHARGING ||
                state.current?.key == "charging-transient"
            state.clearCharging()
            // 排队或正显示的充电弹一下都按 key 删，下一条顶上重新计时。
            val removed = state.removeByKey("charging-transient")
            if (previewEvent != null) {
                renderBubble()
            } else if (removed == IslandLogic.RemoveResult.CURRENT) {
                dismissRunnable?.let { handler.removeCallbacks(it) }
                dismissRunnable = null
                showShowing(context)
            } else if (removed == IslandLogic.RemoveResult.QUEUED) {
                renderBubble()
                if (wasShowing && state.showing == null) hide()
            } else if (wasShowing) {
                if (state.showing == null) hide()
                else render(context, expanded = state.current != null)
            }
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
                at = System.currentTimeMillis(),
            )
            when (state.offer(event)) {
                IslandLogic.OfferResult.IMMEDIATE ->
                    if (previewEvent == null) render(context, expanded = false)
                IslandLogic.OfferResult.QUEUED,
                IslandLogic.OfferResult.UNCHANGED,
                -> Unit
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
                at = System.currentTimeMillis(),
            )
            when (state.offer(event)) {
                IslandLogic.OfferResult.IMMEDIATE -> {
                    cancelPreview()
                    render(context, expanded = false)
                    scheduleDismiss(context, event)
                }
                // 排队只刷新小泡，不设计时。
                IslandLogic.OfferResult.QUEUED -> renderBubble()
                IslandLogic.OfferResult.UNCHANGED -> Unit
            }
        }
    }

    private fun isLocked(context: Context): Boolean = try {
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    } catch (e: Exception) {
        false
    }

    private fun isScreenOff(context: Context): Boolean = try {
        !(context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    } catch (e: Exception) {
        false
    }

    private fun isLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * 统一抑制判定：锁屏/熄屏/横屏/全屏避让任一成立就不显示。
     * 全屏抑制恢复不只靠 insets 回调：render 前主动查一次
     * 状态栏 insets，状态栏已回来就解除。
     */
    private fun isSuppressed(context: Context): Boolean {
        if (fullscreenSuppressed) {
            val statusBarBack = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    root?.rootWindowInsets
                        ?.isVisible(android.view.WindowInsets.Type.statusBars()) == true
                } else {
                    false
                }
            } catch (e: Exception) {
                false
            }
            if (statusBarBack) {
                fullscreenSuppressed = false
                seenStatusBarVisible = true
                cancelSuppressionRecheck()
            }
        }
        return fullscreenSuppressed || isLocked(context) ||
            isScreenOff(context) || isLandscape(context)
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
                if (state.showing == null && previewEvent == null) return@Runnable
                val preview = previewEvent
                if (preview != null) {
                    render(context, expanded = true, eventOverride = preview)
                } else {
                    render(context, expanded = state.current != null)
                }
                if (fullscreenSuppressed) scheduleSuppressionRecheck(context)
            } catch (e: Exception) {
            }
        }
        suppressionRecheck = r
        handler.postDelayed(r, 2500L)
    }

    private fun scheduleDismiss(context: Context, event: IslandLogic.Event) {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        val delay = if (event.kind == IslandLogic.Kind.CALL) CALL_SHOW_MS else SHOW_MS
        val r = Runnable {
            try {
                if (previewEvent != null) {
                    // 预览占着时真实条到期只推进队列，不抢画面，
                    // 下一条等预览结束由 endPreview 显示并重新计时。
                    state.dismissCurrent()
                    renderBubble()
                    return@Runnable
                }
                val next = state.dismissCurrent()
                if (next == null) hide()
                else {
                    val expanded = next.kind == IslandLogic.Kind.NOTIFICATION ||
                        next.kind == IslandLogic.Kind.CALL
                    render(context, expanded = expanded)
                    if (expanded) scheduleDismiss(context, next)
                }
            } catch (e: Exception) {
                hide()
            }
        }
        dismissRunnable = r
        handler.postDelayed(r, delay)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** 挖孔中心 x（像素）；无挖孔返回屏幕中心。 */
    private fun cutoutCenterX(context: Context, screenWidth: Int): Int {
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
                val top = rects.filter { it.top <= dp(context, 8) }
                    .maxByOrNull { it.width() }
                if (top != null && top.width() > 0) return top.centerX()
            }
        } catch (e: Exception) {
        }
        return screenWidth / 2
    }

    private fun ensureWindow(context: Context): Boolean {
        if (root != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        val ctx = context.applicationContext
        appContext = ctx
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
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24))
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(ctx, 10); rightMargin = dp(ctx, 8) }
        }
        val title = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val body = TextView(ctx).apply {
            setTextColor(Color.argb(210, 210, 220, 235))
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        texts.addView(title)
        texts.addView(body)
        val wave = WaveView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 34), dp(ctx, 22))
        }
        val mute = TextView(ctx).apply {
            text = "🔇"
            textSize = 14f
        }
        island.addView(icon)
        island.addView(texts)
        island.addView(wave)
        island.addView(mute)

        val bubble = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(ctx, 1), Color.argb(90, 148, 180, 220))
            }
            visibility = View.GONE
        }
        val frame = FrameLayout(ctx)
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
                    handler.post {
                        try {
                            if (suppress) {
                                cancelAnimations()
                                waveView?.stop()
                                root?.visibility = View.GONE
                                scheduleSuppressionRecheck(ctx)
                            } else {
                                cancelSuppressionRecheck()
                                val preview = previewEvent
                                if (preview != null) {
                                    render(ctx, expanded = true, eventOverride = preview)
                                } else if (state.showing != null) {
                                    render(ctx, expanded = state.current != null)
                                }
                            }
                        } catch (e: Exception) {
                        }
                    }
                }
            } catch (e: Exception) {
            }
            insets
        }

        var downY = 0f
        island.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downY = ev.rawY; true }
                MotionEvent.ACTION_UP -> {
                    if (downY - ev.rawY > dp(ctx, 24)) {
                        dismissShown(ctx)
                    } else {
                        // 点岛停当前朗读；没真停下（没在念）就按上滑语义收起，
                        // 不只是隐藏，免得计时到了又冒出来。
                        val stopped = try {
                            SpeakEngine.stopCurrent()
                        } catch (e: Exception) {
                            false
                        }
                        if (!stopped) dismissShown(ctx)
                    }
                    true
                }
                else -> true
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            // boss 定：展开态保持状态栏下面，不挡通知栏内容；
            // 常住小胶囊在状态栏行。普通悬浮窗盖不住系统横幅。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = dp(ctx, 6 + IslandPrefs.BASE_OFFSET_Y_DP + IslandPrefs.offsetYDp(ctx))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return try {
            wm.addView(frame, lp)
            root = frame
            islandView = island
            bubbleView = bubble
            iconView = icon
            titleView = title
            bodyView = body
            waveView = wave
            muteView = mute
            params = lp
            true
        } catch (e: Exception) {
            root = null
            false
        }
    }

    /** 上滑/点岛没停下时的收起：预览只结束预览；通知收当前条；常住手动关本轮。 */
    private fun dismissShown(context: Context) {
        try {
            if (previewEvent != null) {
                endPreview(context)
                return
            }
            dismissRunnable?.let { handler.removeCallbacks(it) }
            dismissRunnable = null
            val next = if (state.current != null) state.dismissCurrent()
                else state.dismissResident()
            if (next == null) hide()
            else {
                val expanded = next.kind == IslandLogic.Kind.NOTIFICATION ||
                    next.kind == IslandLogic.Kind.CALL
                render(context, expanded = expanded)
                if (expanded) scheduleDismiss(context, next)
            }
        } catch (e: Exception) {
            hide()
        }
    }

    /** 取消宽度动画与淡入回调，文字透明度复位，防旧动画串到新内容。 */
    private fun cancelAnimations() {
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

    private fun render(
        context: Context,
        expanded: Boolean,
        eventOverride: IslandLogic.Event? = null,
    ) {
        cancelAnimations()
        // 锁屏/横屏/全屏统一在这里抑制：状态保留，恢复条件后由
        // 解锁/转屏/insets/复查触发重新 render。
        if (isSuppressed(context)) {
            waveView?.stop()
            root?.visibility = View.GONE
            if (fullscreenSuppressed) scheduleSuppressionRecheck(context)
            return
        }
        val event = eventOverride ?: state.showing ?: run { hide(); return }
        if (!ensureWindow(context)) return
        val ctx = appContext ?: context.applicationContext
        val metrics = ctx.resources.displayMetrics
        val screenWidth = metrics.widthPixels

        // 图标：音乐用专辑图（取不到退应用图标），其余用应用图标。
        try {
            val album = albumBitmap
            if (event.kind == IslandLogic.Kind.MUSIC && album != null) {
                iconView?.setImageBitmap(album)
            } else {
                iconView?.setImageDrawable(
                    ctx.packageManager.getApplicationIcon(event.packageName)
                )
            }
            iconView?.visibility = View.VISIBLE
        } catch (e: PackageManager.NameNotFoundException) {
            iconView?.visibility = View.GONE
        }
        val chargingEvent = event.kind == IslandLogic.Kind.CHARGING ||
            event.key == "charging-transient"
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
            muteView?.text = "🔋"
            muteView?.visibility = View.VISIBLE
        } else {
            titleView?.setTextColor(Color.WHITE)
            muteView?.text = "🔇"
        }
        val speaking = event.willSpeak || event.kind == IslandLogic.Kind.MUSIC
        waveView?.visibility = if (speaking) View.VISIBLE else View.GONE
        if (speaking) waveView?.start() else waveView?.stop()
        if (!chargingEvent) {
            muteView?.visibility =
                if (!speaking && event.kind == IslandLogic.Kind.NOTIFICATION) View.VISIBLE else View.GONE
        }

        // 大小档位：大/超大宽高字号同比例放大（不超屏宽）。
        val scale = IslandLogic.sizeScale(IslandPrefs.sizeLevel(ctx))
        islandScale = scale
        fun sdp(value: Int): Int = (dp(ctx, value) * scale).toInt()
        islandView?.setPadding(sdp(14), sdp(5), sdp(14), sdp(5))
        (islandView?.background as? GradientDrawable)?.cornerRadius = sdp(28).toFloat()
        iconView?.layoutParams = LinearLayout.LayoutParams(sdp(24), sdp(24))
        titleView?.textSize = 14f * scale
        bodyView?.textSize = 12.5f * scale
        muteView?.textSize = 14f * scale
        waveView?.layoutParams = LinearLayout.LayoutParams(sdp(34), sdp(22))
        bubbleView?.layoutParams =
            FrameLayout.LayoutParams(sdp(30), sdp(30), Gravity.TOP or Gravity.END)
        bubbleView?.textSize = 12f * scale
        // 小泡独立占位：岛宽目标先扣掉小泡位，窗口总宽不超屏。
        val bubbleExtra = if (state.queuedCount > 0) sdp(36) else 0
        val targetWidth = if (expanded) {
            min(screenWidth - dp(ctx, 24) - bubbleExtra, sdp(340))
        } else {
            min(screenWidth - dp(ctx, 80) - bubbleExtra, sdp(240))
        }
        val island = islandView ?: return
        // 内容晚浮现：先形状弹簧展开，内容延迟淡入。
        // 动画与淡入回调都保存，render/hide/destroy/抑制时统一取消。
        island.alpha = 1f
        titleView?.alpha = 0f
        bodyView?.alpha = 0f
        val startWidth = if (island.width > 0) island.width else dp(ctx, 120)
        widthAnimator = ValueAnimator.ofInt(startWidth, targetWidth).apply {
            duration = 420
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { anim ->
                val w = anim.animatedValue as Int
                island.layoutParams = island.layoutParams.apply { width = w }
                positionWindow(ctx, screenWidth)
                island.requestLayout()
            }
            start()
        }
        val fade = Runnable {
            titleView?.animate()?.alpha(1f)?.setDuration(180)?.start()
            bodyView?.animate()?.alpha(1f)?.setDuration(180)?.start()
        }
        fadeRunnable = fade
        handler.postDelayed(fade, 140)
        root?.visibility = View.VISIBLE
        renderBubble()
        positionWindow(ctx, screenWidth)
    }

    private fun positionWindow(context: Context, screenWidth: Int) {
        val lp = params ?: return
        val islandWidth = islandView?.layoutParams?.width?.takeIf { it > 0 }
            ?: dp(context, 240)
        // 小泡位随大小档位缩放，窗口宽=岛宽+小泡位，小泡不压岛。
        val bubbleExtra = if (state.queuedCount > 0) {
            (dp(context, 36) * islandScale).toInt()
        } else {
            0
        }
        lp.width = islandWidth + bubbleExtra
        val center = cutoutCenterX(context, screenWidth) +
            dp(context, IslandPrefs.offsetXDp(context))
        lp.x = max(
            0,
            min(screenWidth - islandWidth - bubbleExtra, center - islandWidth / 2),
        )
        lp.y = dp(context, 6 + IslandPrefs.BASE_OFFSET_Y_DP + IslandPrefs.offsetYDp(context))
        try {
            windowManager?.updateViewLayout(root, lp)
        } catch (e: Exception) {
        }
    }

    private fun renderBubble() {
        val bubble = bubbleView ?: return
        val count = state.queuedCount
        if (count > 0 && root?.visibility == View.VISIBLE) {
            bubble.text = "+$count"
            bubble.textSize = 12f * islandScale
            bubble.visibility = View.VISIBLE
        } else {
            bubble.visibility = View.GONE
        }
        appContext?.let { positionWindow(it, it.resources.displayMetrics.widthPixels) }
    }

    /**
     * 收起只隐藏不删窗口：窗口反复 add/remove 会触发系统
     * 「正在其他应用的上层显示」提醒每次都弹。窗口常驻，
     * 显示/收起只改可见性；只有岛被关掉才真正移除。
     * hide 不取消 dismissRunnable（计时照常推进队列），
     * 只取消宽度动画与淡入回调并复位透明度。
     */
    fun hide() {
        handler.post {
            try {
                cancelAnimations()
                waveView?.stop()
                root?.visibility = View.GONE
            } catch (e: Exception) {
            }
        }
    }

    private fun destroyWindow() {
        try {
            cancelAnimations()
            dismissRunnable?.let { handler.removeCallbacks(it) }
            dismissRunnable = null
            cancelPreview()
            cancelSuppressionRecheck()
            fullscreenSuppressed = false
            seenStatusBarVisible = false
            waveView?.stop()
            root?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {
        }
        root = null
        islandView = null
        bubbleView = null
        iconView = null
        titleView = null
        bodyView = null
        waveView = null
        muteView = null
        params = null
    }

    private fun unregisterMediaCallback() {
        try {
            mediaCallback?.let { mediaController?.unregisterCallback(it) }
        } catch (e: Exception) {
        }
        mediaController = null
        mediaCallback = null
    }

    /** 播放暂停/停止立刻收音乐常驻；切歌/元数据变化立刻刷新；恢复播放立刻常驻。 */
    private fun registerMediaCallback(context: Context, controller: MediaController) {
        if (mediaController === controller && mediaCallback != null) return
        unregisterMediaCallback()
        val cb = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                handler.post {
                    try {
                        if (!canShow(context)) return@post
                        if (state?.state == PlaybackState.STATE_PLAYING) {
                            registerMediaCallback(context, controller)
                            refreshMusic(context, controller)
                            return@post
                        }
                        albumBitmap = null
                        this@IslandController.state.clearMusic()
                        if (previewEvent == null) {
                            if (this@IslandController.state.showing == null) hide()
                            else render(
                                context,
                                expanded = this@IslandController.state.current != null,
                            )
                        }
                    } catch (e: Exception) {
                    }
                }
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                handler.post {
                    try {
                        if (!canShow(context)) return@post
                        refreshMusic(context, controller)
                    } catch (e: Exception) {
                    }
                }
            }
        }
        try {
            controller.registerCallback(cb, handler)
            mediaController = controller
            mediaCallback = cb
        } catch (e: Exception) {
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

        fun start() {
            if (animator?.isRunning == true) return
            animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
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
