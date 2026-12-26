package com.dustan.skipread.speak

/**
 * Pure decision logic for DustSkip, kept free of Android types so it can be
 * unit tested on the JVM. Behaviour follows the original Voice Notify
 * (Apache-2.0, Copyright 2011-2025 Mark Injerd) notification-reading rules,
 * reduced to the settings DustSkip keeps.
 */
object Logic {

    enum class HomeStatusLine { PERMISSION_OFF, MUTE_REASON, KEEP_ALIVE_HINT }

    /**
     * Home bottom line: permission off keeps the amber reopen-guide
     * line; a current mute reason always wins; otherwise (permission
     * on, nothing blocking speech) the line points at the keep-alive
     * guide, since a phone killing the app in the background is the
     * usual reason it "老不念".
     */
    fun homeStatusLine(
        permissionGranted: Boolean,
        muteReason: String?
    ): HomeStatusLine = when {
        !permissionGranted -> HomeStatusLine.PERMISSION_OFF
        !muteReason.isNullOrEmpty() -> HomeStatusLine.MUTE_REASON
        else -> HomeStatusLine.KEEP_ALIVE_HINT
    }

    /**
     * The keep-alive guide auto-pops exactly once, right after the
     * first completed permission guide (the all-done card queues it
     * via [autoPending]). Never stacked over the celebration card,
     * the guide itself or an update card, and never again once
     * [autoShown] is marked. Users who finished setup before this
     * existed have no pending flag, so they are never auto-popped.
     */
    fun shouldAutoShowKeepAlive(
        autoShown: Boolean,
        autoPending: Boolean,
        onHome: Boolean,
        celebrateShowing: Boolean,
        keepAliveShowing: Boolean,
        updateShowing: Boolean
    ): Boolean =
        !autoShown && autoPending && onHome &&
            !celebrateShowing && !keepAliveShowing && !updateShowing

    // ---- Notification-bar switch (通知栏开关) ----

    enum class NotificationSwitchAction { POST, CANCEL }

    /**
     * The switch decides whether the ongoing notification exists at
     * all: on posts it (and keeps it, paused or not), off cancels
     * it. The master switch only changes its wording, never whether
     * it is there.
     */
    fun notificationSwitchAction(switchOn: Boolean): NotificationSwitchAction =
        if (switchOn) NotificationSwitchAction.POST
        else NotificationSwitchAction.CANCEL

    enum class NotificationSwitchMode { FOREGROUND, PLAIN, CANCEL }

    /**
     * How the switch notification is shown. On + listener service
     * running: as that service's foreground notification, which the
     * system guarantees to show in the shade (a plain notification
     * gets hidden on vivo). On but service not running yet: plain
     * for now, upgraded to foreground when the listener connects.
     * Off: cancel and stop foreground; never start foreground.
     */
    fun notificationSwitchMode(
        switchOn: Boolean,
        serviceRunning: Boolean
    ): NotificationSwitchMode = when {
        !switchOn -> NotificationSwitchMode.CANCEL
        serviceRunning -> NotificationSwitchMode.FOREGROUND
        else -> NotificationSwitchMode.PLAIN
    }

    /** Content line and button label for the ongoing notification,
     *  following the master switch. */
    fun notificationSwitchText(masterEnabled: Boolean): Pair<String, String> =
        if (masterEnabled) "朗读中" to "暂停朗读"
        else "已暂停" to "继续朗读"

    /** Theme mode: 0 follow system, 1 light, 2 dark. */
    fun resolveDarkTheme(themeMode: Int, systemDark: Boolean): Boolean =
        when (themeMode) {
            1 -> false
            2 -> true
            else -> systemDark
        }

    /** Shake sensitivity mapping kept from DustSkip / Voice Notify.
     *  DustSkip's middle setting is sensitivity 80 (threshold 20):
     *  one deliberate shake stops speech, low/high are unchanged. */
    fun shakeThresholdForSensitivity(sensitivity: Int): Int =
        (100 - sensitivity).coerceIn(15, 100)

    /** DustSkip exposes shake strength as low / medium / high. */
    fun shakeSensitivityForLevel(level: Int): Int = when (level) {
        0 -> 40   // low: threshold 60, hard to trigger by accident
        2 -> 85   // high: threshold 15
        else -> 80 // medium: threshold 20, one shake stops
    }

    fun shakeThresholdForLevel(level: Int): Int =
        shakeThresholdForSensitivity(shakeSensitivityForLevel(level))

