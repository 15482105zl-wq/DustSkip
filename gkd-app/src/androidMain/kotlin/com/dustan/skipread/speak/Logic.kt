package com.dustan.skipread.speak

/**
 * Pure decision logic for DustSkip, kept free of Android types so it can be
 * unit tested on the JVM. Behaviour follows the original Voice Notify
 * (Apache-2.0, Copyright 2011-2025 Mark Injerd) notification-reading rules,
 * reduced to the settings DustSkip keeps.
 */
/** Shared depth budget for one SMS island held-copy
 *  retry chain: every layer of the chain consumes from
 *  the same counter (never a fresh one per layer), and a
 *  delayed re-entry that never got held does not consume
 *  at all — only [tryConsume] counts. */
class SmsIslandRetryDepth(private val maxDepth: Int) {
    var depth: Int = 0
        private set

    fun tryConsume(): Boolean {
        if (depth >= maxDepth) return false
        depth++
        return true
    }
}

object Logic {

    // ---- Notification-bar switch (通知栏开关) ----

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

    /** Shake sensitivity mapping kept from DustSkip / Voice Notify.
     *  DustSkip's middle setting is sensitivity 80 (threshold 20):
     *  one deliberate shake stops speech, low/high are unchanged. */
    fun shakeThresholdForSensitivity(sensitivity: Int): Int =
        (100 - sensitivity).coerceIn(15, 100)

    /** Repeat window: identical notifications re-spoken after 30s. */
    const val REPEAT_WINDOW_MS = 30_000L

    /** Recent notifications (and repeat-tracking records) are kept
     *  for 24 hours only, newest first, capped. */
    const val HISTORY_RETENTION_MS = 24L * 60 * 60 * 1000
    const val HISTORY_MAX_ENTRIES = 50

    /**
     * Drop records older than 24 hours and cap the count. A record
     * exactly 24 hours old is still kept; one millisecond older is
     * deleted. Sorted newest first here (stable for equal times),
     * whatever order the caller built the list in: catch-up entries
     * carry their original post time, and prepending one must not
     * let the cap evict newer records or scramble history order.
     */
    fun <T> pruneRecentRecords(
        items: List<T>,
        nowMillis: Long,
        maxEntries: Int,
        atMillis: (T) -> Long
    ): List<T> = items
        .sortedByDescending(atMillis)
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
            caller.isNotEmpty() -> "$appLabel，${speakDigits(caller)}来电"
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
     * A group summary duplicates its children only once a child
     * really carries the content: the child finished speaking
     * (or the user stopped it), not merely because a child
     * notification exists. A child still queued makes the
     * summary wait for that outcome instead of being skipped
     * for good; children that were all blocked or failed leave
     * the summary as the only carrier, so it speaks. The
     * "合并通知不念" setting still skips a count-only summary
     * outright, child outcome or not: there is nothing in it
     * worth carrying.
     */
    enum class SummarySpeakAction { SPEAK, SKIP, WAIT_FOR_CHILD }

    const val SUMMARY_WAITING_CHILD_REASON = "合并通知，等子通知念完"

    fun summarySpeakAction(
        isGroupSummary: Boolean,
        skipSetting: Boolean,
        summaryHasRealContent: Boolean,
        childPresent: Boolean,
        childSpoken: Boolean,
        childPending: Boolean,
    ): SummarySpeakAction = when {
        !isGroupSummary -> SummarySpeakAction.SPEAK
        skipSetting && !summaryHasRealContent ->
            SummarySpeakAction.SKIP
        childSpoken -> SummarySpeakAction.SKIP
        childPending -> SummarySpeakAction.WAIT_FOR_CHILD
        // Children present but none spoken or queued: every
        // child was blocked or failed, the summary carries it.
        childPresent -> SummarySpeakAction.SPEAK
        else -> SummarySpeakAction.SPEAK
    }

    fun shouldSkipGroupSummary(
        isGroupSummary: Boolean,
        skipSetting: Boolean,
        hasChildInGroup: Boolean,
        summaryHasRealContent: Boolean = false
    ): Boolean = summarySpeakAction(
        isGroupSummary, skipSetting, summaryHasRealContent,
        childPresent = hasChildInGroup,
        // Legacy form: "has child" meant the child carries it.
        childSpoken = hasChildInGroup,
        childPending = false,
    ) == SummarySpeakAction.SKIP

    /**
     * A summary body that is only a count ("3条新消息", "[2条]") has
     * nothing worth speaking on its own; anything else is real
     * content that must not be lost when no child notification
     * carries it.
     */
    fun summaryHasRealContent(body: String): Boolean {
        val cleaned = cleanSpeechText(body)
        if (cleaned.isEmpty()) return false
        return !COUNT_ONLY_BODY.matches(cleaned)
    }

    private val COUNT_ONLY_BODY = Regex(
        """^\d+\s*(条|则|个)?\s*(新)?(消息|通知|未读)?$"""
    )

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

    /** Ignore-word caps: one entry at most this long, this many entries. */
    const val IGNORE_WORD_MAX_LENGTH = 30
    const val IGNORE_WORD_MAX_COUNT = 100

