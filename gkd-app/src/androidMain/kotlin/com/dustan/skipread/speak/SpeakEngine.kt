package com.dustan.skipread.speak

import android.content.Context
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Speaks notification text with the system text-to-speech engine.
 *
 * Stop mechanisms, active only while speaking:
 * - Shake: accelerometer jerk detection with the same formula and threshold
 *   mapping as the original Voice Notify Shake class.
 * - Volume keys: DustSkip has no accessibility service, so it cannot see
 *   key presses. Instead it watches the system media volume while speaking;
 *   any change stops the current utterance. The key press itself is never
 *   intercepted. Known limit: at maximum or minimum volume a press does not
 *   change the volume, so nothing is detected.
 * - Phone calls and ringing: speaking stops when the audio mode
 *   enters a call or starts ringing (MODE_RINGTONE). The one
 *   exception is the incoming-call announcement itself, which is
 *   spoken once while ringing and stopped if the call is answered.
 *   The mode is polled while speaking, so this works on every Android
 *   version DustSkip supports, not only Android 12+.
 *
 * Reliability rules (following upstream Voice Notify's
 * onDoneSpeaking / restartTts):
 * - The engine lives only while there is something to say. When the
 *   queue is fully spoken or stopped, it is shut down and dropped;
 *   the next notification creates a fresh engine. An engine kept
 *   alive across idle time or a background cleanup swallows the
 *   first notification after it.
 * - An utterance that fails before it starts (speak() returns
 *   ERROR, onError before onStart, or no onStart within about
 *   5 seconds) is spoken once more on a rebuilt engine, at most
 *   once. One that already started is never repeated.
 * - Every engine generation and utterance carries an id; late
 *   callbacks from a shut-down engine or an old utterance are
 *   ignored instead of killing the state of the current one.
 * - A watchdog ends an utterance whose done/error callback never
 *   arrives, rebuilds the engine and moves on to the next item.
 * - Engine init failure retries a few times; queued items are only
 *   reported failed after that, never dropped silently.
 * - Stopping (circle tap / volume / shake) ends the current
 *   utterance only, including while the engine is rebuilding.
 *   The queue is cleared for a call, the master switch, or a long
 *   press on the circle.
 */
object SpeakEngine {

    private const val TAG = "DustSkipSpeak"

    enum class Outcome {
        DONE, STOPPED, FAILED,

        /**
         * Speaking itself failed (speak() ERROR or onError) and no
         * Chinese voice was detected on the engine. Kept apart from
         * FAILED so the test playback can explain it and the
         * history can name the real reason. Detection alone never
         * produces this: with no Chinese voice detected, speech is
         * still attempted with the phone's default voice.
         */
        FAILED_NO_CHINESE_VOICE
    }