    /** Repeat window: identical notifications re-spoken after 30s. */
    const val REPEAT_WINDOW_MS = 30_000L

    /** Recent notifications (and repeat-tracking records) are kept
     *  for 24 hours only, newest first, capped. */
    const val HISTORY_RETENTION_MS = 24L * 60 * 60 * 1000
    const val HISTORY_MAX_ENTRIES = 50

    /**
     * Drop records older than 24 hours and cap the count. A record
     * exactly 24 hours old is still kept; one millisecond older is
     * deleted. [items] is newest first; order is preserved.
     */
    fun <T> pruneRecentRecords(
        items: List<T>,
        nowMillis: Long,
        maxEntries: Int,
        atMillis: (T) -> Long
    ): List<T> = items
        .filter { atMillis(it) >= nowMillis - HISTORY_RETENTION_MS }
        .take(maxEntries)

    /** Volume-stop trigger: any change from the latest baseline. */
    fun volumeChanged(baseline: Int, current: Int): Boolean =
        baseline >= 0 && current != baseline

    // AudioManager mode values, mirrored as ints so this stays pure.
    const val AUDIO_MODE_RINGTONE = 1
    const val AUDIO_MODE_IN_CALL = 2
    const val AUDIO_MODE_IN_COMMUNICATION = 3

    /** Ringing counts as a call: stay quiet and stop current speech. */
    fun isCallAudioMode(mode: Int): Boolean =
        mode == AUDIO_MODE_RINGTONE || mode == AUDIO_MODE_IN_CALL ||
            mode == AUDIO_MODE_IN_COMMUNICATION

    fun isRingingAudioMode(mode: Int): Boolean =
        mode == AUDIO_MODE_RINGTONE

    /** Answered call (handset or VoIP): everything stops. */
    fun isAnsweredCallAudioMode(mode: Int): Boolean =
        mode == AUDIO_MODE_IN_CALL || mode == AUDIO_MODE_IN_COMMUNICATION

    /** Notification category for incoming calls (CATEGORY_CALL). */
    fun isCallCategory(category: String?): Boolean = category == "call"

    /**
     * Whether an utterance may start in this audio mode. While the
     * phone is ringing only the incoming-call announcement itself may
     * speak; once the call is answered nothing may.
     */
    fun canSpeakInAudioMode(mode: Int, isCallAnnouncement: Boolean): Boolean =
        when {
            isAnsweredCallAudioMode(mode) -> false
            isRingingAudioMode(mode) -> isCallAnnouncement
            else -> true
        }

    /**
     * Whether speech already under way must stop for this audio mode.
     * Ringing stops ordinary speech but never the call announcement;
     * an answered call stops everything, announcement included.
     */
    fun shouldStopForAudioMode(mode: Int, isCallAnnouncement: Boolean): Boolean =
        !canSpeakInAudioMode(mode, isCallAnnouncement)

    /**
     * Whether a queued item must be dropped instead of started now.
     * On top of [canSpeakInAudioMode]: a call announcement is only
     * spoken while the phone is actually ringing. If ringing ended
     * while it waited (engine rebuilding, queue ahead of it), it is
     * dropped, never announced late.
     */
    fun shouldDropQueuedItem(mode: Int, isCallAnnouncement: Boolean): Boolean =
        !canSpeakInAudioMode(mode, isCallAnnouncement) ||
            (isCallAnnouncement && !isRingingAudioMode(mode))

    enum class PreStartFailureAction { RETRY_ONCE, FAIL }

    /**
     * An utterance that failed before it started speaking (speak()
     * returned ERROR, onError before onStart, or no onStart within
     * the start timeout) is spoken once more on a rebuilt engine.
     * Once it has started, or after that one retry, it fails.
     */
    fun preStartFailureAction(
        started: Boolean,
        alreadyRetried: Boolean
    ): PreStartFailureAction =
        if (!started && !alreadyRetried) {
            PreStartFailureAction.RETRY_ONCE
        } else {
            PreStartFailureAction.FAIL
        }

    /**
     * The TTS engine is shut down as soon as nothing is speaking and
     * nothing is queued, and recreated for the next notification.
     * An engine kept alive across idle time or a background cleanup
     * is exactly the one that swallows the first notification.
     */
    fun shouldShutdownEngine(queueEmpty: Boolean, hasCurrent: Boolean): Boolean =
        queueEmpty && !hasCurrent