    /**
     * Split on commas / semicolons / newlines / 顿号, and on spaces
     * between CJK entries (users write "广告 优惠" expecting two
     * words). A purely ASCII entry keeps its spaces, so an English
     * phrase such as "limited offer" stays one entry. Overlong
     * entries are dropped (a truncated entry would match text the
     * user never meant), duplicates removed, count capped.
     */
    fun parseIgnoreWords(raw: String): List<String> =
        raw.split(',', '，', '\n', ';', '；', '、')
            .flatMap { part ->
                val trimmed = part.trim()
                if (trimmed.any { it.code >= 128 }) {
                    trimmed.split(Regex("\\s+"))
                } else {
                    listOf(trimmed)
                }
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= IGNORE_WORD_MAX_LENGTH }
            .distinct()
            .take(IGNORE_WORD_MAX_COUNT)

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
        hasProgress: Boolean,
        progress: Int = 0,
        progressMax: Int = 0,
        progressIndeterminate: Boolean = false
    ): Boolean {
        // A finished progress bar is a completion notification
        // ("下载完成"), not an update: speak it. Progress extras
        // left on a non-ongoing notification are likewise the
        // finished state, never a reason to stay silent.
        if (hasProgress && progressMax > 0 && !progressIndeterminate &&
            progress >= progressMax
        ) {
            return false
        }
        if (hasProgress) return isOngoing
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
        val truncated = text.substring(0, end) + "…"
        // Never cut a verification code: if the code sits beyond
        // (or across) the cut, append it whole after the ellipsis.
        val code = extractVerificationCode(text) ?: return truncated
        val codeStart = text.indexOf(code)
        return if (codeStart >= 0 && codeStart + code.length <= end) {
            truncated
        } else {
            truncated + "验证码" + spaceDigits(code)
        }
    }

    /**
     * The verification code in a message: 4-8 digits next to a code
     * keyword （验证码/校验码/动态码/确认码/OTP/code), before or after
     * it. A bare long digit run without a keyword is not assumed
     * to be a code (it may be an amount or an order number).
     */
    fun extractVerificationCode(text: String): String? {
        val keyword = "(?:验证码|校验码|动态码|确认码|一次性密码|OTP|one[- ]time code)"
        val after = Regex(
            keyword + "[^0-9]{0,12}([0-9]{4,8})(?![0-9])",
            RegexOption.IGNORE_CASE
        ).find(text)
        if (after != null) return after.groupValues[1]
        val before = Regex(
            "(?<![0-9])([0-9]{4,8})[^0-9]{0,12}" + keyword,
            RegexOption.IGNORE_CASE
        ).find(text)
        return before?.groupValues?.get(1)
    }

    /** "123456" -> "1 2 3 4 5 6", read digit by digit. */
    fun spaceDigits(digits: String): String =
        digits.toCharArray().joinToString(" ")

    /**
     * Long digit runs (codes, phone numbers, card tails) are read
     * digit by digit; short numbers (amounts, counts, dates parts)
     * stay as written for the TTS to read naturally. A run glued
     * to a decimal point or a thousands comma is an amount, not
     * a code, and is left alone.
     */
    fun speakDigits(text: String): String =
        DIGIT_RUN.replace(text) { match ->
            val run = match.value
            val before = text.getOrNull(match.range.first - 1)
            val after = text.getOrNull(match.range.last + 1)
            if (run.length >= 4 && before != '.' && before != ',' &&
                after != '.' && after != ','
            ) {
                // 数字串紧贴中文/字母时加空格，TTS 才逐位念。
                val prefix =
                    if (before != null && !before.isWhitespace() &&
                        before != '，' && before != '。' && before != '：'
                    ) " " else ""
                prefix + spaceDigits(run)
            } else {
                run
            }
        }

    private val DIGIT_RUN = Regex("[0-9]+")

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
        return speakDigits(parts.joinToString("。"))
    }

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
        /** A group child really finished speaking (summary skip). */
        val groupChildSpoken: Boolean = false,
        /** A group child is queued/speaking (summary waits). */
        val groupChildPending: Boolean = false,
        val mediaVolumeZero: Boolean = false,
        val doNotDisturb: Boolean = false,
        /** "勿扰时不念" switch; off means DND does not block speech. */
        val dndNoSpeak: Boolean = true,
        /** Category CALL: exempt from the ringing state only. */
        val isCallNotification: Boolean = false,
        /** Phone is ringing (MODE_RINGTONE), call not answered yet. */
        val ringing: Boolean = false,
        /** Group summary body carries real content, not just a count. */
        val groupSummaryHasContent: Boolean = false,
        /** "静音通知不念" switch; off by default. */
        val silentChannelNoSpeak: Boolean = false,
        /** The notification channel's importance;
         *  IMPORTANCE_UNSPECIFIED when unreadable. */
        val channelImportance: Int = IMPORTANCE_UNSPECIFIED,
        /** SMS (default SMS app or the system SMS service):
         *  exempt from the silent-channel switch. */
        val isSms: Boolean = false
    )

    /** Returns null when the notification should be spoken, otherwise the
     *  Simplified Chinese reason shown in the recent-notifications list. */
    fun ignoreReason(input: Input): String? = when {
        !input.masterEnabled -> "总开关已暂停"
        !input.appSelected -> "不是勾选的应用"
        summarySpeakAction(
            input.isGroupSummary, input.skipGroupSummary,
            input.groupSummaryHasContent,
            childPresent = input.groupHasChildren,
            childSpoken = input.groupChildSpoken,
            childPending = input.groupChildPending,
        ) == SummarySpeakAction.SKIP -> "合并通知，已跳过"
        summarySpeakAction(
            input.isGroupSummary, input.skipGroupSummary,
            input.groupSummaryHasContent,
            childPresent = input.groupHasChildren,
            childSpoken = input.groupChildSpoken,
            childPending = input.groupChildPending,
        ) == SummarySpeakAction.WAIT_FOR_CHILD ->
            SUMMARY_WAITING_CHILD_REASON
        input.quietEnabled && input.inQuietWindow -> "夜里不打扰时段"
        input.dndNoSpeak && input.doNotDisturb -> "勿扰模式"
        input.mediaVolumeZero -> "媒体音量是 0"
        !input.screenOnSpeak && input.screenInteractiveAndUnlocked -> "亮屏时不念"
        input.silentNoSpeak && input.ringerSilentOrVibrate -> "手机静音或震动"
        // Terminal like an ignore word: the channel being
        // silent does not lift by itself, so no retry loop.
        // SMS is exempt; an unreadable importance never blocks.
        input.silentChannelNoSpeak && !input.isSms &&
            isSilentChannel(input.channelImportance) -> "静音通知不念"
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
     * Whether a not-spoken reason is a temporary block or a
     * terminal decision. Temporary blocks (quiet hours, DND,
     * silent ringer, volume 0, screen on, master paused,
     * in a call, queue full/expired) must not consume the
     * registrations -- processed registry, chat watermark,
     * inbox seen-lines, SMS dual-package dedupe -- or the
     * notification is lost for good when the block lifts while
     * it is still active; reconcile retries it instead.
     * Terminal decisions (ignore word, progress, repeat, no
     * content, summary carried by a spoken child, dismissed,
     * call already ended, app unticked) commit the
     * registrations, so reconcile never resurrects them.
     * Unknown reasons are terminal: never retry-loop on a
     * reason this table does not know lifts by itself.
     */
    enum class BlockKind { TEMPORARY, TERMINAL }

    fun blockKind(reason: String?): BlockKind? = when (reason) {
        null -> null
        "总开关已暂停", "夜里不打扰时段", "勿扰模式",
        "媒体音量是 0", "亮屏时不念",
        "手机静音或震动", "通话中", "响铃中",
        SUMMARY_WAITING_CHILD_REASON,
        "排队太多，已跳过", "排队太久，已过期",
        -> BlockKind.TEMPORARY
        else -> BlockKind.TERMINAL
    }

    fun isTemporaryBlock(reason: String?): Boolean =
        blockKind(reason) == BlockKind.TEMPORARY

    /**
     * Backoff before reconcile retries an item whose queueing
     * or speaking really failed (engine failure, queue full,
     * queue expiry): first retry in 2 minutes, then 5, then
     * 15. The catch-up age cap bounds the total retries, and
     * the single history entry is updated in place, so a
     * failing item neither loops every reconcile round nor
     * spams the history.
     */
    fun failureRetryDelayMs(failureCount: Int): Long = when {
        failureCount <= 1 -> 2L * 60 * 1000
        failureCount == 2 -> 5L * 60 * 1000
        else -> 15L * 60 * 1000
    }

    // ---- DND whitelist / silent channel / volume routing ----

    // NotificationManager interruption filters, mirrored as ints.
    const val FILTER_UNKNOWN = 0
    const val FILTER_ALL = 1
    const val FILTER_PRIORITY = 2
    const val FILTER_NONE = 3
    const val FILTER_ALARMS = 4

    // NotificationManager channel importance, mirrored as ints.
    const val IMPORTANCE_NONE = 0
    const val IMPORTANCE_DEFAULT = 3
    const val IMPORTANCE_HIGH = 4
    const val IMPORTANCE_UNSPECIFIED = -1000

    /** A silent channel: NONE/MIN/LOW importance. The
     *  unspecified sentinel (unreadable) is not silent. */
    fun isSilentChannel(importance: Int): Boolean =
        importance in IMPORTANCE_NONE..2

    /**
     * Whether Do Not Disturb blocks this notification. Only the
     * real whitelist passes: a channel the user allowed to bypass
     * DND, or a notification the system ranking says matches the
     * current interruption filter (priority people/apps/categories
     * the user picked). High channel importance alone is NOT a
     * whitelist entry -- under priority-only DND it must not let
     * every loud app through. Alarms pass the alarms-only filter.
     * Total silence (FILTER_NONE) blocks everything, bypass
     * channel alarm/call included: the user asked for complete
     * silence, and reading aloud would break it exactly like a
     * ringtone would.
     */
    fun dndBlocks(
        interruptionFilter: Int,
        canBypassDnd: Boolean,
        channelImportance: Int,
        category: String?,
        matchesInterruptionFilter: Boolean = false
    ): Boolean = when (interruptionFilter) {
        FILTER_ALL, FILTER_UNKNOWN -> false
        FILTER_PRIORITY ->
            !(canBypassDnd || matchesInterruptionFilter)
        FILTER_ALARMS ->
            category != "alarm" && !canBypassDnd &&
                !matchesInterruptionFilter
        FILTER_NONE -> true
        else -> true
    }

    /**
     * Media volume 0 blocks speech only when it really means
     * silence. With a Bluetooth output connected the phone stream
     * index may not reflect the headset volume (non-absolute
     * volume), so it must not silence reading by itself.
     */
    fun mediaVolumeBlocks(volumeZero: Boolean, bluetoothOutput: Boolean): Boolean =
        volumeZero && !bluetoothOutput

    // ---- VoIP calls ----

    /**
     * A VoIP incoming call often puts the audio mode in
     * MODE_IN_COMMUNICATION before it is answered, which looks
     * exactly like an answered call. It still counts as ringing
     * when the call notification is fresh, has a full-screen
     * intent and shows no call timer (chronometer); an answered
     * call notification carries the timer. Without this the
     * announcement is blocked and the queue held forever behind
     * a mode the VoIP app may never reset.
     */
    /** A ringing call is fresh. Past this age a call notification
     *  in MODE_IN_COMMUNICATION is an answered/leftover call, full
     *  screen intent or not: without an age cap a stale call
     *  notification counts as ringing forever, ordinary speech is
     *  held as "响铃中" and the announcement may fire long after
     *  the call ended. */
    const val VOIP_INCOMING_MAX_AGE_MS = 60_000L
    const val VOIP_INCOMING_NO_FSI_MAX_AGE_MS = 15_000L

    fun isVoipIncomingCall(
        audioMode: Int,
        isCallNotification: Boolean,
        usesChronometer: Boolean,
        hasFullScreenIntent: Boolean,
        notificationAgeMs: Long
    ): Boolean =
        audioMode == AUDIO_MODE_IN_COMMUNICATION && isCallNotification &&
            !usesChronometer &&
            notificationAgeMs in -5_000L..VOIP_INCOMING_MAX_AGE_MS &&
            (hasFullScreenIntent ||
                notificationAgeMs <= VOIP_INCOMING_NO_FSI_MAX_AGE_MS)

    /**
     * Pre-start re-judgement for a queued VoIP announcement, from
     * facts re-read at the moment speaking would start -- never
     * the verdict frozen at enqueue. Answered while it waited:
     * the notification is gone, or it now carries the call timer
     * (chronometer), or its full-screen intent is gone past the
     * no-FSI age cap, or it is simply too old to still be
     * ringing. Any of those drops the announcement instead of
     * reading it into the answered call.
     */
    fun shouldSpeakVoipAnnouncement(
        audioMode: Int,
        activeCallNotificationPresent: Boolean,
        usesChronometer: Boolean,
        hasFullScreenIntent: Boolean,
        notificationAgeMs: Long
    ): Boolean =
        activeCallNotificationPresent && isVoipIncomingCall(
            audioMode,
            isCallNotification = true,
            usesChronometer = usesChronometer,
            hasFullScreenIntent = hasFullScreenIntent,
            notificationAgeMs = notificationAgeMs
        )

    /**
     * A stuck MODE_IN_COMMUNICATION with no active call
     * notification at all is a leftover from a VoIP app, not a
     * call: held notifications are released instead of being
     * blocked dead. Unknown (null) keeps holding.
     */
    fun stuckCommunicationMode(
        audioMode: Int,
        hasActiveCallNotification: Boolean?
    ): Boolean =
        audioMode == AUDIO_MODE_IN_COMMUNICATION &&
            hasActiveCallNotification == false

    // ---- Listener recovery / catch-up ----

    enum class RecoveryStep { REBIND, TOGGLE_COMPONENT, GIVE_UP }

    /**
     * Self-recovery ladder after a disconnect or a dead binding:
     * ask for a rebind a few times with backoff, then toggle the
     * component once, then give up until the next trigger (app
     * opened, boot, update). [attempt] counts from 0.
     */
    fun recoveryStep(attempt: Int): RecoveryStep = when {
        attempt < 3 -> RecoveryStep.REBIND
        attempt == 3 -> RecoveryStep.TOGGLE_COMPONENT
        else -> RecoveryStep.GIVE_UP
    }

    fun recoveryDelayMs(attempt: Int): Long =
        (2_000L shl attempt.coerceIn(0, 4)).coerceAtMost(30_000L)

    /**
     * Attempt a new recovery trigger starts at, or null when a
     * ladder is already climbing. A disconnect landing mid-ladder
     * (each failed rebind can produce one) must not restart the
     * ladder at attempt 0: that resets the backoff forever, the
     * toggle rung is never reached and give-up never happens.
     * Only a ladder that finished (connected, gave up, or never
     * started) may start again from 0.
     */
    fun recoveryStartAttempt(recoveryInProgress: Boolean): Int? =
        if (recoveryInProgress) null else 0

    /**
     * 绑着但聋了：活跃通知里有连上之后、且比最后一次投递
     * 还晚 2 分钟以上的新通知，说明回调没送达（探活只查
     * activeNotifications 查不出这种）。宽限防刚连上/时钟误差误判。
     */
    fun isListenerDeaf(
        connectedAt: Long,
        lastDeliveryAt: Long,
        newestActivePostTime: Long,
        lastReconcileAt: Long,
        nowMs: Long,
    ): Boolean {
        if (connectedAt <= 0L || newestActivePostTime <= 0L) return false
        // 对账刚成功跑过（近 2 分钟）说明监听名单可读、
        // 漏收已补，不判聋掐死对账链。
        if (lastReconcileAt > 0L && nowMs > 0L &&
            nowMs - lastReconcileAt <= 120_000L
        ) return false
        val baseline = maxOf(connectedAt, lastDeliveryAt)
        return newestActivePostTime > baseline + 120_000L
    }

    /** Catch-up window: missed notifications older than this are
     *  history only in the shade, never spoken late. */
    const val CATCH_UP_MAX_AGE_MS = 2L * 60 * 60 * 1000
    const val CATCH_UP_MAX_ITEMS = 10

    /**
     * On reconnect, an active notification is caught up (recorded,
     * and spoken if ticked) only when it arrived while the
     * listener was away: posted after the last moment the listener
     * was known alive (minus a small slack for clock/order), not
     * already recorded, and not stale. With no alive record at
     * all (first connect), only the last few minutes count, so a
     * shade full of old notifications is never read out.
     */
    fun shouldCatchUp(
        postTimeMs: Long,
        lastAliveAtMs: Long,
        nowMs: Long,
        alreadyRecorded: Boolean,
        hasSuppressionRecord: Boolean = false
    ): Boolean {
        if (alreadyRecorded) return false
        if (postTimeMs > nowMs + 60_000L) return false
        // 有抑制记录的是真被临时拦截过的条目：拦截解除
        // 后超 2 小时仍补念，年龄/断开窗不放弃它。无记录
        // 的旧通知仍按原上限，防陈年通知洪水。
        if (hasSuppressionRecord) return true
        if (nowMs - postTimeMs > CATCH_UP_MAX_AGE_MS) return false
        val since = if (lastAliveAtMs > 0) {
            lastAliveAtMs - 60_000L
        } else {
            nowMs - 10L * 60 * 1000
        }
        return postTimeMs >= since
    }

    /**
     * Package-mismatch diagnostic: an unticked package that shares
     * its label with a ticked app, or is the default SMS app while
     * some other app is ticked, is exactly how "信息勾了却不念"
     * happens. Recorded (without body) at most once per package
     * per hour so it explains without spamming the history.
     */
    fun shouldRecordPackageDiagnostic(
        isDefaultSmsPackage: Boolean,
        sameLabelAsTicked: Boolean,
        anyTicked: Boolean,
        masterEnabled: Boolean,
        lastDiagnosticAtMs: Long,
        nowMs: Long
    ): Boolean =
        masterEnabled && anyTicked &&
            (isDefaultSmsPackage || sameLabelAsTicked) &&
            nowMs - lastDiagnosticAtMs >= 60L * 60 * 1000

    // ---- Queue priority / expiry / flood ----

    const val PRIORITY_CALL = 100
    const val PRIORITY_MANUAL = 80
    const val PRIORITY_IMPORTANT = 50
    const val PRIORITY_NORMAL = 0

    /** Important = call/message/alarm category, high-importance
     *  channel, or a verification code inside. */
    fun queuePriority(
        category: String?,
        channelImportance: Int,
        hasVerificationCode: Boolean,
        isCallAnnouncement: Boolean,
        isManual: Boolean
    ): Int = when {
        isCallAnnouncement -> PRIORITY_CALL
        isManual -> PRIORITY_MANUAL
        category == "msg" || category == "call" || category == "alarm" ||
            channelImportance >= IMPORTANCE_HIGH || hasVerificationCode ->
            PRIORITY_IMPORTANT
        else -> PRIORITY_NORMAL
    }

    /**
     * Queued items expire instead of speaking stale news: 5
     * minutes normally, 15 only when the call gate really held
     * the item ([actuallyHeldForCall]). Merely being allowed to
     * hold for a call (the enqueue policy every notification
     * item carries) must not grant the long tier, or the
     * 5-minute tier never applies to anything.
     */
    fun queueExpiryMs(actuallyHeldForCall: Boolean): Long =
        if (actuallyHeldForCall) 15L * 60 * 1000 else 5L * 60 * 1000

    fun isQueueItemExpired(
        enqueuedAtMs: Long,
        nowMs: Long,
        actuallyHeldForCall: Boolean
    ): Boolean = nowMs - enqueuedAtMs > queueExpiryMs(actuallyHeldForCall)

    /**
     * Insert position keeping higher priority ahead, FIFO inside
     * one priority. [priorities] is the current queue order.
     */
    fun queueInsertIndex(priorities: List<Int>, newPriority: Int): Int {
        val index = priorities.indexOfFirst { it < newPriority }
        return if (index < 0) priorities.size else index
    }

    /**
     * Flood control: when the queue is full, the victim is the
     * oldest lowest-priority item, and only if the newcomer
     * outranks it (or ties as normal traffic). An important item
     * is never evicted by a normal one; -1 means the newcomer
     * itself is dropped.
     */
    fun queueEvictionIndex(priorities: List<Int>, newPriority: Int): Int {
        if (priorities.isEmpty()) return -1
        val lowest = priorities.min()
        if (newPriority < lowest) return -1
        if (lowest >= PRIORITY_IMPORTANT && newPriority < PRIORITY_CALL) {
            return -1
        }
        return priorities.indexOfFirst { it == lowest }
    }

    // ---- Shake debounce ----

    /** One shake stops one item; the tail of the same shake must
     *  not stop the next queued item too. */
    fun shouldAcceptShake(
        nowMs: Long,
        lastShakeStopAtMs: Long,
        debounceMs: Long = 1_200L
    ): Boolean = nowMs - lastShakeStopAtMs >= debounceMs

    // ---- Home circle honesty ----

    enum class CircleState {
        SPEAKING, NO_PERMISSION, NOT_CONNECTED, NO_APPS_TICKED, ON, PAUSED
    }

    /**
     * The circle never claims reading is on when nothing is
     * ticked: with zero ticked apps it points at choosing apps
     * instead of showing a fake "on".
     */
    fun circleState(
        speaking: Boolean,
        permissionGranted: Boolean,
        connected: Boolean,
        masterEnabled: Boolean,
        selectedCount: Int
    ): CircleState = when {
        speaking -> CircleState.SPEAKING
        !permissionGranted -> CircleState.NO_PERMISSION
        !connected -> CircleState.NOT_CONNECTED
        selectedCount <= 0 -> CircleState.NO_APPS_TICKED
        masterEnabled -> CircleState.ON
        else -> CircleState.PAUSED
    }

    // ---- Messaging style ----

    data class ChatMessage(
        val sender: String,
        val text: String,
        val timeMs: Long,
        val isSelf: Boolean
    )

    /**
     * Seen watermark for one conversation notification: the newest
     * message time handled, plus how many copies of each message
     * identity at exactly that time were handled. Time alone loses
     * a genuinely new message stamped in the same millisecond as
     * the previous one (filtered as "already seen"); identity
     * counts let the extra copy through while a plain repost of
     * the same list stays silent. Identity is sender+text+self.
     */
    data class MessagingSeen(
        val timeMs: Long,
        val countsAtTime: Map<String, Int> = emptyMap(),
        /** Identities handled while stamped in the future: the
         *  watermark itself is capped at now, so these counts are
         *  what stops a repost of the same future message (and
         *  the same message again once its time arrives) from
         *  speaking twice. Identity carries the message timestamp:
         *  the same sender repeating the same text at a different
         *  future time is a different message, not a repost. */
        val futureCounts: Map<String, Int> = emptyMap()
    )

    data class MessagingResult(
        val title: String,
        val body: String,
        /** Watermark to commit AFTER the speak decision is made;
         *  extracting/peeking must never advance it by itself. */
        val seen: MessagingSeen,
        /**
         * False when no message is actually new (plain repost,
         * own messages only, all already seen). [title] still
         * carries the conversation title for the island/history,
         * but nothing may be spoken: without this flag the
         * title alone counted as content and the app/group name
         * was read aloud for a notification with no new message.
         */
        val hasFresh: Boolean
    )

    private fun messagingIdentity(message: ChatMessage): String =
        "${message.sender}\u0001${message.text}\u0001${message.isSelf}" +
            "\u0001${message.timeMs}"

    /**
     * Compose title/body from MessagingStyle messages: every new
     * message is spoken (not just the last), own messages never,
     * group name stays the title with senders named in the body.
     * Messages before the watermark, and watermark-millisecond
     * copies already counted in it, were handled on an earlier
     * post and are not repeated; a new copy in that same
     * millisecond is. On first sight ([lastSeen] null) at most
     * the newest five are read.
     */
    fun composeMessaging(
        conversationTitle: String,
        isGroup: Boolean,
        messages: List<ChatMessage>,
        lastSeen: MessagingSeen?,
        nowMs: Long
    ): MessagingResult {
        val usable = messages.filter { it.text.isNotBlank() && !it.isSelf }
        // A message stamped in the future still speaks, but the
        // watermark never moves past now: one future stamp used
        // to poison it, and every normal message after that was
        // judged old and never spoken. Future identities are
        // counted separately so a repost does not speak twice.
        fun capped(message: ChatMessage): Long =
            minOf(message.timeMs, nowMs)
        val lastTime = lastSeen?.timeMs?.let { minOf(it, nowMs) }
        val lastFutureCounts = when {
            lastSeen == null -> emptyMap()
            lastSeen.timeMs > nowMs -> lastSeen.countsAtTime
            else -> lastSeen.futureCounts
        }
        // Fresh first: future counts below register only what
        // this round actually speaks. Registering every future
        // message in the list also counted the ones first-sight
        // truncation (newest five) never spoke, and those were
        // then judged already-handled forever.
        val fresh = if (lastSeen == null) {
            usable.takeLast(5)
        } else {
            val seenSoFar = mutableMapOf<String, Int>()
            usable.filter { message ->
                val id = messagingIdentity(message)
                val occurrence = (seenSoFar[id] ?: 0) + 1
                seenSoFar[id] = occurrence
                when {
                    // Already handled while future-stamped: a
                    // repost, or the same message once its time
                    // arrives, is not new again — no matter where
                    // the watermark sits by then. (Gating this on
                    // capped <= lastTime let the same message
                    // speak again once the clock passed its stamp
                    // while the watermark was still behind it.)
                    // A genuinely new copy raises the occurrence
                    // past the count.
                    occurrence <= (lastFutureCounts[id] ?: 0) -> false
                    message.timeMs > nowMs -> true
                    capped(message) > (lastTime ?: 0L) -> true
                    capped(message) < (lastTime ?: 0L) -> false
                    else -> occurrence >
                        (lastSeen.countsAtTime[id] ?: 0)
                }
            }
        }
        // Only fresh future messages join the counts, on top of
        // what earlier rounds already handled: a second copy
        // spoken now raises the count past the first, while a
        // truncated-away copy stays unregistered and speaks on
        // a later repost instead of being swallowed.
        // A fresh copy of an identity already registered as
        // future-handled counts too, even after its stamp has
        // passed: otherwise the count stays behind and the
        // same copies speak again on the next repost.
        val freshFutureCounts = fresh
            .filter {
                it.timeMs > nowMs ||
                    messagingIdentity(it) in lastFutureCounts
            }
            .groupingBy { messagingIdentity(it) }.eachCount()
        val futureCounts = (lastFutureCounts.keys +
            freshFutureCounts.keys).associateWith { id ->
            (lastFutureCounts[id] ?: 0) +
                (freshFutureCounts[id] ?: 0)
        }
        val newestCapped = messages.maxOfOrNull { capped(it) }
        val seen = when {
            newestCapped == null -> lastSeen?.copy(
                timeMs = lastTime ?: 0L, futureCounts = futureCounts,
            ) ?: MessagingSeen(0L)
            lastSeen == null || newestCapped > (lastTime ?: 0L) ->
                MessagingSeen(
                    newestCapped,
                    messages.filter {
                        it.timeMs <= nowMs && capped(it) == newestCapped
                    }.groupingBy { messagingIdentity(it) }.eachCount(),
                    futureCounts,
                )
            newestCapped == lastTime -> MessagingSeen(
                newestCapped,
                // Merge, never shrink: the app may have trimmed
                // older copies out of the list it reposts.
                (lastSeen.countsAtTime.keys +
                    messages.filter {
                        it.timeMs <= nowMs && capped(it) == newestCapped
                    }.map { messagingIdentity(it) }).associateWith { id ->
                    maxOf(
                        lastSeen.countsAtTime[id] ?: 0,
                        messages.count {
                            it.timeMs <= nowMs &&
                                capped(it) == newestCapped &&
                                messagingIdentity(it) == id
                        }
                    )
                },
                futureCounts,
            )
            else -> lastSeen.copy(
                timeMs = lastTime ?: lastSeen.timeMs,
                futureCounts = futureCounts,
            )
        }
        if (fresh.isEmpty()) {
            return MessagingResult(
                conversationTitle, "", seen, hasFresh = false
            )
        }
        val title = when {
            conversationTitle.isNotBlank() -> conversationTitle
            fresh.first().sender.isNotBlank() -> fresh.first().sender
            else -> ""
        }
        val body = fresh.joinToString("；") { message ->
            if ((isGroup || fresh.size > 1) &&
                message.sender.isNotBlank() &&
                message.sender != title
            ) {
                "${message.sender}：${message.text}"
            } else {
                message.text
            }
        }
        return MessagingResult(title, body, seen, hasFresh = true)
    }

    /** Time-only form kept for existing callers/tests. */
    fun composeMessaging(
        conversationTitle: String,
        isGroup: Boolean,
        messages: List<ChatMessage>,
        lastSeenTimeMs: Long,
        nowMs: Long
    ): Triple<String, String, Long> {
        val result = composeMessaging(
            conversationTitle, isGroup, messages,
            if (lastSeenTimeMs > 0) MessagingSeen(lastSeenTimeMs) else null,
            nowMs
        )
        return Triple(result.title, result.body, result.seen.timeMs)
    }

    /**
     * Dedupe identity: the same text in a different notification
     * (different key) is a different message and must not be
     * killed by the 30-second repeat window; the same notification
     * reposted with the same content is a repeat. Messaging
     * updates carry the newest message time so a second identical
     * "好的" in the same conversation still speaks.
     */
    fun dedupeHash(
        packageName: String,
        notificationKey: String,
        title: String,
        body: String,
        salt: String = ""
    ): Int =
        listOf(packageName, notificationKey, title, body, salt)
            .joinToString("|").hashCode()

    fun dedupeHash(
        packageName: String,
        notificationKey: String,
        title: String,
        body: String,
        messageTimeMs: Long
    ): Int = dedupeHash(
        packageName, notificationKey, title, body,
        messageTimeMs.toString(),
    )

    // ---- 默认短信应用与系统短信组件视为同一应用 ----
    /** vivo 等机型短信通知由这个无桌面入口的系统组件发出，
     *  勾选默认短信应用时它视为同一应用（1.7.35）。 */
    const val SMS_SERVICE_PACKAGE = "com.android.mms.service"

    fun isSmsAliasPackage(packageName: String, defaultSmsPackage: String?): Boolean =
        packageName == SMS_SERVICE_PACKAGE ||
            (defaultSmsPackage != null && packageName == defaultSmsPackage)

    /** 勾选判定：默认短信应用已勾选时，系统短信组件算已勾选；
     *  组件本身被手动勾选也算。除此之外不自动勾选任何包。 */
    fun isSelectedWithSmsAlias(
        packageName: String,
        selected: Set<String>,
        defaultSmsPackage: String?,
    ): Boolean = packageName in selected ||
        (packageName == SMS_SERVICE_PACKAGE &&
            defaultSmsPackage != null && defaultSmsPackage in selected)

    /** 同一条短信可能默认应用与系统组件各发一条：去重身份
     *  只认标题+正文，不认包名和通知 key，同一条只念一次。 */
    fun smsDedupeHash(title: String, body: String, salt: String = ""): Int =
        listOf("sms-alias", title, body, salt)
            .joinToString("|").hashCode()

    fun smsDedupeHash(title: String, body: String, salt: Long): Int =
        smsDedupeHash(title, body, salt.toString())

    /** 多行去重盐（字符串拼，不做加法防碰撞）：发布时间
     *  加已念总次数。同一条通知新来相同内容时次数变大、
     *  移除后同内容重发时发布时间变，都不被 30 秒重复
     *  窗口误拦；原样重发盐不变照常去重。 */
    fun inboxDedupeSalt(postTimeMs: Long, seenCounts: Map<Int, Int>): String =
        "inbox|" + postTimeMs + "|" + seenCounts.values.sum()

    /** 短信双包多行盐：默认应用与系统组件各发一条时
     *  发布时间差几毫秒，盐带 5 秒时间桶加已念总次数，
     *  两包同桶盐相同只念一次；第一条划掉后真第二条
     *  同文跨桶盐变、照常念，不被 30 秒窗口吞。取舍：
     *  双包恰好跨桶边界（差几毫秒却分属两桶）会念两
     *  遍，概率低；同桶内真第二条仍被窗口拦。 */
    fun smsInboxDedupeSalt(
        seenCounts: Map<Int, Int>, postTimeMs: Long,
    ): String =
        "sms-inbox|" + (postTimeMs / 5000L) + "|" +
            seenCounts.values.sum()

    /** 普通短信（无多行/会话时间）双包盐：同 5 秒时间
     *  桶口径，划掉后真第二条同文跨桶照常念。 */
    fun smsPlainDedupeSalt(postTimeMs: Long): String =
        "sms-plain|" + (postTimeMs / 5000L)

    /** 新勾选判定含短信别名双向：新勾选默认短信应用时
     *  系统组件的旧通知也只登记不补念；新勾选组件时
     *  默认应用旧通知同理。 */
    fun isNewlySelectedWithSmsAlias(
        packageName: String,
        newlySelected: Set<String>,
        defaultSmsPackage: String?,
    ): Boolean = isSelectedWithSmsAlias(
        packageName, newlySelected, defaultSmsPackage,
    ) || (defaultSmsPackage != null &&
        packageName == defaultSmsPackage &&
        SMS_SERVICE_PACKAGE in newlySelected)

    /** 通知内容指纹（原始字段哈希）：登记认指纹，通知更新
     *  带新内容时指纹变，对账能看见漏掉的更新。 */
    fun contentFingerprint(parts: List<String>): Int =
        parts.joinToString("\u0001").hashCode()

    /** 通知年龄基准：发布时间、when、消息时间里不超
     *  过现在的分量取最大，更新型通知不因发布时间旧
     *  被当过期。未来分量直接忽略、不封顶到现在：
     *  昨天发布、when 在明天的日历通知年龄按昨天算，
     *  不绕过 2 小时上限挤占补念封顶；刚发布、when
     *  在未来的倒计时按发布时间算，漏收照常补。分量
     *  全在未来或全为 0 时返回 0（按极旧处理不补，
     *  时钟走过发布时间后下一轮对账再判）。 */
    fun effectiveNotificationTime(
        postTimeMs: Long, whenMs: Long, messageTimeMs: Long,
        nowMs: Long,
    ): Long = listOf(postTimeMs, whenMs, messageTimeMs)
        .filter { it in 1..nowMs }
        .maxOrNull() ?: 0L

    /** 补记/对账年龄基准：分量全在未来时有效时间是 0，
     *  按极旧处理永远补不上、种子登记还会把它吞掉。全
     *  未来时取最早的未来分量：现在判定为太新不补、不
     *  登记，时钟走过它之后下一轮对账按正常年龄补。 */
    fun catchUpNotificationTime(
        postTimeMs: Long, whenMs: Long, messageTimeMs: Long,
        nowMs: Long,
    ): Long {
        val effective = effectiveNotificationTime(
            postTimeMs, whenMs, messageTimeMs, nowMs,
        )
        if (effective > 0L) return effective
        return listOf(postTimeMs, whenMs, messageTimeMs)
            .filter { it > nowMs }
            .minOrNull() ?: 0L
    }

    /** 短信双包跨 5 秒桶：默认应用与系统组件各发一条、
     *  发布时间差几毫秒却分属两桶时，盐不同会念两遍。
     *  另一包在 5 秒内发过同内容才算双包重复；同包真
     *  第二条不拦。 */
    fun smsDualPackageRepeat(
        lastPackage: String?, lastPostTimeMs: Long,
        packageName: String, postTimeMs: Long,
    ): Boolean = lastPackage != null &&
        lastPackage != packageName &&
        kotlin.math.abs(postTimeMs - lastPostTimeMs) <= 5_000L

    /**
     * Identity-aware dual-package repeat: when both copies
     * carry a message-time identity and the identities
     * differ, they are two genuine texts with the same
     * words, however close together the other package
     * posted them — the 5-second window must not swallow
     * the second one. Only the same identity, or a copy
     * with no identity to tell apart, counts as dual.
     */
    fun smsDualPackageRepeat(
        lastPackage: String?, lastPostTimeMs: Long,
        lastIdentityHash: Int?,
        packageName: String, postTimeMs: Long,
        identityHash: Int?,
    ): Boolean = smsDualPackageRepeat(
        lastPackage, lastPostTimeMs, packageName, postTimeMs,
    ) && (lastIdentityHash == null || identityHash == null ||
        lastIdentityHash == identityHash)

    /** Island re-pop freshness: a processed text whose
     *  island never showed may still pop from the other
     *  package, but only while the notification itself is
     *  fresh; an hours-old repost must not pop as new. */
    const val SMS_ISLAND_REPOP_MAX_AGE_MS = 30L * 60 * 1000

    fun smsIslandRepopFresh(
        postTimeMs: Long, nowMs: Long,
    ): Boolean = nowMs - postTimeMs in
        -5L * 60 * 1000..SMS_ISLAND_REPOP_MAX_AGE_MS

    /** One-shot resolve guard for an island pending entry:
     *  shown / not-shown resolves exactly once, however
     *  many callbacks, evictions or throw paths race. */
    class OnceResolve {
        private val done =
            java.util.concurrent.atomic.AtomicBoolean(false)

        fun tryResolve(): Boolean = done.compareAndSet(false, true)
    }

    /**
     * Island pending entry state machine. Every held-back
     * copy registers its own retry (a list, not one slot:
     * the second held copy used to lose its retry and
     * never pop when the first entry did not show).
     * Not-shown (blocked, cap eviction, expiry) hands all
     * retries back exactly once. Shown registers exactly
     * once even when it arrives late, after expiry
     * already resolved the entry as not-shown: a late true
     * display still commits the identity/forwarded
     * registration, so a further copy does not pop again.
     * Shown first means the retries never run.
     */
    class SmsIslandPendingEntry {
        private val retries = mutableListOf<() -> Unit>()
        private var shown = false
        private var notShownResolved = false

        /**
         * Registers a held copy's retry. True means handled:
         * the retry will run on not-shown, or the entry
         * already showed so the held copy is a duplicate
         * that must not pop. False means NOT handled — the
         * entry already resolved not-shown (its retry list
         * was already handed out) or the held list is full —
         * and the caller must retry the copy itself instead
         * of the registration being silently swallowed.
         */
        @Synchronized
        fun addRetry(retry: () -> Unit): Boolean {
            if (shown) return true
            if (notShownResolved) return false
            if (retries.size >= 50) return false
            retries += retry
            return true
        }

        /** Already resolved not-shown: safe to drop the
         *  stale placeholder and let a held copy retry. */
        @Synchronized
        fun isResolvedNotShown(): Boolean =
            notShownResolved && !shown

        /** True only for the first shown, late or not. */
        @Synchronized
        fun resolveShown(): Boolean {
            if (shown) return false
            shown = true
            retries.clear()
            return true
        }

        /** Retries to run, once; empty if already shown. */
        @Synchronized
        fun resolveNotShown(): List<() -> Unit> {
            if (shown || notShownResolved) return emptyList()
            notShownResolved = true
            val held = retries.toList()
            retries.clear()
            return held
        }
    }

    /**
     * Dual-package repeat against both registrations: the
     * committed one (the other package really spoke / really
     * showed on the island) and the pending one (the other
     * package is queued / on its way to the island). A package
     * that was merely judged -- silent channel, DND, no body --
     * registers neither, so the other package carrying the
     * real content still speaks / pops. Pending only holds
     * the duplicate back until the first outcome: failure
     * rolls it back and the held-back copy retries.
     */
    fun smsDualPackageRepeat(
        committedPackage: String?, committedPostTimeMs: Long,
        pendingPackage: String?, pendingPostTimeMs: Long,
        packageName: String, postTimeMs: Long,
    ): Boolean = smsDualPackageRepeat(
        committedPackage, committedPostTimeMs, packageName, postTimeMs,
    ) || smsDualPackageRepeat(
        pendingPackage, pendingPostTimeMs, packageName, postTimeMs,
    )

    /**
     * Persistent SMS identity registry. A text that carries its
     * own message time has an exact identity (title + body +
     * message time): the same identity arriving late from the
     * other package, or reposted unchanged long after the
     * 30-second repeat window, is the same text and must not be
     * read or popped again, while a genuine second text with
     * the same words carries a different message time and is a
     * different identity. Speaking and island showing commit
     * separately ([SMS_IDENTITY_SPOKEN] / [SMS_IDENTITY_ISLAND]):
     * one side having handled it never marks the other side
     * done, so a text that was read while the island never
     * showed can still pop when the other package arrives.
     * Entries are (identityHash, flags, committedAtMs), kept
     * [SMS_IDENTITY_RETENTION_MS] and capped; without a message
     * time there is no exact identity and nothing is recorded
     * here (the short-window dual-package check still applies).
     */
    const val SMS_IDENTITY_SPOKEN = 1
    const val SMS_IDENTITY_ISLAND = 2
    const val SMS_IDENTITY_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    const val SMS_IDENTITY_CAP = 300

    fun smsIdentityHash(
        title: String, body: String, messageTimeMs: Long,
    ): Int? = if (messageTimeMs > 0L) {
        smsDedupeHash(title, body, messageTimeMs.toString())
    } else {
        null
    }

    fun smsIdentityHas(
        records: List<Triple<Int, Int, Long>>,
        identityHash: Int,
        flag: Int,
        nowMs: Long,
    ): Boolean = records.any { (hash, flags, atMs) ->
        hash == identityHash && flags and flag != 0 &&
            // Clock rollback must not un-recognise a handled
            // text: a commit stamped in the future stays
            // recognised until retention past its stamp.
            nowMs - atMs <= SMS_IDENTITY_RETENTION_MS
    }

    /** Merge one committed flag, refreshing the entry's place
     *  and time; expired entries drop out on every write. */
    fun mergeSmsIdentity(
        records: List<Triple<Int, Int, Long>>,
        identityHash: Int,
        flag: Int,
        nowMs: Long,
    ): List<Triple<Int, Int, Long>> {
        val kept = records.filter { (hash, _, atMs) ->
            hash != identityHash &&
                nowMs - atMs <= SMS_IDENTITY_RETENTION_MS
        }
        val oldFlags = records.firstOrNull {
            it.first == identityHash
        }?.second ?: 0
        // Cap by commit time, not list position: records
        // loaded out of order must not evict a recent
        // identity while keeping an older one.
        return (kept + Triple(
            identityHash, oldFlags or flag, nowMs,
        )).sortedBy { it.third }.takeLast(SMS_IDENTITY_CAP)
    }

    /** 新格式登记身份里的通知 key：key 本身带竖线，
     *  剥掉末尾发布时间与指纹两段才是 key。 */
    fun processedIdNotificationKey(id: String): String {
        val last = id.lastIndexOf('|')
        if (last <= 0) return id
        val head = id.substring(0, last)
        val headLast = head.lastIndexOf('|')
        if (headLast <= 0) return head
        return head.substring(0, headLast)
    }

    /** 已处理登记合并（LRU）：重复登记先移除再追加刷新
     *  位置，长活通知不被封顶挤出后重念；同 key 旧
     *  指纹/旧格式登记一并清掉只留最新，进度通知反复
     *  更新指纹不把登记表占满挤出长活通知。 */
    fun mergeProcessedIds(
        existing: List<String>, ids: Collection<String>, cap: Int = 300,
    ): List<String> {
        val incoming = ids.distinct()
        val incomingKeys = incoming.map { processedIdNotificationKey(it) }
        val kept = existing.filter { entry ->
            entry !in incoming && incomingKeys.none { key ->
                entry == key || entry.startsWith(key + "|")
            }
        }
        return (kept + incoming).takeLast(cap)
    }

    /** 登记是否已处理：认新格式，也认旧格式
     *  key|发布时间（升级迁移不把旧帖当漏收重念，
     *  也不吞新帖：新帖发布时间不同不匹配）。 */
    fun isProcessedRegistered(
        ids: Set<String>, key: String, postTimeMs: Long,
        fingerprint: Int,
    ): Boolean = processedNotificationId(key, postTimeMs, fingerprint) in ids ||
        (key + "|" + postTimeMs) in ids

    /** 登记表里有没有同 key 同发布时间的旧登记（指纹
     *  是旧格式算的、或旧格式无指纹）：指纹扩字段升级
     *  后每条指纹都变，靠它认出这条其实处理过。 */
    fun hasSameKeyPostTimeRegistration(
        ids: Set<String>, key: String, postTimeMs: Long,
    ): Boolean {
        val prefix = key + "|" + postTimeMs
        return ids.any { entry ->
            entry == prefix || entry.startsWith(prefix + "|")
        }
    }

    /** 指纹迁移：活跃通知里同 key 同发布时间已有旧
     *  登记、但新指纹没登记的，续期成新指纹登记只
     *  登记不补念，升级第一轮不批量误判漏收刷屏。
     *  没旧登记的真新消息、同 key 不同发布时间的新
     *  帖都不迁移，照常补念。调用方只在升级后第一
     *  次连接/对账跑一次（版本门在 Prefs），之后同
     *  key 同发布时间指纹变是真更新，不再迁移吞掉。 */
    fun fingerprintMigrationIds(
        ids: Set<String>,
        active: List<Triple<String, Long, Int>>,
    ): List<String> = active.filter { (key, postTimeMs, fingerprint) ->
        hasSameKeyPostTimeRegistration(ids, key, postTimeMs) &&
            !isProcessedRegistered(ids, key, postTimeMs, fingerprint)
    }.map { (key, postTimeMs, fingerprint) ->
        processedNotificationId(key, postTimeMs, fingerprint)
    }

    // ---- InboxStyle 多行通知 ----
    /**
     * 多行通知只念没念过的新行。行顺序各应用不一：与
     * EXTRA_TEXT（通常是最新一条）相同的行排最前，保证
     * 新消息先念、不被字数上限截掉；其余新行保持原顺序。
     * 返回要念的行与念后应记下的全部行哈希（旧行不重复念）。
     */
    fun inboxLinesToSpeak(
        lines: List<String>,
        extraText: String,
        seenLineCounts: Map<Int, Int>,
    ): Pair<List<String>, Map<Int, Int>> {
        val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
        // 按出现次数记已念：同一条通知里新来一条相同内容，
        // 次数比已念多一次，照常念；旧行次数没变不重复。
        val occurrence = mutableMapOf<Int, Int>()
        val fresh = clean.filter { line ->
            val hash = line.hashCode()
            val nth = (occurrence[hash] ?: 0) + 1
            occurrence[hash] = nth
            nth > (seenLineCounts[hash] ?: 0)
        }
        val newest = extraText.trim()
        val ordered = if (newest.isNotEmpty() && newest in fresh) {
            // 只把最新一条提到最前，同文的另一条不误删。
            val rest = fresh.toMutableList()
            rest.remove(newest)
            listOf(newest) + rest
        } else {
            fresh
        }
        val merged = seenLineCounts.toMutableMap()
        for ((hash, count) in occurrence) {
            merged[hash] = maxOf(merged[hash] ?: 0, count)
        }
        return ordered to merged
    }

    /** 已处理登记身份：通知 key 加发布时间。正常送达处理过
     *  就登记，对账只认这份登记不认历史记录，清空历史
     *  不会把旧通知当漏收重念。 */
    fun processedNotificationId(
        key: String, postTimeMs: Long, fingerprint: Int = 0,
    ): String = key + "|" + postTimeMs + "|" + fingerprint

    /** 对账间隔约 1 分钟：每轮只读活跃名单做集合比对，
     *  不唤醒网络不持唤醒锁；熄屏时系统可能推迟投递，
     *  亮屏广播会立刻补一轮，不保证熄屏准时。 */
    const val RECONCILE_INTERVAL_MS = 60_000L

    // ---- 绑着但收不到的对账 ----
    /** 活跃名单里出现没投递过、没记过历史的勾选通知，
     *  且不太旧：判定为监听漏收，补记补念。已见 key
     *  （连接时种子/已投递/已对账）与有历史的都不补，
     *  不重复念。 */
    fun shouldReconcileMissed(
        postTimeMs: Long,
        nowMs: Long,
        keyAlreadySeen: Boolean,
        alreadyRecorded: Boolean,
        hasSuppressionRecord: Boolean = false,
    ): Boolean = !keyAlreadySeen && !alreadyRecorded &&
        postTimeMs <= nowMs + 60_000L &&
        // 有抑制记录的超 2 小时仍补（临时拦截解除后补念）；
        // 无记录的旧通知仍按年龄上限放弃，防陈年洪水。
        (hasSuppressionRecord ||
            nowMs - postTimeMs <= CATCH_UP_MAX_AGE_MS)

    /**
     * 补记/对账封顶取最旧的先念，挤掉的延后下一轮：
     * 取最新 10 条会让最旧的每轮都被新来的挤掉、永远
     * 轮不到（饥饿），且它们带抑制记录后不再过期，
     * 必须靠先来先念排空。入参须按时间升序。
     */
    fun <T> catchUpCapSelection(
        sortedOldestFirst: List<T>,
        cap: Int = CATCH_UP_MAX_ITEMS,
    ): Pair<List<T>, List<T>> =
        sortedOldestFirst.take(cap) to sortedOldestFirst.drop(cap)

    // ---- 1.7.48 朗读判定收尾 ----

    /** 子通知真念完/被停下的记录：绑子通知登记身份
     *  （key+发布时间+内容指纹）与子时间，不再只记组级
     *  时刻——同组另一条没念过的子不能被这条的记录压掉
     *  汇总，子更新带新内容指纹变也不算念过。 */
    data class SpokenChildRecord(
        val processedId: String,
        val childTimeMs: Long,
        val spokenAtMs: Long,
    )

    /**
     * 汇总是否因子的真念记录跳过：算数的活跃子只要有
     * 一条没真念过（被拦/失败/新内容），汇总不跳，照常
     * 念把没念的子带上；算数的活跃子全真念过才跳。子已
     * 被划掉、汇总迟到的，靠念完时刻在汇总前 2 分钟内、
     * 且子时间不晚于汇总后 2 分钟的记录跳过，旧汇总不
     * 被后来才念的子误压。
     */
    fun summarySkipForSpokenChildren(
        spoken: Collection<SpokenChildRecord>,
        countingActiveChildIds: Collection<String>,
        summaryTimeMs: Long,
    ): Boolean {
        if (spoken.isEmpty()) return false
        val spokenIds = spoken.map { it.processedId }.toSet()
        if (countingActiveChildIds.any { it !in spokenIds }) {
            return false
        }
        if (countingActiveChildIds.isNotEmpty()) return true
        return spoken.any { record ->
            record.spokenAtMs >= summaryTimeMs - 120_000L &&
                (record.childTimeMs <= 0L ||
                    record.childTimeMs <= summaryTimeMs + 120_000L)
        }
    }

    /** 汇总念完登记子通知：只标判定那一刻快照内的子，
     *  念的过程中新到的子不在快照里不登记，靠对账补念；
     *  快照里正在排队念的子也不标，它的成败自己落账；
     *  带抑制记录的子（被临时拦截、没真念过，汇总正文
     *  未必带了它的新内容）也不标不清抑制，留给对账
     *  在拦截解除后补念，不被快照登记吞掉。 */
    fun groupChildrenToMark(
        snapshotChildIds: Collection<String>,
        pendingChildIds: Collection<String>,
        suppressedChildIds: Collection<String> = emptyList(),
    ): List<String> = snapshotChildIds.distinct().filter {
        it !in pendingChildIds && it !in suppressedChildIds
    }

    /** 子真念记录上限与过期，内存与持久化共用同一套
     *  封顶（总数/每组/组数）：进程被杀后汇总还挂着，
     *  靠这份记录重启后仍跳过汇总不重念第二遍；超
     *  24 小时的清掉，不无限长。三层封顶只在这里定，
     *  Prefs 修剪与服务内存表都认这三个数，不再各
     *  定各的、恢复时互相挤掉。 */
    const val SPOKEN_CHILD_RECORD_CAP = 200
    const val SPOKEN_CHILD_PER_GROUP_CAP = 50
    const val SPOKEN_CHILD_GROUP_CAP = 100
    const val SPOKEN_CHILD_RECORD_MAX_AGE_MS =
        24L * 60 * 60 * 1000

    /** 编码一份子真念记录（组 id + 记录），字段以
     *  \u0001 分隔；组 id/登记 id 本身不含该字符。 */
    fun encodeSpokenChildRecord(
        groupId: String,
        record: SpokenChildRecord,
    ): String = listOf(
        groupId, record.processedId,
        record.childTimeMs.toString(),
        record.spokenAtMs.toString(),
    ).joinToString("\u0001")

    /** 解码一行子真念记录，坏行返回 null 跳过。 */
    fun decodeSpokenChildRecord(
        line: String,
    ): Pair<String, SpokenChildRecord>? {
        val parts = line.split("\u0001")
        if (parts.size != 4) return null
        val childTimeMs = parts[2].toLongOrNull() ?: return null
        val spokenAtMs = parts[3].toLongOrNull() ?: return null
        if (parts[0].isEmpty() || parts[1].isEmpty()) return null
        return parts[0] to SpokenChildRecord(
            parts[1], childTimeMs, spokenAtMs,
        )
    }

    /**
     * 子真念记录修剪：同组同登记只留最新一条，过期
     * （念完超 24 小时）的清掉，再依次按每组、组数、
     * 总数三层封顶留最新——与服务内存表同一口径，
     * 持久化恢复进内存时不会再被内存封顶二次挤掉。
     * 入参按写入顺序（旧到新）。
     */
    fun pruneSpokenChildRecords(
        records: List<Pair<String, SpokenChildRecord>>,
        nowMs: Long,
        cap: Int = SPOKEN_CHILD_RECORD_CAP,
        perGroupCap: Int = SPOKEN_CHILD_PER_GROUP_CAP,
        groupCap: Int = SPOKEN_CHILD_GROUP_CAP,
    ): List<Pair<String, SpokenChildRecord>> {
        val seen = mutableSetOf<Pair<String, String>>()
        val perGroup = mutableMapOf<String, Int>()
        val groups = mutableSetOf<String>()
        // Newest first: dedupe, expiry and all three caps
        // keep the newest writes; a group only counts once
        // one of its records survives the per-group cap.
        val kept = records.asReversed().filter { (groupId, record) ->
            if (nowMs - record.spokenAtMs >
                SPOKEN_CHILD_RECORD_MAX_AGE_MS
            ) {
                return@filter false
            }
            if (!seen.add(groupId to record.processedId)) {
                return@filter false
            }
            val inGroup = perGroup[groupId] ?: 0
            if (inGroup >= perGroupCap) return@filter false
            if (groupId !in groups && groups.size >= groupCap) {
                return@filter false
            }
            perGroup[groupId] = inGroup + 1
            groups += groupId
            true
        }.asReversed()
        return kept.takeLast(cap)
    }

    /** 指纹迁移版本门：全部条目都迁成才打门，单条失败
     *  不烧版本，下一轮对账再迁。 */
    fun fingerprintMigrationGateReady(failedItemCount: Int): Boolean =
        failedItemCount <= 0

    /**
     * 连接/新勾选种子登记资格：发布时间与补记年龄基准
     * 都不在未来，排队中、抑制豁免内、等子结果的汇总、
     * 被汇总 hold 住的子、延迟判定中的汇总都不种子
     * 登记——种子一标已处理，它们的真结果就被吞掉。
     */
    fun seedEligible(
        postTimeMs: Long,
        catchUpTimeMs: Long,
        nowMs: Long,
        pending: Boolean,
        suppressedExempt: Boolean,
        waitingSummary: Boolean,
        heldBySummary: Boolean,
        pendingSummary: Boolean,
    ): Boolean = postTimeMs <= nowMs && catchUpTimeMs <= nowMs &&
        !pending && !suppressedExempt && !waitingSummary &&
        !heldBySummary && !pendingSummary

    /** 补记/对账封顶挤掉的条目不登记已处理，改抑制
     *  延后：退避到期后下一轮对账再判，封顶空出来就补。 */
    fun cappedDropRetryAtMs(nowMs: Long): Long =
        nowMs + failureRetryDelayMs(1)

    /** 抑制豁免不按年龄过期：只要抑制记录还在，临时
     *  拦截（勿扰等）的条目就不被种子/对账登记放弃，
     *  拦截解除后哪怕超 2 小时仍补念（与对外声称一致）。
     *  防陈年洪水靠的是另一条：只有带抑制记录的才豁免
     *  年龄上限，无记录的旧通知仍按 CATCH_UP_MAX_AGE_MS
     *  放弃（见 shouldCatchUp/shouldReconcileMissed）；
     *  抑制表本身有条数封顶，僵尸记录会被挤出。 */
    fun suppressionExemptionActive(
        suppressedAtMs: Long,
        nowMs: Long,
    ): Boolean = true

    /**
     * 临时拦截/失败抑制登记（限量持久化）：勿扰拦一夜
     * 进程被杀，记录还在，重启恢复后对账超 2 小时仍
     * 补念、不被种子吞掉；真念成同步删。同一通知 key
     * 只留最新一条：内容更新换了指纹，旧登记被新登记
     * 顶掉，不留僵尸长期豁免种子、又对不上新指纹的
     * 补念判定。补念/种子判定统一按 key 认抑制，与
     * 这里一 key 一条对应。
     */
    data class SuppressedAttemptRecord(
        val processedId: String,
        val notificationKey: String,
        val reason: String,
        val atMs: Long,
        val historyId: String,
        val failureCount: Int = 0,
        val nextRetryAtMs: Long = 0L,
    )

    const val SUPPRESSED_ATTEMPT_CAP = 200

    /** 编码一条抑制登记，字段以 \u0001 分隔；字符串
     *  字段里的该字符先洗掉，坏行解码返回 null。 */
    fun encodeSuppressedAttempt(
        record: SuppressedAttemptRecord,
    ): String = listOf(
        record.processedId, record.notificationKey,
        record.reason, record.atMs.toString(),
        record.historyId, record.failureCount.toString(),
        record.nextRetryAtMs.toString(),
    ).joinToString("\u0001") { it.replace("\u0001", " ") }

    fun decodeSuppressedAttempt(
        line: String,
    ): SuppressedAttemptRecord? {
        val parts = line.split("\u0001")
        if (parts.size != 7) return null
        if (parts[0].isEmpty() || parts[1].isEmpty()) return null
        return SuppressedAttemptRecord(
            processedId = parts[0],
            notificationKey = parts[1],
            reason = parts[2],
            atMs = parts[3].toLongOrNull() ?: return null,
            historyId = parts[4],
            failureCount = parts[5].toIntOrNull() ?: return null,
            nextRetryAtMs = parts[6].toLongOrNull() ?: return null,
        )
    }

    /**
     * 抑制登记修剪：同一 key 只留最新一条（旧指纹登记
     * 不留僵尸），总数封顶挤最久没动过的。不按年龄
     * 过期，豁免口径见 suppressionExemptionActive。
     * 入参按写入顺序（旧到新）。
     */
    fun pruneSuppressedAttempts(
        records: List<SuppressedAttemptRecord>,
        cap: Int = SUPPRESSED_ATTEMPT_CAP,
    ): List<SuppressedAttemptRecord> {
        val seenKeys = mutableSetOf<String>()
        val kept = records.asReversed().filter {
            seenKeys.add(it.notificationKey)
        }.asReversed()
        return kept.takeLast(cap)
    }

    /**
     * 重启恢复抑制登记：持久化记录并入内存，内存里
     * 已有的（本进程新抑制）优先；已登记已处理的
     * （真念成但删除没落盘）丢弃不复活；活跃名单已知
     * 时，名单里已不在的 key（断开期间被划掉）丢弃，
     * 不留僵尸豁免同 key 新帖。名单未知（null）不按
     * 活跃修剪，宁可多留等下一轮。
     */
    fun mergeSuppressedAttempts(
        persisted: List<SuppressedAttemptRecord>,
        current: List<SuppressedAttemptRecord>,
        processedIds: Collection<String>,
        activeKeys: Collection<String>?,
    ): List<SuppressedAttemptRecord> {
        val currentKeys = current.map { it.notificationKey }.toSet()
        val restored = persisted.filter { record ->
            record.notificationKey !in currentKeys &&
                record.processedId !in processedIds &&
                (activeKeys == null ||
                    record.notificationKey in activeKeys)
        }
        return pruneSuppressedAttempts(restored + current)
    }

    /** 补记进程内登记（聊天水位/短信双包）完成门：
     *  单条失败不置已补记标志，下一轮对账重试，不把
     *  失败那条的水位永久丢掉、更新时重念旧消息。 */
    fun primeRegisteredGateReady(failedItemCount: Int): Boolean =
        failedItemCount <= 0

    /** 等子结果的汇总多久没等到就对账重判：子已不在队
     *  还等着是触发丢了，10 秒宽限后重判；子真在队最长
     *  等队列过期上限，之后也重判一次刷新判定。 */
    const val WAITING_SUMMARY_REJUDGE_MS = 10_000L
    const val WAITING_SUMMARY_MAX_WAIT_MS = 15L * 60 * 1000

    fun waitingSummaryStale(
        sinceMs: Long,
        nowMs: Long,
        childPending: Boolean,
    ): Boolean = if (childPending) {
        nowMs - sinceMs >= WAITING_SUMMARY_MAX_WAIT_MS
    } else {
        nowMs - sinceMs >= WAITING_SUMMARY_REJUDGE_MS
    }

    /**
     * Notification removal reasons (mirrored ints): user swipe /
     * click / clear-all and app self-cancel mean the queued item
     * must not speak. Reason 12 (member of a canceled group: the
     * user swiped the whole group away / cleared all) drops too.
     * Only reason 13 (group optimisation: invisible group member,
     * system bookkeeping) must not kill queued items, and must not
     * clear announced-call / messaging-seen state either, or the
     * reposted notification re-announces / re-speaks old messages.
     */
    fun shouldDropOnRemoval(reason: Int): Boolean = when (reason) {
        13 -> false // group optimisation only
        else -> true
    }
}
