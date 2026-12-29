package com.dustan.skipread.island

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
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
 * 内容晚浮现；排队小泡在右；听歌常驻左专辑图右声波。
 * 普通悬浮窗盖不住状态栏/锁屏：展开往下让，锁屏只念不弹。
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
    private var albumBitmap: android.graphics.Bitmap? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var wasPlugged = false
    // Manifest 电源接收器拉起时强制算一次插电过渡（进程刚被拉起，
    // wasPlugged 初始 false 且 sticky 初始值不算过渡，弹一下会漏）。
    private var forcePlugTransition = false
    // 全屏避让：见过状态栏可见后它消失=竖屏全屏视频/游戏，抑制岛。
    private var seenStatusBarVisible = false
    private var fullscreenSuppressed = false

    private const val SHOW_MS = 4500L
    private const val CALL_SHOW_MS = 8000L

    /** 通知监听连上时叫醒：提前注册充电接收器，插电不用等下一条通知。 */
    fun ensureStarted(context: Context) {
        try {
            if (canShow(context)) ensureBatteryReceiver(context)
        } catch (e: Exception) {
        }
    }

    /**
     * Manifest 电源接收器转发：进程被杀后插电拉起岛。
     * 尊重岛开关/充电一直显示/手动收起抑制（内部判定），
     * 只在插电瞬间工作，不轮询。
     */
    fun onPowerConnected(context: Context) {
        handler.post {
            try {
                if (!canShow(context)) return@post
                forcePlugTransition = true
                ensureBatteryReceiver(context)
                refreshBattery(context, plugTransition = true)
            } catch (e: Exception) {
            }
        }
    }

    fun onPowerDisconnected(context: Context) {
        handler.post {
            try {
                forcePlugTransition = false
                ensureBatteryReceiver(context)
                refreshBattery(context, plugTransition = false)
            } catch (e: Exception) {
            }
        }
    }

    fun canShow(context: Context): Boolean =
        IslandPrefs.enabled(context) && Settings.canDrawOverlays(context)

    /** SpeakService 转发：每条通知都来，过滤在 IslandLogic。 */
    fun onNotification(context: Context, sbn: StatusBarNotification, willSpeak: Boolean) {
        try {
            if (!canShow(context)) return
            ensureBatteryReceiver(context)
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
            if (isLocked(context) || isLandscape(context)) return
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
                    val immediate = state.offer(event)
                    if (immediate) render(context, expanded = true) else renderBubble()
                    scheduleDismiss(context, event)
                } catch (e: Exception) {
                    hide()
                }
            }
        } catch (e: Exception) {
            // 岛出错只收岛
        }
    }

    /** SpeakService 转发活跃媒体会话：听歌常驻。 */
    fun onMediaSessions(context: Context, controllers: List<MediaController>) {
        try {
            if (!canShow(context)) return
            ensureBatteryReceiver(context)
            val playing = controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            handler.post {
                try {
                    if (playing == null) {
                        albumBitmap = null
                        state.clearMusic()
                        if (state.showing == null) hide() else render(context, expanded = state.current != null)
                        return@post
                    }
                    registerMediaCallback(context, playing)
                    val meta = playing.metadata
                    albumBitmap = meta?.getBitmap(
                        android.media.MediaMetadata.METADATA_KEY_ALBUM_ART,
                    ) ?: meta?.getBitmap(
                        android.media.MediaMetadata.METADATA_KEY_ART,
                    )
                    val title = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                    val artist = meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                    val event = IslandLogic.Event(
                        key = "music:${playing.packageName}:$title",
                        packageName = playing.packageName,
                        appLabel = artist,
                        title = title,
                        body = artist,
                        willSpeak = false,
                        kind = IslandLogic.Kind.MUSIC,
                        at = System.currentTimeMillis(),
                    )
                    val immediate = state.offer(event)
                    if (immediate && !isLocked(context) && !isLandscape(context)) {
                        render(context, expanded = false)
                    }
                } catch (e: Exception) {
                    hide()
                }
            }
        } catch (e: Exception) {
        }
    }

    /** 试弹预览：不进真实通知队列语义，正显示真实内容时不抢；开关关着也能试位置（需悬浮窗权限）。 */
    fun preview(context: Context, title: String, body: String): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (isLocked(context) || isLandscape(context)) return false
        var accepted = false
        // handler 同步判断用 latch 式标志：post 后立即返回是否已排入
        handler.post {
            try {
                if (state.showing != null && state.showing?.key != "preview") return@post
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
                state.offer(event)
                render(context, expanded = true)
                scheduleDismiss(context, event)
            } catch (e: Exception) {
                hide()
            }
        }
        accepted = true
        return accepted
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
                if (state.showing != null && root?.visibility == View.VISIBLE) {
                    render(context, expanded = state.current != null)
                }
            } catch (e: Exception) {
            }
        }
    }

    fun onEnabledChanged(context: Context) {
        handler.post {
            try {
                if (!canShow(context)) {
                    state.clearAll()
                    wasPlugged = false
                    destroyWindow()
                } else {
                    ensureBatteryReceiver(context)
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
                ensureBatteryReceiver(context)
                if (!IslandPrefs.chargingResident(context)) {
                    val wasShowing = state.showing?.kind == IslandLogic.Kind.CHARGING
                    state.clearCharging()
                    if (wasShowing) {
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

    private fun ensureBatteryReceiver(context: Context) {
        if (batteryReceiver != null) return
        try {
            val ctx = context.applicationContext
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
            val wasShowing = state.showing?.kind == IslandLogic.Kind.CHARGING ||
                state.current?.key == "charging-transient"
            state.clearCharging()
            if (state.current?.key == "charging-transient") state.dismissCurrent()
            if (wasShowing) {
                if (state.showing == null) hide()
                else render(context, expanded = state.current != null)
            }
            return
        }
        if (isLocked(context) || isLandscape(context)) return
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
            val immediate = state.offer(event)
            if (immediate) render(context, expanded = false)
        } else if (plugTransition) {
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
            val immediate = state.offer(event)
            if (immediate) render(context, expanded = false)
            scheduleDismiss(context, event)
        }
    }

    private fun isLocked(context: Context): Boolean = try {
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    } catch (e: Exception) {
        false
    }

    private fun isLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun scheduleDismiss(context: Context, event: IslandLogic.Event) {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        val delay = if (event.kind == IslandLogic.Kind.CALL) CALL_SHOW_MS else SHOW_MS
        val r = Runnable {
            try {
                val next = state.dismissCurrent()
                if (next == null) hide()
                else {
                    render(context, expanded = next.kind == IslandLogic.Kind.NOTIFICATION || next.kind == IslandLogic.Kind.CALL)
                    if (next.kind == IslandLogic.Kind.NOTIFICATION || next.kind == IslandLogic.Kind.CALL) scheduleDismiss(context, next)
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
        frame.addView(
            bubble,
            FrameLayout.LayoutParams(dp(ctx, 30), dp(ctx, 30), Gravity.TOP or Gravity.END)
        )

        // 全屏判定：悬浮窗 insets 里状态栏从可见变不可见，
        // 说明前台进了竖屏全屏（视频/游戏藏状态栏），岛收起避让；
        // 状态栏回来恢复显示常住。从没见过可见不抑制，防误杀。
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
                                waveView?.stop()
                                root?.visibility = View.GONE
                            } else if (state.showing != null) {
                                render(ctx, expanded = state.current != null)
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
                        // 上滑收起：通知收当前条；听歌/充电常住手动关掉，
                        // 本轮不再冒（充电等拔电再插，听歌等下一首/暂停再播）。
                        dismissRunnable?.let { handler.removeCallbacks(it) }
                        val next = if (state.current != null) state.dismissCurrent()
                            else state.dismissResident()
                        if (next == null) hide()
                        else {
                            val expanded = next.kind == IslandLogic.Kind.NOTIFICATION ||
                                next.kind == IslandLogic.Kind.CALL
                            render(ctx, expanded = expanded)
                            if (expanded) scheduleDismiss(ctx, next)
                        }
                    } else {
                        // 点岛停当前朗读；没在念就收起
                        val stopped = try {
                            SpeakEngine.stopCurrent(); true
                        } catch (e: Exception) {
                            false
                        }
                        if (!stopped) hide()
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

    private fun render(context: Context, expanded: Boolean) {
        // 全屏避让中不显示（状态保留，退出全屏由 insets 回调恢复常住）。
        if (fullscreenSuppressed) {
            root?.visibility = View.GONE
            return
        }
        val event = state.showing ?: run { hide(); return }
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
        val isCharging = event.kind == IslandLogic.Kind.CHARGING ||
            event.key == "charging-transient"
        if (isCharging) {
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
        if (!isCharging) {
            muteView?.visibility =
                if (!speaking && event.kind == IslandLogic.Kind.NOTIFICATION) View.VISIBLE else View.GONE
        }

        // 大小档位：默认原大小，大/超大宽高字号同比例放大（不超屏宽）。
        val scale = IslandLogic.sizeScale(IslandPrefs.sizeLevel(ctx))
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
        val targetWidth = if (expanded) {
            min(screenWidth - dp(ctx, 24), sdp(340))
        } else {
            min(screenWidth - dp(ctx, 80), sdp(240))
        }
        val island = islandView ?: return
        // 内容晚浮现：先形状弹簧展开，内容延迟淡入
        island.alpha = 1f
        titleView?.alpha = 0f
        bodyView?.alpha = 0f
        val startWidth = if (island.width > 0) island.width else dp(ctx, 120)
        ValueAnimator.ofInt(startWidth, targetWidth).apply {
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
        handler.postDelayed({
            titleView?.animate()?.alpha(1f)?.setDuration(180)?.start()
            bodyView?.animate()?.alpha(1f)?.setDuration(180)?.start()
        }, 140)
        renderBubble()
        root?.visibility = View.VISIBLE
    }

    private fun positionWindow(context: Context, screenWidth: Int) {
        val lp = params ?: return
        val islandWidth = islandView?.layoutParams?.width?.takeIf { it > 0 }
            ?: dp(context, 240)
        val bubbleExtra = if (state.queuedCount > 0) dp(context, 36) else 0
        val center = cutoutCenterX(context, screenWidth) +
            dp(context, IslandPrefs.offsetXDp(context))
        lp.x = max(0, min(screenWidth - islandWidth - bubbleExtra, center - islandWidth / 2))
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
     */
    fun hide() {
        handler.post {
            try {
                waveView?.stop()
                root?.visibility = View.GONE
            } catch (e: Exception) {
            }
        }
    }

    private fun destroyWindow() {
        try {
            waveView?.stop()
            root?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {
        }
        root = null
        islandView = null
        bubbleView = null
        params = null
    }

    /** 播放暂停/停止立刻收音乐常驻，不等下一条通知。 */
    private fun registerMediaCallback(context: Context, controller: MediaController) {
        if (mediaController === controller && mediaCallback != null) return
        try {
            mediaCallback?.let { mediaController?.unregisterCallback(it) }
        } catch (e: Exception) {
        }
        val cb = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                if (state?.state == PlaybackState.STATE_PLAYING) return
                handler.post {
                    try {
                        albumBitmap = null
                        this@IslandController.state.clearMusic()
                        if (this@IslandController.state.showing == null) hide()
                        else render(
                            context,
                            expanded = this@IslandController.state.current != null,
                        )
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