    private class Item(
        val text: String,
        val dedupeHash: Int?,
        val isCallAnnouncement: Boolean = false,
        /** 来源通知 key，岛点按按 key 停朗读用；试听等无来源为 null。 */
        val notificationKey: String? = null,
        val priority: Int = Logic.PRIORITY_NORMAL,
        /**
         * Policy: may be held through ringing/a call and spoken
         * after, instead of dropped. Every notification item
         * carries this, so by itself it grants nothing.
         */
        var holdForCall: Boolean = false,
        /**
         * VoIP announcement re-judgement, asked fresh at speak
         * start and while speaking: still incoming (no call
         * timer, full-screen intent / age still ringing-like)?
         * Null for non-call items. The enqueue-time verdict is
         * never frozen into the item: answered in the queue
         * must not be announced into the call.
         */
        val voipIncomingRecheck: (() -> Boolean)? = null,
        /** 开念前复查（安静时段/勿扰/静音/音量/总开关），返回不念理由。 */
        val recheck: (() -> String?)? = null,
        /** 没进朗读就被放弃（过期/划掉/复查不通过）时的理由回调。 */
        val onDropped: (String) -> Unit = {},
        val onResult: (Outcome) -> Unit
    ) {
        /** Already spoken once more after a pre-start failure. */
        var retried = false
        var enqueuedAtMs: Long = SystemClock.elapsedRealtime()

        /**
         * The call gate really held this item (blocked at the
         * queue head, interrupted by ringing/a call, or queued
         * while a call was already up). Only this earns the
         * 15-minute expiry tier; the [holdForCall] policy alone
         * keeps the normal 5 minutes.
         */
        var actuallyHeldForCall = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    /**
     * Whether the current engine was detected to have a Chinese
     * voice. Only names the failure reason if speaking then fails;
     * never blocks speech.
     */
    private var chineseVoiceDetected = true
    private var ttsInitAttempts = 0

    /** Engine packages known on this phone and ones already tried
     *  in this failure run, for the alternate-engine fallback. */
    private var knownEnginePackages: List<String> = emptyList()
    private var defaultEnginePackage: String? = null
    private val triedEnginePackages = mutableSetOf<String>()
    private var pendingEnginePackage: String? = null

    /** Detail of the most recent engine failure, for history. */
    @Volatile
    var lastFailureDetail: String? = null
        private set

    private fun alternateEnginePackage(): String? =
        knownEnginePackages.firstOrNull {
            it != defaultEnginePackage && it !in triedEnginePackages
        }

    /**
     * Bumped on every engine creation and shutdown. Callbacks carry
     * the generation they belong to, so a late init/utterance
     * callback from a shut-down engine can never touch the new one.
     */
    private var engineGeneration = 0
    private val queue = ArrayDeque<Item>()

    /** Read from the shake / volume / call-poll callbacks off the
     *  synchronized paths, hence volatile. */
    @Volatile
    private var current: Item? = null
    private var currentUtteranceId: String? = null

    /** onStart arrived for the current utterance. */
    private var currentStarted = false
    private var utteranceCounter = 0
    private var utteranceStartedAt = 0L
    private val _speakingState = MutableStateFlow(false)

    /**
     * Result/dropped callbacks write history and call state; if
     * one throws, the queue must still move on. Every callback
     * goes through here so a throwing callback can never abort a
     * loop halfway, skip speakNext/shutdown, or kill the call
     * poll with items still queued behind it.
     */
    private fun invokeOnResult(item: Item, outcome: Outcome) {
        runCatching { item.onResult(outcome) }
            .onFailure { Log.e(TAG, "speak result callback failed", it) }
    }

    private fun invokeOnDropped(item: Item, reason: String) {
        runCatching { item.onDropped(reason) }
            .onFailure { Log.e(TAG, "speak dropped callback failed", it) }
    }

    /** True while an utterance is being spoken (test playback included). */
    val speakingState: StateFlow<Boolean> = _speakingState

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var sensorManager: SensorManager? = null
    private var accelCurrent = 0f
    private var accelLast = 0f
    private var volumeObserver: ContentObserver? = null
    private var baselineVolume = -1
    private var lastShakeStopAtMs = 0L

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val watchdog = Runnable { onWatchdogTimeout() }
    private var initTimeout: Runnable? = null
    private var startTimeout: Runnable? = null
    private val callPoll = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            synchronized(this@SpeakEngine) {
                try {
                    val mode = effectiveAudioMode(ctx)
                    val item = current
                    if (item != null) {
                        val stop = when {
                            item.isCallAnnouncement ->
                                // IN_COMMUNICATION is ringing only
                                // while the fresh recheck says so;
                                // answered (timer/gone/stale) stops
                                // the announcement mid-speech too.
                                Logic.isAnsweredCallAudioMode(mode) &&
                                    !(mode ==
                                        Logic.AUDIO_MODE_IN_COMMUNICATION &&
                                        voipStillIncoming(item))
                            else -> Logic.shouldStopForAudioMode(
                                mode, isCallAnnouncement = false
                            )
                        }
                        if (stop) {
                            // 响铃/通话打断普通朗读：挂起补念，不清队列；
                            // 来电播报被接听打断：只停播报，队列保留。
                            if (item.isCallAnnouncement) {
                                finishCurrent(Outcome.STOPPED, stopEngine = true)
                            } else {
                                interruptCurrentForCall()
                            }
                        }
                    }
                    // Queue waiting behind ringing/a call is really
                    // held by the call gate: mark before pruning so
                    // it earns the long expiry tier, items merely
                    // queued in normal time keep the short one.
                    if (Logic.isCallAudioMode(mode)) {
                        markQueueHeldForCall()
                    }
                    pruneExpiredQueue()
                    if (current == null && queue.isNotEmpty()) {
                        if (!Logic.isCallAudioMode(mode) ||
                            queue.any { it.isCallAnnouncement }
                        ) {
                            ensureTts(ctx)
                            if (ttsReady) speakNext()
                        }
                    }
                } catch (e: Exception) {
                    // One bad poll must not kill the chain with items
                    // still held/queued behind a call.
                    Log.e(TAG, "call poll failed", e)
                } finally {
                    if (current != null || queue.isNotEmpty()) {
                        // Dedupe: speakNext/startCallPoll may already
                        // have queued the next poll during this run.
                        mainHandler.removeCallbacks(this)
                        mainHandler.postDelayed(this, CALL_POLL_MS)
                    }
                }
            }
        }
    }

    /**
     * Audio mode with a stuck VoIP MODE_IN_COMMUNICATION folded
     * back to normal when no call notification is active, so held
     * notifications are never blocked dead by a leftover mode.
     */
    private fun effectiveAudioMode(ctx: Context): Int {
        val mode = audioMode(ctx)
        if (mode != Logic.AUDIO_MODE_IN_COMMUNICATION) return mode
        val hasCall = runCatching {
            SpeakService.hasActiveCallNotification()
        }.getOrNull()
        return if (Logic.stuckCommunicationMode(mode, hasCall)) 0 else mode
    }

    /**
     * Fresh VoIP-incoming verdict for [item]; no callback or a
     * failed lookup means not incoming (fail closed, never
     * announce into a possibly-answered call).
     */
    private fun voipStillIncoming(item: Item): Boolean = try {
        item.voipIncomingRecheck?.invoke() ?: false
    } catch (e: Exception) {
        Log.w(TAG, "voip incoming recheck failed", e)
        false
    }

    /**
     * The call gate is holding the queue right now: every queued
     * hold-policy item (call announcements excluded -- they are
     * the call, not held by it) earns the long expiry tier.
     */
    private fun markQueueHeldForCall() {
        queue.forEach {
            if (it.holdForCall && !it.isCallAnnouncement) {
                it.actuallyHeldForCall = true
            }
        }
    }

    /** Drop queued items that waited too long, with their reason. */
    private fun pruneExpiredQueue() {
        val now = SystemClock.elapsedRealtime()
        val expired = queue.filter {
            Logic.isQueueItemExpired(
                it.enqueuedAtMs, now, it.actuallyHeldForCall
            )
        }
        if (expired.isEmpty()) return
        queue.removeAll(expired.toSet())
        expired.forEach { invokeOnDropped(it, "排队太久，已过期") }
        if (current == null && queue.isEmpty()) shutdownEngineIfIdle()
    }

    /**
     * Current ordinary speech interrupted by ringing / a call:
     * notification items go back to the queue held for after the
     * call instead of being reported stopped and lost. Manual
     * items (test playback) simply stop.
     */
    private fun interruptCurrentForCall() {
        val item = current ?: return
        current = null
        currentUtteranceId = null
        currentStarted = false
        mainHandler.removeCallbacks(watchdog)
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "tts stop on call interrupt failed", e)
        }
        if (item.holdForCall || item.notificationKey != null) {
            item.holdForCall = true
            // Really held by the call now (it was speaking and
            // ringing/a call took over): long expiry tier, and
            // the queue behind it is held by the same gate.
            item.actuallyHeldForCall = true
            insertQueued(item)
            markQueueHeldForCall()
            _speakingState.value = true
            startCallPoll()
        } else {
            if (queue.isEmpty()) {
                _speakingState.value = false
                onSpeakingEnded()
            }
            invokeOnResult(item, Outcome.STOPPED)
        }
    }

    /** Insert keeping priority order, FIFO inside one priority. */
    private fun insertQueued(item: Item) {
        val index = Logic.queueInsertIndex(
            queue.map { it.priority }, item.priority
        )
        queue.add(index, item)
    }

    @Synchronized
    fun speak(
        context: Context,
        text: String,
        dedupeHash: Int? = null,
        isCallAnnouncement: Boolean = false,
        notificationKey: String? = null,
        priority: Int? = null,
        holdForCall: Boolean = false,
        voipIncomingRecheck: (() -> Boolean)? = null,
        recheck: (() -> String?)? = null,
        onDropped: (String) -> Unit = {},
        onResult: (Outcome) -> Unit = {}
    ) {
        if (text.isBlank()) {
            runCatching { onResult(Outcome.FAILED) }
                .onFailure { Log.e(TAG, "speak result callback failed", it) }
            return
        }
        val ctx = context.applicationContext
        appContext = ctx
        // Manual items (test playback: no hash, no source key) jump
        // ahead of queued notifications instead of waiting at the
        // tail; the user asked for feedback now.
        val isManual = dedupeHash == null && notificationKey == null &&
            !isCallAnnouncement
        val itemPriority = priority ?: Logic.queuePriority(
            category = null,
            channelImportance = Logic.IMPORTANCE_UNSPECIFIED,
            hasVerificationCode = false,
            isCallAnnouncement = isCallAnnouncement,
            isManual = isManual
        )
        val item = Item(
            text, dedupeHash, isCallAnnouncement, notificationKey,
            itemPriority, holdForCall, voipIncomingRecheck,
            recheck, onDropped, onResult
        )
        if (isCallAnnouncement) {
            // The announcement preempts ordinary speech, but the
            // queue is NOT cleared: queued notifications are held
            // and spoken after the call, and the interrupted item
            // goes back held instead of being lost.
            val speaking = current
            if (speaking != null && !speaking.isCallAnnouncement) {
                interruptCurrentForCall()
            }
            insertQueued(item)
        } else {
            // Bound the queue so a flood cannot build an endless
            // backlog. The victim is the oldest lowest-priority
            // item; important items are never evicted by normal
            // traffic, and a normal newcomer to a queue full of
            // important items is itself dropped with a reason.
            if (queue.size >= MAX_QUEUE) {
                val victimIndex = Logic.queueEvictionIndex(
                    queue.map { it.priority }, itemPriority
                )
                if (victimIndex < 0) {
                    runCatching { onDropped("排队太多，已跳过") }
                        .onFailure {
                            Log.e(TAG, "speak dropped callback failed", it)
                        }
                    return
                }
                invokeOnDropped(queue.removeAt(victimIndex), "排队太多，已跳过")
            }
            insertQueued(item)
        }
        // Speaking from the moment something is queued, including
        // while a fresh engine is still initialising, so the circle
        // shows "停下" and tap / long-press work during the rebuild.
        _speakingState.value = true
        val mode = effectiveAudioMode(ctx)
        if (Logic.isCallAudioMode(mode) && !isCallAnnouncement) {
            // Held for the call: do not spin up TTS into a call;
            // the poll wakes the queue when the call ends. This
            // is the gate really holding it, so the long expiry
            // tier applies from here.
            markQueueHeldForCall()
            startCallPoll()
            return
        }
        ensureTts(ctx)
        if (ttsReady) speakNext()
    }

    /**
     * The notification was dismissed: queued items from it must
     * not speak, and if it is speaking now it stops. Reported
     * through onDropped with the reason, exactly once.
     */
    @Synchronized
    fun dropForNotification(notificationKey: String, reason: String): Boolean {
        val (matching, remaining) = extractByNotificationKey(
            queue.toList(), notificationKey
        ) { it.notificationKey }
        if (matching.isNotEmpty()) {
            queue.clear()
            queue.addAll(remaining)
        }
        val currentMatches = current?.notificationKey == notificationKey
        if (currentMatches) {
            val item = current
            current = null
            currentUtteranceId = null
            currentStarted = false
            mainHandler.removeCallbacks(watchdog)
            startTimeout?.let { mainHandler.removeCallbacks(it) }
            startTimeout = null
            try {
                tts?.stop()
            } catch (e: Exception) {
                Log.w(TAG, "tts stop on dismiss failed", e)
            }
            if (queue.isEmpty()) {
                _speakingState.value = false
                onSpeakingEnded()
            }
            item?.let { invokeOnDropped(it, reason) }
        }
        matching.forEach { invokeOnDropped(it, reason) }
        if (currentMatches) {
            speakNext()
        } else if (current == null && queue.isEmpty()) {
            shutdownEngineIfIdle()
        }
        return currentMatches || matching.isNotEmpty()
    }

    /** Queue-empty check under the same lock as speak/stop, for
     *  the shake, volume and call-poll callbacks. */
    @Synchronized
    private fun isQueueEmpty(): Boolean = queue.isEmpty()

    /** True while an identical notification is speaking or queued. */
    @Synchronized
    fun isActiveHash(hash: Int): Boolean =
        current?.dedupeHash == hash || queue.any { it.dedupeHash == hash }

    /**
     * Stop only the current utterance; anything queued behind it is
     * spoken next. This is what the circle, volume keys and shake do.
     */
    /** 真停下了一条（正在念的或排队头）返回 true，没在念返回 false。 */
    @Synchronized
    fun stopCurrent(): Boolean {
        if (current == null) {
            // Engine is rebuilding between utterances; nothing is
            // speaking yet, so stop only the item that would speak
            // next (the queue head) and leave the rest queued --
            // one tap / volume press / shake stops one item, the
            // same as while speaking. An emptied queue shuts the
            // half-built engine down.
            val popped = Logic.popQueueHead(queue)
            popped?.let { invokeOnResult(it, Outcome.STOPPED) }
            if (queue.isEmpty()) shutdownEngineIfIdle()
            return popped != null
        }
        finishCurrent(Outcome.STOPPED, stopEngine = true)
        // Queue behind it keeps the same engine; an empty queue
        // shuts it down inside speakNext.
        speakNext()
        return true
    }

    /** 正在念的那条来源通知 key；没在念或无来源返回 null。 */
    @Synchronized
    fun currentNotificationKey(): String? = current?.notificationKey

    /**
     * 通知 key 兜底（纯函数，可单测）：sbn.key 为 null 时用
     * "包名:id"，与岛事件 key 的兜底逐字一致。朗读入队、
     * 岛转发、移除转发、重连对账活跃名单共用这一份，
     * 否则 key 为 null 的通知岛上停不掉朗读、划掉也删不掉岛。
     */
    fun notificationKeyOf(key: String?, packageName: String?, id: Int): String =
        key ?: "$packageName:$id"

    /**
     * 按来源 key 把列表分成对上/没对上两份（纯函数，可单测），
     * 两份都保持原顺序。stopCurrentFor 扫全队列摘同 key 用它。
     */
    fun <T> extractByNotificationKey(
        items: List<T>,
        target: String,
        keyOf: (T) -> String?,
    ): Pair<List<T>, List<T>> {
        val matching = mutableListOf<T>()
        val remaining = mutableListOf<T>()
        for (item in items) {
            if (keyOf(item) == target) matching += item else remaining += item
        }
        return matching to remaining
    }

    /**
     * 停来源 key 对得上的全部：正在念的对上就停它，排队里
     * 同 key 的不管排在哪一位全部摘掉（同条通知更新重发可能
     * 排了好几条，只摘念中/队头会漏掉后面同 key 的继续念）。
     * 一条都没对上返回 false，绝不停正在念的别条
     * （岛显示 A 念 B 时点岛不停 B）。
     */
    @Synchronized
    fun stopCurrentFor(notificationKey: String): Boolean {
        val (matching, remaining) = extractByNotificationKey(
            queue.toList(), notificationKey,
        ) { it.notificationKey }
        if (matching.isNotEmpty()) {
            queue.clear()
            queue.addAll(remaining)
        }
        val currentMatches = current?.notificationKey == notificationKey
        if (currentMatches) {
            finishCurrent(Outcome.STOPPED, stopEngine = true)
        }
        // 回调放在摘队之后：回调里新排的同 key 不在快照里，
        // 不会被这次扫掉；回调新排了别的条，下面也不误关引擎。
        matching.forEach { invokeOnResult(it, Outcome.STOPPED) }
        if (currentMatches) {
            speakNext()
        } else if (current == null && queue.isEmpty()) {
            shutdownEngineIfIdle()
        }
        return currentMatches || matching.isNotEmpty()
    }

    /**
     * Stop everything and drop the queue; queued items are reported
     * stopped, so their history reads "没念完：被停下". Used for a
     * phone call, turning the master switch off, and long-pressing
     * the home circle while speaking.
     */
    @Synchronized
    fun stopAll() {
        val queued = queue.toList()
        queue.clear()
        if (current != null) {
            finishCurrent(Outcome.STOPPED, stopEngine = true)
        }
        queued.forEach { invokeOnResult(it, Outcome.STOPPED) }
        // Everything stopped: shut the engine down, even if it was
        // still initialising. A result callback that queued new
        // speech above keeps its engine (the idle check sees it).
        shutdownEngineIfIdle()
    }

    /**
     * Re-read the stop/duck switches right now, so toggling one in the
     * middle of an utterance takes effect immediately instead of from
     * the next notification.
     */
    @Synchronized
    fun refreshSettings(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (current == null) return
        syncListeners(ctx)
    }

    fun audioMode(context: Context): Int {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return manager.mode
    }

    /** Ringing or answered call; used where nothing may speak. */
    fun isInCall(context: Context): Boolean =
        Logic.isCallAudioMode(audioMode(context))

    // ---- Engine lifecycle ----

    private fun ensureTts(ctx: Context) {
        if (tts != null) return
        val enginePackage = pendingEnginePackage
        pendingEnginePackage = null
        if (enginePackage != null) triedEnginePackages += enginePackage
        ttsReady = false
        val generation = ++engineGeneration
        lateinit var engine: TextToSpeech
        val timeout = Runnable {
            synchronized(this) {
                if (generation == engineGeneration && !ttsReady) {
                    Log.w(TAG, "tts init timed out, package=$enginePackage")
                    onInitFailure()
                }
            }
        }
        initTimeout = timeout
        mainHandler.postDelayed(timeout, INIT_TIMEOUT_MS)
        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                synchronized(this) {
                    // Late init callback from a shut-down engine:
                    // it must not configure or kill the new one.
                    if (generation != engineGeneration || tts !== engine) {
                        return@post
                    }
                    initTimeout?.let { mainHandler.removeCallbacks(it) }
                    initTimeout = null
                    if (status == TextToSpeech.SUCCESS) {
                        ttsInitAttempts = 0
                        lastFailureDetail = null
                        runCatching {
                            defaultEnginePackage = engine.defaultEngine
                            knownEnginePackages =
                                engine.engines.map { it.name }
                        }.onFailure {
                            Log.w(TAG, "tts engine list failed", it)
                        }
                        // Generous Chinese detection: try each
                        // spelling in turn, then the engine's
                        // available languages. Whatever the result,
                        // speech goes ahead -- a detection miss must
                        // never silence a notification the phone
                        // could have read.
                        val results = mutableListOf<Int>()
                        for (locale in listOf(
                            Locale.SIMPLIFIED_CHINESE,
                            Locale.CHINESE,
                            Locale("zh", "CN")
                        )) {
                            val result = try {
                                engine.setLanguage(locale)
                            } catch (e: Exception) {
                                TextToSpeech.LANG_NOT_SUPPORTED
                            }
                            results += result
                            if (result >= TextToSpeech.LANG_AVAILABLE) break
                        }
                        val available = try {
                            engine.availableLanguages ?: emptySet()
                        } catch (e: Exception) {
                            emptySet()
                        }
                        chineseVoiceDetected = Logic.hasChineseVoice(
                            results, available.map { it.language }
                        )
                        if (chineseVoiceDetected) {
                            triedEnginePackages.clear()
                        }
                        if (!chineseVoiceDetected) {
                            // No Chinese on this engine: if another
                            // engine exists and has not been tried,
                            // switch to it before speaking; only
                            // when no alternate exists speak with
                            // the default voice anyway.
                            val alternate = alternateEnginePackage()
                            if (alternate != null && queue.isNotEmpty()) {
                                Log.w(
                                    TAG,
                                    "no Chinese voice, trying engine $alternate"
                                )
                                pendingEnginePackage = alternate
                                shutdownEngine()
                                ensureTts(ctx)
                                return@post
                            }
                            try {
                                engine.setLanguage(Locale.getDefault())
                            } catch (e: Exception) {
                                // Default voice stays as it is.
                            }
                        } else if (results.none {
                                it >= TextToSpeech.LANG_AVAILABLE
                            }
                        ) {
                            available.firstOrNull {
                                it.language.equals("zh", ignoreCase = true)
                            }?.let { zh ->
                                try {
                                    engine.setLanguage(zh)
                                } catch (e: Exception) {
                                    // Speak with whatever is set.
                                }
                            }
                        }
                        engine.setAudioAttributes(audioAttributes)
                        engine.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {
                                    mainHandler.post {
                                        synchronized(this@SpeakEngine) {
                                            onUtteranceStarted(
                                                generation, utteranceId
                                            )
                                        }
                                    }
                                }

                                override fun onDone(utteranceId: String?) {
                                    mainHandler.post {
                                        onUtteranceFinished(
                                            generation, utteranceId,
                                            Outcome.DONE
                                        )
                                    }
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    mainHandler.post {
                                        onUtteranceFinished(
                                            generation, utteranceId,
                                            Outcome.FAILED
                                        )
                                    }
                                }

                                override fun onError(
                                    utteranceId: String?,
                                    errorCode: Int
                                ) {
                                    mainHandler.post {
                                        onUtteranceFinished(
                                            generation, utteranceId,
                                            Outcome.FAILED
                                        )
                                    }
                                }
                            }
                        )
                        ttsReady = true
                        speakNext()
                    } else {
                        Log.w(TAG, "tts init failed status=$status")
                        onInitFailure()
                    }
                }
            }
        }
        try {
            engine = if (enginePackage != null) {
                TextToSpeech(ctx, listener, enginePackage)
            } else {
                TextToSpeech(ctx, listener)
            }
            tts = engine
        } catch (e: Exception) {
            // Constructor itself blew up: same path as init failure,
            // never crash the notification service over it.
            Log.e(TAG, "tts constructor failed", e)
            onInitFailure()
        }
    }

    /**
     * Shut the engine down and drop it, invalidating every callback
     * it may still deliver. The next notification builds a fresh
     * engine instead of trusting one that sat idle or survived a
     * background cleanup.
     */
    private fun shutdownEngine() {
        engineGeneration += 1
        initTimeout?.let { mainHandler.removeCallbacks(it) }
        initTimeout = null
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
        try {
            tts?.shutdown()
        } catch (e: Exception) {
            // Already dead; nothing to shut down.
        }
        tts = null
        ttsReady = false
    }

    /**
     * Queue fully spoken or stopped: shut the engine down now.
     * While anything is speaking or queued it stays up.
     */
    private fun shutdownEngineIfIdle() {
        if (!Logic.shouldShutdownEngine(queue.isEmpty(), current != null)) {
            return
        }
        _speakingState.value = false
        onSpeakingEnded()
        shutdownEngine()
        ttsInitAttempts = 0
    }

    /**
     * The engine is suspect (failed before starting, errored after
     * starting, or wedged): shut it down and build a fresh one for
     * whatever is queued, in the same order. Nothing queued means
     * no rebuild; the next notification creates the engine.
     */
    private fun rebuildEngineAndContinue() {
        shutdownEngine()
        val ctx = appContext
        if (ctx != null && queue.isNotEmpty()) {
            _speakingState.value = true
            ensureTts(ctx)
        } else {
            shutdownEngineIfIdle()
        }
    }

    /**
     * Engine failed to initialise (or init never answered). Retry a
     * few times before reporting the queued items as failed, so a
     * flaky engine does not silently swallow notifications.
     */
    @Synchronized
    private fun onInitFailure() {
        // Remember the engine list from the dying engine so the
        // retry can fall back to another installed engine.
        runCatching {
            tts?.let { dying ->
                if (knownEnginePackages.isEmpty()) {
                    knownEnginePackages = dying.engines.map { it.name }
                }
                if (defaultEnginePackage == null) {
                    defaultEnginePackage = dying.defaultEngine
                }
            }
        }
        shutdownEngine()
        val ctx = appContext
        if (ctx != null && (queue.isNotEmpty() || current != null) &&
            ttsInitAttempts < MAX_INIT_ATTEMPTS
        ) {
            ttsInitAttempts += 1
            // Second try goes to an alternate engine when one
            // exists; the default engine may be the broken part.
            if (pendingEnginePackage == null) {
                pendingEnginePackage = alternateEnginePackage()
            }
            mainHandler.postDelayed(
                {
                    synchronized(this) {
                        // Stopped while waiting: do not resurrect an
                        // idle engine nobody asked for.
                        if (queue.isNotEmpty() || current != null) {
                            appContext?.let { ensureTts(it) }
                        }
                    }
                },
                INIT_RETRY_DELAY_MS * ttsInitAttempts
            )
            return
        }
        ttsInitAttempts = 0
        triedEnginePackages.clear()
        lastFailureDetail = "语音引擎启动失败"
        Log.e(TAG, "tts init failed after retries")
        // The engine never initialised. That is a plain failure,
        // not proof of a missing Chinese voice.
        failAll()
    }

    /**
     * Nothing queued can be spoken because the engine never
     * initialised. Everything waiting is reported failed, and the
     * engine is shut down so the next attempt starts afresh.
     */
    @Synchronized
    private fun failAll() {
        shutdownEngine()
        val item = current
        current = null
        currentUtteranceId = null
        currentStarted = false
        val queued = queue.toList()
        queue.clear()
        _speakingState.value = false
        onSpeakingEnded()
        item?.let { invokeOnResult(it, Outcome.FAILED) }
        queued.forEach { invokeOnResult(it, Outcome.FAILED) }
        shutdownEngineIfIdle()
    }

    // ---- Speaking state machine ----

    @Synchronized
    private fun speakNext() {
        val ctx = appContext ?: return
        if (current != null) return
        if (queue.isEmpty()) {
            // Fully spoken or stopped: the engine goes away now,
            // however it got here.
            shutdownEngineIfIdle()
            return
        }
        val engine = tts
        if (engine == null) {
            // Rebuild was requested but no engine exists yet.
            ensureTts(ctx)
            return
        }
        if (!ttsReady) return // init callback speaks next
        // Queue head gates, in order: expiry, call state, and the
        // pre-start recheck (quiet hours / DND / silent / volume /
        // master may all have changed while it waited). Ordinary
        // items are held through ringing and calls, never dropped
        // for them; a call announcement whose ringing already
        // ended is dropped, never announced late.
        while (true) {
            val head = queue.firstOrNull() ?: break
            val nowElapsed = SystemClock.elapsedRealtime()
            if (Logic.isQueueItemExpired(
                    head.enqueuedAtMs, nowElapsed,
                    head.actuallyHeldForCall
                )
            ) {
                invokeOnDropped(queue.removeFirst(), "排队太久，已过期")
                continue
            }
            val mode = effectiveAudioMode(ctx)
            if (head.isCallAnnouncement) {
                // Re-judged now, not frozen at enqueue: answered
                // while queued (timer showing / full-screen
                // intent gone / notification gone or stale) drops
                // here instead of announcing into the call.
                val voipOk =
                    mode == Logic.AUDIO_MODE_IN_COMMUNICATION &&
                        voipStillIncoming(head)
                if (!Logic.isRingingAudioMode(mode) && !voipOk) {
                    invokeOnDropped(queue.removeFirst(), "来电已结束")
                    continue
                }
            } else if (Logic.isCallAudioMode(mode)) {
                if (head.holdForCall || head.notificationKey != null) {
                    head.holdForCall = true
                    // The gate really holds the queue now: long
                    // expiry tier for everything waiting behind
                    // the call, not just the head.
                    markQueueHeldForCall()
                    _speakingState.value = true
                    startCallPoll()
                    return
                }
                invokeOnResult(queue.removeFirst(), Outcome.STOPPED)
                continue
            }
            val recheckReason = try {
                head.recheck?.invoke()
            } catch (e: Exception) {
                // Fail closed: a recheck that blew up has not
                // cleared quiet hours / DND / master switch, so
                // speaking anyway could read aloud exactly what
                // those switches exist to silence. Drop with a
                // visible reason instead of guessing null.
                Log.w(TAG, "pre-start recheck failed", e)
                "开念前复查出错"
            }
            if (recheckReason != null) {
                invokeOnDropped(queue.removeFirst(), recheckReason)
                continue
            }
            break
        }
        val next = queue.removeFirstOrNull()
        if (next == null) {
            shutdownEngineIfIdle()
            return
        }
        current = next
        currentStarted = false
        _speakingState.value = true
        utteranceStartedAt = SystemClock.elapsedRealtime()
        utteranceCounter += 1
        val utteranceId = "dustspeak-$utteranceCounter"
        currentUtteranceId = utteranceId
        val generation = engineGeneration
        syncListeners(ctx)
        startCallPoll()
        // Watchdog: generous per-character allowance, so a callback
        // that never arrives cannot wedge the queue forever.
        val timeout = (WATCHDOG_BASE_MS +
            next.text.length * WATCHDOG_PER_CHAR_MS)
            .coerceAtMost(WATCHDOG_MAX_MS)
        mainHandler.removeCallbacks(watchdog)
        mainHandler.postDelayed(watchdog, timeout)
        // Start timeout: no onStart within about 5 seconds means
        // the engine accepted the utterance and swallowed it (the
        // idle / background-cleanup failure). Rebuild and retry.
        val startCheck = Runnable {
            synchronized(this) { onStartTimeout(generation, utteranceId) }
        }
        startTimeout = startCheck
        mainHandler.postDelayed(startCheck, START_TIMEOUT_MS)
        val result = try {
            engine.speak(next.text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (e: Exception) {
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.ERROR) {
            onPreStartFailure(next, speakOrErrorFailed = true)
        }
    }

    @Synchronized
    private fun onUtteranceStarted(generation: Int, utteranceId: String?) {
        if (!Logic.isCurrentEngineCallback(
                generation, engineGeneration, utteranceId, currentUtteranceId
            )
        ) {
            return
        }
        currentStarted = true
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
    }

    @Synchronized
    private fun onStartTimeout(generation: Int, utteranceId: String) {
        if (!Logic.isCurrentEngineCallback(
                generation, engineGeneration, utteranceId, currentUtteranceId
            ) || currentStarted
        ) {
            return
        }
        val item = current ?: return
        // No onStart is a swallowed utterance, not proof of a
        // missing Chinese voice.
        onPreStartFailure(item, speakOrErrorFailed = false)
    }

    /**
     * Name a speaking failure: only a speak() ERROR / onError with
     * no Chinese voice detected is blamed on the missing voice.
     * Timeouts and watchdog expiries stay plain failures.
     */
    private fun failureOutcome(speakOrErrorFailed: Boolean): Outcome =
        if (Logic.isNoChineseVoiceFailure(
                chineseVoiceDetected, speakOrErrorFailed
            )
        ) {
            Outcome.FAILED_NO_CHINESE_VOICE
        } else {
            Outcome.FAILED
        }

    /**
     * The current utterance failed before it started speaking:
     * speak() returned ERROR, onError arrived before onStart, or
     * onStart never came. Shut the engine down, build a fresh one
     * and speak the same item once more, ahead of everything queued
     * behind it. A second pre-start failure (or one after it had
     * started) is reported failed, named by [failureOutcome].
     */
    @Synchronized
    private fun onPreStartFailure(item: Item, speakOrErrorFailed: Boolean) {
        if (current !== item) return
        val action = Logic.preStartFailureAction(currentStarted, item.retried)
        current = null
        currentUtteranceId = null
        currentStarted = false
        mainHandler.removeCallbacks(watchdog)
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
        if (action == Logic.PreStartFailureAction.RETRY_ONCE) {
            item.retried = true
            if (!chineseVoiceDetected && pendingEnginePackage == null) {
                pendingEnginePackage = alternateEnginePackage()
            }
            insertQueued(item)
            _speakingState.value = true
            rebuildEngineAndContinue()
        } else {
            if (queue.isEmpty()) {
                _speakingState.value = false
                onSpeakingEnded()
            }
            invokeOnResult(item, failureOutcome(speakOrErrorFailed))
            rebuildEngineAndContinue()
        }
    }

    @Synchronized
    private fun onUtteranceFinished(
        generation: Int,
        utteranceId: String?,
        outcome: Outcome
    ) {
        // Ignore late callbacks from a shut-down engine or an
        // utterance that was already stopped or replaced; they must
        // not kill the current one.
        if (!Logic.isCurrentEngineCallback(
                generation, engineGeneration, utteranceId, currentUtteranceId
            )
        ) {
            return
        }
        val item = current ?: return
        if (outcome == Outcome.FAILED && !currentStarted) {
            onPreStartFailure(item, speakOrErrorFailed = true)
            return
        }
        // onError after it started: same naming rule.
        finishCurrent(
            if (outcome == Outcome.FAILED) {
                failureOutcome(speakOrErrorFailed = true)
            } else {
                outcome
            },
            stopEngine = false
        )
        if (outcome == Outcome.FAILED) {
            // Error after it had started: never repeated, and the
            // engine is suspect, so rebuild before the next item
            // (or shut down when nothing is queued).
            rebuildEngineAndContinue()
        } else {
            // Next item keeps this engine; an empty queue shuts it
            // down inside speakNext.
            speakNext()
        }
    }

    @Synchronized
    private fun onWatchdogTimeout() {
        val item = current ?: return
        if (!currentStarted) {
            onPreStartFailure(item, speakOrErrorFailed = false)
            return
        }
        finishCurrent(Outcome.FAILED, stopEngine = true)
        // No callback at all: the engine is wedged. Rebuild it, then
        // carry on with whatever is queued behind.
        rebuildEngineAndContinue()
    }

    /**
     * End the current utterance exactly once. The utterance id is
     * invalidated first, so the stop() below cannot re-enter through
     * a late done/error callback. Shutting the engine down when the
     * queue runs dry is the caller's job (speakNext / stopAll /
     * rebuild), so a preempting call announcement can reuse it.
     */
    private fun finishCurrent(outcome: Outcome, stopEngine: Boolean) {
        val item = current ?: return
        current = null
        currentUtteranceId = null
        currentStarted = false
        mainHandler.removeCallbacks(watchdog)
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
        if (stopEngine) {
            try {
                tts?.stop()
            } catch (e: Exception) {
                // Engine already gone.
            }
        }
        if (queue.isEmpty()) {
            _speakingState.value = false
            onSpeakingEnded()
        }
        invokeOnResult(item, outcome)
    }

    // ---- Listeners that live only while speaking ----

    private fun syncListeners(ctx: Context) {
        val manager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager = manager

        // Duck other audio while speaking, if enabled. Ducking does
        // not change the stream volume index, so it cannot trip the
        // volume-change stop below.
        if (Prefs.duckMusic(ctx)) {
            if (focusRequest == null) {
                val request = AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(audioAttributes)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest = request
                manager.requestAudioFocus(request)
            }
        } else {
            abandonFocus()
        }

        if (Prefs.shakeStop(ctx)) startShakeListener(ctx) else stopShakeListener()
        if (Prefs.volumeStop(ctx)) {
            startVolumeObserver(ctx, manager)
            // Re-baseline at the start of every utterance (and on
            // refresh): the press that stopped the previous item
            // changed the volume, and that new level is the normal
            // one for the queued item behind it. Without this, the
            // next observer callback would stop the queued item too.
            baselineVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        } else {
            stopVolumeObserver()
        }
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        audioManager?.abandonAudioFocusRequest(request)
        focusRequest = null
    }

    private fun startCallPoll() {
        mainHandler.removeCallbacks(callPoll)
        mainHandler.postDelayed(callPoll, CALL_POLL_MS)
    }

    private fun onSpeakingEnded() {
        mainHandler.removeCallbacks(watchdog)
        startTimeout?.let { mainHandler.removeCallbacks(it) }
        startTimeout = null
        mainHandler.removeCallbacks(callPoll)
        stopShakeListener()
        stopVolumeObserver()
        abandonFocus()
    }

    // ---- Shake to stop (same jerk formula as the original) ----

    private val shakeListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onSensorChanged(event: SensorEvent) {
            val ctx = appContext ?: return
            // Also while the engine rebuilds between utterances:
            // shake still stops the next queued item.
            if ((current == null && isQueueEmpty()) || !Prefs.shakeStop(ctx)) return
            // Grace period: picking the phone up as the utterance
            // starts must not stop it instantly.
            if (current != null &&
                SystemClock.elapsedRealtime() - utteranceStartedAt < SHAKE_GRACE_MS
            ) {
                accelLast = 0f
                return
            }
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            accelCurrent = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
            val jerk = if (accelLast != 0f) abs(accelCurrent - accelLast) * 10 else 0f
            val threshold = Logic.shakeThresholdForSensitivity(Prefs.shakeSensitivity(ctx))
            if (jerk >= threshold &&
                Logic.shouldAcceptShake(
                    SystemClock.elapsedRealtime(), lastShakeStopAtMs
                )
            ) {
                lastShakeStopAtMs = SystemClock.elapsedRealtime()
                accelLast = 0f
                stopCurrent()
                return
            }
            accelLast = accelCurrent
        }
    }

    private fun startShakeListener(ctx: Context) {
        if (sensorManager != null) return
        val manager = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        accelCurrent = 0f
        accelLast = 0f
        sensorManager = manager
        manager.registerListener(shakeListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopShakeListener() {
        sensorManager?.unregisterListener(shakeListener)
        sensorManager = null
        accelCurrent = 0f
        accelLast = 0f
    }

    // ---- Volume-change to stop (no key interception) ----

    private fun startVolumeObserver(ctx: Context, manager: AudioManager) {
        if (volumeObserver != null) return
        baselineVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                val context = appContext ?: return
                // Also while rebuilding: a volume press stops the
                // next queued item instead of letting it speak.
                if ((current == null && isQueueEmpty()) ||
                    !Prefs.volumeStop(context)
                ) {
                    return
                }
                val currentVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (Logic.volumeChanged(baselineVolume, currentVolume)) {
                    // Record the new level before stopping, so the
                    // queued next item is not stopped by this same
                    // press when its own callbacks arrive.
                    baselineVolume = currentVolume
                    stopCurrent()
                }
            }
        }
        volumeObserver = observer
        ctx.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            observer
        )
    }

    private fun stopVolumeObserver() {
        val ctx = appContext
        val observer = volumeObserver
        if (ctx != null && observer != null) {
            ctx.contentResolver.unregisterContentObserver(observer)
        }
        volumeObserver = null
        baselineVolume = -1
    }

    private const val MAX_QUEUE = 20
    private const val MAX_INIT_ATTEMPTS = 3
    private const val INIT_TIMEOUT_MS = 10_000L
    private const val START_TIMEOUT_MS = 5_000L
    private const val INIT_RETRY_DELAY_MS = 1_000L
    private const val WATCHDOG_BASE_MS = 10_000L
    private const val WATCHDOG_PER_CHAR_MS = 600L
    private const val WATCHDOG_MAX_MS = 120_000L
    private const val SHAKE_GRACE_MS = 800L
    private const val CALL_POLL_MS = 500L
}