    /**
     * A callback only counts when it comes from the current engine
     * generation and, for utterance callbacks, the current utterance.
     * Late callbacks from a shut-down engine are ignored.
     */
    fun isCurrentEngineCallback(
        callbackGeneration: Int,
        currentGeneration: Int,
        callbackUtteranceId: String?,
        currentUtteranceId: String?
    ): Boolean =
        callbackGeneration == currentGeneration &&
            callbackUtteranceId != null &&
            callbackUtteranceId == currentUtteranceId

    /**
     * Incoming-call announcement: who is calling, once. The caller is
     * the notification title; the body is usually a generic label
     * ("来电", "语音通话") and is only used when there is no title.
     */
    fun composeCallSpeech(appLabel: String, title: String, body: String): String {
        val caller = cleanSpeechText(title)
        val label = cleanSpeechText(body)
        return when {
            caller.isNotEmpty() -> "$appLabel，${caller}来电"
            label.isNotEmpty() -> "$appLabel，$label"
            else -> "$appLabel 来电"
        }
    }

    enum class ListenerRecovery { NONE, REBIND, TOGGLE_COMPONENT }

    /**
     * On returning to the app with access granted but the listener
     * disconnected: first ask for a rebind; if that already failed,
     * toggle the service component off and on.
     */
    fun listenerRecovery(
        accessGranted: Boolean,
        connected: Boolean,
        rebindAlreadyTried: Boolean
    ): ListenerRecovery = when {
        !accessGranted || connected -> ListenerRecovery.NONE
        rebindAlreadyTried -> ListenerRecovery.TOGGLE_COMPONENT
        else -> ListenerRecovery.REBIND
    }

    /**
     * A group summary duplicates its children. Skip it when a child
     * is present (whatever the setting), or when the user turned on
     * "合并通知不念". A lone summary follows the setting as before.
     */
    fun shouldSkipGroupSummary(
        isGroupSummary: Boolean,
        skipSetting: Boolean,
        hasChildInGroup: Boolean
    ): Boolean = isGroupSummary && (hasChildInGroup || skipSetting)

    /** True when [minuteOfDay] falls inside the quiet window, which may wrap
     *  past midnight (for example 22:00 to 07:00). */
    fun inQuietTime(minuteOfDay: Int, startMinute: Int, endMinute: Int): Boolean {
        if (startMinute == endMinute) return false
        return if (startMinute < endMinute) {
            minuteOfDay in startMinute until endMinute
        } else {
            minuteOfDay >= startMinute || minuteOfDay < endMinute
        }
    }

    /**
     * Split on commas / semicolons / newlines only, so an English phrase
     * such as "limited offer" stays one entry instead of two words.
     */
    fun parseIgnoreWords(raw: String): List<String> =
        raw.split(',', '，', '\n', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /**
     * ASCII words/phrases must match on word boundaries (so "ad" does
     * not hit "download"); CJK entries match as substrings, since
     * Chinese text has no word boundaries to anchor on.
     */
    fun containsIgnoreWord(text: String, words: List<String>): Boolean =
        words.any { word ->
            if (word.all { it.code < 128 }) {
                val pattern = Regex(
                    "(?<![A-Za-z0-9])" + Regex.escape(word) + "(?![A-Za-z0-9])",
                    RegexOption.IGNORE_CASE
                )
                pattern.containsMatchIn(text)
            } else {
                text.contains(word, ignoreCase = true)
            }
        }

    /** True when the quiet window is usable (start != end). */
    fun quietWindowValid(startMinute: Int, endMinute: Int): Boolean =
        startMinute != endMinute

    /**
     * Repeat check against the most recent spoken notifications, not
     * just the last one, so A-B-A inside the window is still a repeat.
     * [records] holds (hash, spokenAtMillis) pairs, newest first.
     */
    fun isRepeat(
        hash: Int,
        records: List<Pair<Int, Long>>,
        nowMillis: Long,
        windowMillis: Long
    ): Boolean = records.any { (h, at) ->
        h == hash && nowMillis - at in 0..windowMillis
    }

    /**
     * Ongoing / progress notifications (downloads, music transport,
     * navigation) update themselves constantly; speaking every update
     * is noise. Plain ongoing notifications without progress or a
     * progress-like category are left alone.
     */
    fun isProgressLike(
        isOngoing: Boolean,
        category: String?,
        hasProgress: Boolean
    ): Boolean {
        if (hasProgress) return true
        if (!isOngoing) return false
        return category == "progress" || category == "transport" ||
            category == "service" || category == "navigation"
    }

    // TextToSpeech.setLanguage results, mirrored as ints so this
    // stays pure: LANG_AVAILABLE and above mean the language can be
    // spoken; LANG_MISSING_DATA / LANG_NOT_SUPPORTED are negative.
    const val LANG_AVAILABLE = 0
    const val LANG_MISSING_DATA = -1
    const val LANG_NOT_SUPPORTED = -2

    /**
     * Does the current engine have a Chinese voice? Any setLanguage
     * attempt (Simplified Chinese, Chinese, zh-CN) returning
     * LANG_AVAILABLE or above counts, and so does a zh entry in the
     * engine's available languages. Detection is deliberately
     * generous: a false "no Chinese" must never stop speech, it
     * only names the reason if speaking then actually fails.
     */
    fun hasChineseVoice(
        setLanguageResults: List<Int>,
        availableLanguageCodes: Collection<String>
    ): Boolean =
        setLanguageResults.any { it >= LANG_AVAILABLE } ||
            availableLanguageCodes.any { it.equals("zh", ignoreCase = true) }

    /**
     * A failure is only blamed on a missing Chinese voice when
     * speaking itself failed (speak() returned ERROR or onError
     * arrived) and no Chinese voice was detected. No Chinese voice
     * on its own is never a failure: speech is attempted with the
     * phone's default voice anyway.
     */
    fun isNoChineseVoiceFailure(
        chineseVoiceDetected: Boolean,
        speakOrErrorFailed: Boolean
    ): Boolean = speakOrErrorFailed && !chineseVoiceDetected

    /**
     * Make notification text speakable, without touching the
     * original kept in recent notifications:
     * - a leading "[N条]" count is dropped;
     * - a web address is read as "链接", not spelled out;
     * - emoji are not read;
     * - a run of the same punctuation collapses to one.
     * Everything else is left exactly as written.
     */
    fun cleanSpeechText(text: String): String {
        var cleaned = text.trim()
        cleaned = cleaned.replace(LEADING_COUNT, "").trim()
        cleaned = cleaned.replace(URL_PATTERN, "链接")
        cleaned = buildString {
            var i = 0
            while (i < cleaned.length) {
                val codePoint = cleaned.codePointAt(i)
                if (!isEmojiCodePoint(codePoint)) {
                    appendCodePoint(codePoint)
                }
                i += Character.charCount(codePoint)
            }
        }
        cleaned = cleaned.replace(REPEATED_PUNCTUATION) { it.value.first().toString() }
        cleaned = cleaned.replace(WHITESPACE_RUN, " ")
        cleaned = cleaned.replace(SPACE_BEFORE_PUNCTUATION, "$1")
        return cleaned.trim()
    }

    private val LEADING_COUNT =
        Regex("""^(?:(?:\[|［)\s*\d+\s*条\s*(?:\]|］)\s*)+""")
    private val URL_PATTERN = Regex(
        """https?://[^\s，。、；：！？）】》」』"'“”‘’]+""",
        RegexOption.IGNORE_CASE
    )
    private val REPEATED_PUNCTUATION =
        Regex("""([。！？，、；：,.!?;:…·~～])\1+""")
    private val WHITESPACE_RUN = Regex("""\s+""")
    private val SPACE_BEFORE_PUNCTUATION =
        Regex("""\s+([，。！？、；：,.!?;:])""")

    private fun isEmojiCodePoint(codePoint: Int): Boolean =
        codePoint in 0x1F000..0x1FAFF || // pictographs, faces, flags, skin tones
            codePoint in 0x2600..0x27BF || // misc symbols and dingbats
            codePoint in 0x2300..0x23FF || // watch, hourglass, media symbols
            codePoint in 0x2B00..0x2BFF || // stars and arrows
            codePoint == 0xFE0F || // variation selector
            codePoint == 0x200D || // zero-width joiner
            codePoint == 0x20E3 // combining enclosing keycap

    /** Truncate by code points so emoji are never cut in half. */
    fun truncateSpeech(text: String, maxLength: Int): String {
        if (maxLength <= 0) return text
        val count = text.codePointCount(0, text.length)
        if (count <= maxLength) return text
        if (maxLength == 1) return "…"
        val end = text.offsetByCodePoints(0, maxLength - 1)
        return text.substring(0, end) + "…"
    }

    /**
     * Compose the sentence to speak.
     * @param mode 0 = full content, 1 = only who sent it
     * @param maxLength 0 = no limit, otherwise cap the message content
     *  (app name and sender do not count toward the limit)
     */
    fun composeSpeech(
        appLabel: String,
        title: String,
        body: String,
        mode: Int,
        maxLength: Int
    ): String {
        val cleanTitle = cleanSpeechText(title)
        val cleanBody = cleanSpeechText(body)
        if (mode == 1) {
            return if (cleanTitle.isNotEmpty()) {
                "$appLabel，${cleanTitle}发来消息"
            } else {
                "$appLabel 发来通知"
            }
        }
        // The length limit counts message content only, never the
        // app name or the sender. With no body, the title itself is
        // the content, so it is the part that gets truncated.
        val parts = mutableListOf(appLabel)
        when {
            cleanBody.isNotEmpty() && cleanBody != cleanTitle -> {
                if (cleanTitle.isNotEmpty()) parts += cleanTitle
                parts += truncateSpeech(cleanBody, maxLength)
            }
            cleanBody.isNotEmpty() -> parts += truncateSpeech(cleanBody, maxLength)
            cleanTitle.isNotEmpty() -> parts += truncateSpeech(cleanTitle, maxLength)
        }
        return parts.joinToString("。")
    }

    /**
     * Compare dotted version numbers ("1.0.0", "v1.0.1", "1.2").
     * A leading v/V is ignored, missing parts count as 0, and any
     * non-numeric tail on a part (for example "1.0.0-beta") is cut.
     * Returns negative / zero / positive like [Comparable.compareTo].
     */
    fun compareVersions(a: String, b: String): Int {
        fun parts(version: String): List<Int> =
            version.trim().removePrefix("v").removePrefix("V")
                .split('.')
                .map { part ->
                    part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                }
        val left = parts(a)
        val right = parts(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    /** True when [remote] is strictly newer than [current]. */
    fun isNewerVersion(remote: String, current: String): Boolean =
        compareVersions(remote, current) > 0

    // ---- Announced incoming calls ----

    /** An announced call key blocks re-announcing for this long;
     *  after that, a missed onNotificationRemoved cannot silence
     *  a later call that reuses the key. */
    const val ANNOUNCED_CALL_TTL_MS = 2L * 60 * 1000

    /** True when [key] was announced recently enough to still
     *  count as the same incoming call. */
    fun isCallAnnounced(
        announcedAt: Map<String, Long>,
        key: String,
        now: Long,
        ttlMs: Long = ANNOUNCED_CALL_TTL_MS
    ): Boolean {
        val at = announcedAt[key] ?: return false
        return now - at in 0 until ttlMs
    }

    /**
     * Keep only announced keys that are still active notifications
     * and not expired. Run when the listener (re)connects, so keys
     * from calls that ended while disconnected are forgotten.
     */
    fun pruneAnnouncedCallKeys(
        announcedAt: Map<String, Long>,
        activeKeys: Set<String>,
        now: Long,
        ttlMs: Long = ANNOUNCED_CALL_TTL_MS
    ): Map<String, Long> = announcedAt.filter { (key, at) ->
        key in activeKeys && now - at in 0 until ttlMs
    }

    // ---- Stopping speech ----

    /**
     * Pop only the queue head (the item that would speak next),
     * leaving everything queued behind it untouched. Used when
     * stopping while the engine is rebuilding and nothing is
     * current yet: one tap / volume press / shake stops one item,
     * never the whole queue.
     */
    fun <T> popQueueHead(queue: ArrayDeque<T>): T? =
        if (queue.isEmpty()) null else queue.removeFirst()

    /** Inputs for one notification decision. */
    data class Input(
        val masterEnabled: Boolean,
        val appSelected: Boolean,
        val isGroupSummary: Boolean,
        val skipGroupSummary: Boolean,
        val quietEnabled: Boolean,
        val inQuietWindow: Boolean,
        val screenOnSpeak: Boolean,
        val screenInteractiveAndUnlocked: Boolean,
        val silentNoSpeak: Boolean,
        val ringerSilentOrVibrate: Boolean,
        val inCall: Boolean,
        val hasIgnoreWord: Boolean,
        val dedupeEnabled: Boolean,
        val isRepeat: Boolean,
        val hasContent: Boolean,
        val isProgressLike: Boolean = false,
        val groupHasChildren: Boolean = false,
        val mediaVolumeZero: Boolean = false,
        val doNotDisturb: Boolean = false,
        /** "勿扰时不念" switch; off means DND does not block speech. */
        val dndNoSpeak: Boolean = true,
        /** Category CALL: exempt from the ringing state only. */
        val isCallNotification: Boolean = false,
        /** Phone is ringing (MODE_RINGTONE), call not answered yet. */
        val ringing: Boolean = false
    )

    /** Returns null when the notification should be spoken, otherwise the
     *  Simplified Chinese reason shown in the recent-notifications list. */
    fun ignoreReason(input: Input): String? = when {
        !input.masterEnabled -> "总开关已暂停"
        !input.appSelected -> "不是勾选的应用"
        shouldSkipGroupSummary(
            input.isGroupSummary, input.skipGroupSummary, input.groupHasChildren
        ) -> "合并通知，已跳过"
        input.quietEnabled && input.inQuietWindow -> "夜里不打扰时段"
        input.dndNoSpeak && input.doNotDisturb -> "勿扰模式"
        input.mediaVolumeZero -> "媒体音量是 0"
        !input.screenOnSpeak && input.screenInteractiveAndUnlocked -> "亮屏时不念"
        input.silentNoSpeak && input.ringerSilentOrVibrate -> "手机静音或震动"
        // Answered call blocks everything. Ringing blocks ordinary
        // notifications, but a call notification is announced once;
        // it still passed every rule above (quiet hours, DND,
        // silent/vibrate, volume) like anything else.
        input.inCall -> "通话中"
        input.ringing && !input.isCallNotification -> "响铃中"
        input.hasIgnoreWord -> "带不想听的词"
        input.isProgressLike -> "进行中的通知，已跳过"
        input.dedupeEnabled && input.isRepeat -> "重复的通知"
        !input.hasContent -> "没有可念的内容"
        else -> null
    }

    /**
     * Home-screen layout metrics in dp/sp factors. The home screen
     * never scrolls: everything scales with the actual available
     * width/height, the circle and gaps shrink first when space is
     * tight, and the system font scale is capped so huge system
     * fonts cannot overflow the one screen.
     */
    data class HomeMetrics(
        val landscape: Boolean,
        val contentMaxWidthDp: Float,
        val scale: Float,
        /** Multiply base sp sizes by this (already font-cap adjusted). */
        val fontFactor: Float,
        val circleDp: Float,
        val rowDp: Float,
        val buttonDp: Float,
        val horizontalPadDp: Float
    )

    fun homeMetrics(widthDp: Float, heightDp: Float, systemFontScale: Float): HomeMetrics {
        val landscape = widthDp > heightDp
        val cappedFont = systemFontScale.coerceIn(0.85f, 1.15f)
        val fontAdjust = cappedFont / systemFontScale.coerceAtLeast(0.5f)
        return if (landscape) {
            // Circle left, rows right; height drives the scale.
            val scale = minOf(heightDp / 520f, widthDp / 900f).coerceIn(0.5f, 1f)
            HomeMetrics(
                landscape = true,
                contentMaxWidthDp = 760f,
                scale = scale,
                fontFactor = Math.pow(scale.toDouble(), 0.7).toFloat() * fontAdjust,
                circleDp = minOf(196f * scale, heightDp * 0.52f),
                rowDp = 64f * scale,
                buttonDp = maxOf(40f, 48f * scale),
                horizontalPadDp = 24f * scale
            )
        } else {
            val contentW = minOf(widthDp, 520f)
            val scale = minOf(contentW / 393f, heightDp / 873f).coerceIn(0.45f, 1.25f)
            val row = 72f * scale
            val button = maxOf(40f, 52f * scale)
            // Fixed height: top bar, caption, rows, button, status,
            // minimum gaps. Whatever is left goes to the circle first
            // (capped), then to elastic gaps in the UI.
            val fixed = 60f * scale + 36f * scale + row * 4 + button +
                44f * scale + 56f * scale
            val circle = minOf(204f * scale, contentW * 0.52f, heightDp - fixed)
                .coerceAtLeast(64f)
            HomeMetrics(
                landscape = false,
                contentMaxWidthDp = 520f,
                scale = scale,
                fontFactor = Math.pow(scale.toDouble(), 0.7).toFloat() * fontAdjust,
                circleDp = circle,
                rowDp = row,
                buttonDp = button,
                horizontalPadDp = 28f * scale
            )
        }
    }

    /** Portrait fixed height (everything except elastic gaps). */
    fun homePortraitFixedHeight(m: HomeMetrics): Float =
        60f * m.scale + m.circleDp + 36f * m.scale + m.rowDp * 4 +
            m.buttonDp + 44f * m.scale + 56f * m.scale
}
