package com.dustan.skipread.speak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    @Test
    fun shakeThresholdKeepsOriginalMapping() {
        // Middle setting is sensitivity 80 -> threshold 20, so one
        // deliberate shake stops; low/high unchanged.
        assertEquals(20, Logic.shakeThresholdForSensitivity(80))
        assertEquals(60, Logic.shakeThresholdForSensitivity(40))
        assertEquals(15, Logic.shakeThresholdForSensitivity(85))
    }

    @Test
    fun quietTimeWrapsPastMidnight() {
        val start = 23 * 60
        val end = 7 * 60
        assertTrue(Logic.inQuietTime(23 * 60 + 30, start, end))
        assertTrue(Logic.inQuietTime(2 * 60, start, end))
        assertFalse(Logic.inQuietTime(12 * 60, start, end))
        assertFalse(Logic.inQuietTime(7 * 60, start, end))
    }

    @Test
    fun composeFullAndSenderOnly() {
        assertEquals(
            "微信。张三。晚上一起吃饭吗",
            Logic.composeSpeech("微信", "张三", "晚上一起吃饭吗", mode = 0, maxLength = 0)
        )
        assertEquals(
            "微信，张三发来消息",
            Logic.composeSpeech("微信", "张三", "晚上一起吃饭吗", mode = 1, maxLength = 0)
        )
        // Limit counts message content only: 6 chars of body,
        // app name and sender are extra.
        assertEquals(
            "微信。张三。晚上一起吃…",
            Logic.composeSpeech("微信", "张三", "晚上一起吃饭吗", mode = 0, maxLength = 6)
        )
        assertEquals(
            "很长的应用名字。很长很长的发送人名字。晚上…",
            Logic.composeSpeech(
                "很长的应用名字", "很长很长的发送人名字",
                "晚上一起吃饭吗", mode = 0, maxLength = 3
            )
        )
        // No body: the title is the content and gets truncated.
        assertEquals(
            "微信。晚上一起…",
            Logic.composeSpeech("微信", "晚上一起吃饭吗", "", mode = 0, maxLength = 5)
        )
    }

    @Test
    fun ignoreWordsParseAndMatch() {
        val words = Logic.parseIgnoreWords("广告，优惠，抽奖")
        assertEquals(listOf("广告", "优惠", "抽奖"), words)
        assertTrue(Logic.containsIgnoreWord("限时优惠来了", words))
        assertFalse(Logic.containsIgnoreWord("晚上一起吃饭吗", words))
    }

    @Test
    fun ignorePhraseStaysWholeAndAsciiNeedsBoundaries() {
        // English phrases keep their space; ASCII words do not match
        // inside a longer word.
        val words = Logic.parseIgnoreWords("limited offer, ad")
        assertEquals(listOf("limited offer", "ad"), words)
        assertTrue(Logic.containsIgnoreWord("a Limited Offer today", words))
        assertFalse(Logic.containsIgnoreWord("limited time offer", words))
        assertTrue(Logic.containsIgnoreWord("see this ad now", words))
        assertFalse(Logic.containsIgnoreWord("download finished", words))
    }

    @Test
    fun quietSameStartEndNeverActive() {
        assertFalse(Logic.inQuietTime(23 * 60, 23 * 60, 23 * 60))
        assertFalse(Logic.quietWindowValid(23 * 60, 23 * 60))
        assertTrue(Logic.quietWindowValid(23 * 60, 7 * 60))
        // Non-wrapping window.
        assertTrue(Logic.inQuietTime(13 * 60, 12 * 60, 14 * 60))
        assertFalse(Logic.inQuietTime(14 * 60, 12 * 60, 14 * 60))
    }

    @Test
    fun truncationKeepsEmojiWhole() {
        val text = "你好😀😀😀世界"
        assertEquals("你好😀…", Logic.truncateSpeech(text, 4))
        assertEquals(text, Logic.truncateSpeech(text, 0))
        assertEquals(text, Logic.truncateSpeech(text, 20))
        assertEquals("…", Logic.truncateSpeech(text, 1))
    }

    @Test
    fun dedupeRemembersMoreThanLast() {
        val now = 1_000_000L
        val records = listOf(222 to now - 60_000L, 111 to now - 120_000L)
        // A-B-A inside the window is still a repeat.
        assertTrue(Logic.isRepeat(111, records, now, 5 * 60_000L))
        assertTrue(Logic.isRepeat(222, records, now, 5 * 60_000L))
        assertFalse(Logic.isRepeat(333, records, now, 5 * 60_000L))
        // Outside the window it may be spoken again.
        assertFalse(
            Logic.isRepeat(111, listOf(111 to now - 6 * 60_000L), now, 5 * 60_000L)
        )
    }

    @Test
    fun repeatWindowIsThirtySeconds() {
        assertEquals(30_000L, Logic.REPEAT_WINDOW_MS)
        val now = 1_000_000L
        assertTrue(
            Logic.isRepeat(111, listOf(111 to now - 29_000L), now, Logic.REPEAT_WINDOW_MS)
        )
        assertFalse(
            Logic.isRepeat(111, listOf(111 to now - 31_000L), now, Logic.REPEAT_WINDOW_MS)
        )
    }

    @Test
    fun volumeBaselineChangeDetection() {
        assertFalse(Logic.volumeChanged(5, 5))
        assertTrue(Logic.volumeChanged(5, 6))
        assertTrue(Logic.volumeChanged(5, 4))
        assertFalse(Logic.volumeChanged(-1, 5))
    }

    @Test
    fun ringingCountsAsCall() {
        assertTrue(Logic.isCallAudioMode(Logic.AUDIO_MODE_RINGTONE))
        assertTrue(Logic.isCallAudioMode(Logic.AUDIO_MODE_IN_CALL))
        assertTrue(Logic.isCallAudioMode(Logic.AUDIO_MODE_IN_COMMUNICATION))
        assertFalse(Logic.isCallAudioMode(0)) // MODE_NORMAL
    }

    @Test
    fun callAnnouncementWhileRinging() {
        // Category recognition.
        assertTrue(Logic.isCallCategory("call"))
        assertFalse(Logic.isCallCategory("msg"))
        assertFalse(Logic.isCallCategory(null))
        // Ringing: call notification announces, ordinary message waits.
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(ringing = true, isCallNotification = true)
            )
        )
        assertEquals(
            "响铃中",
            Logic.ignoreReason(baseInput().copy(ringing = true))
        )
        // Answered: everything stops, announcement included.
        assertEquals(
            "通话中",
            Logic.ignoreReason(
                baseInput().copy(inCall = true, isCallNotification = true)
            )
        )
        // Call announcement still obeys silent / DND / volume rules.
        assertEquals(
            "手机静音或震动",
            Logic.ignoreReason(
                baseInput().copy(
                    ringing = true, isCallNotification = true,
                    ringerSilentOrVibrate = true
                )
            )
        )
        assertEquals(
            "勿扰模式",
            Logic.ignoreReason(
                baseInput().copy(
                    ringing = true, isCallNotification = true,
                    doNotDisturb = true
                )
            )
        )
        assertEquals(
            "媒体音量是 0",
            Logic.ignoreReason(
                baseInput().copy(
                    ringing = true, isCallNotification = true,
                    mediaVolumeZero = true
                )
            )
        )
        // Engine gate: ringing lets only the announcement speak,
        // answered lets nothing speak, normal lets everything.
        assertTrue(Logic.canSpeakInAudioMode(Logic.AUDIO_MODE_RINGTONE, true))
        assertFalse(Logic.canSpeakInAudioMode(Logic.AUDIO_MODE_RINGTONE, false))
        assertFalse(Logic.canSpeakInAudioMode(Logic.AUDIO_MODE_IN_CALL, true))
        assertFalse(
            Logic.canSpeakInAudioMode(Logic.AUDIO_MODE_IN_COMMUNICATION, true)
        )
        assertTrue(Logic.canSpeakInAudioMode(0, false))
        assertFalse(Logic.shouldStopForAudioMode(Logic.AUDIO_MODE_RINGTONE, true))
        assertTrue(Logic.shouldStopForAudioMode(Logic.AUDIO_MODE_RINGTONE, false))
        assertTrue(Logic.shouldStopForAudioMode(Logic.AUDIO_MODE_IN_CALL, true))
        // Who is calling, once.
        assertEquals("微信，张三来电", Logic.composeCallSpeech("微信", "张三", "语音通话"))
        assertEquals("电话，李四来电", Logic.composeCallSpeech("电话", "李四", ""))
        assertEquals("微信，语音通话", Logic.composeCallSpeech("微信", "", "语音通话"))
        assertEquals("电话 来电", Logic.composeCallSpeech("电话", "", ""))
    }

    @Test
    fun dndSwitchControlsBlocking() {
        // Default on: DND blocks.
        assertEquals(
            "勿扰模式",
            Logic.ignoreReason(baseInput().copy(doNotDisturb = true))
        )
        // Switched off: DND no longer blocks, call or message.
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(doNotDisturb = true, dndNoSpeak = false)
            )
        )
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(
                    doNotDisturb = true, dndNoSpeak = false,
                    ringing = true, isCallNotification = true
                )
            )
        )
        // Switch off does not disable other rules.
        assertEquals(
            "手机静音或震动",
            Logic.ignoreReason(
                baseInput().copy(
                    doNotDisturb = true, dndNoSpeak = false,
                    ringerSilentOrVibrate = true
                )
            )
        )
    }

    @Test
    fun listenerRecoveryDecision() {
        assertEquals(
            Logic.ListenerRecovery.NONE,
            Logic.listenerRecovery(accessGranted = false, connected = false, rebindAlreadyTried = false)
        )
        assertEquals(
            Logic.ListenerRecovery.NONE,
            Logic.listenerRecovery(accessGranted = true, connected = true, rebindAlreadyTried = false)
        )
        assertEquals(
            Logic.ListenerRecovery.REBIND,
            Logic.listenerRecovery(accessGranted = true, connected = false, rebindAlreadyTried = false)
        )
        assertEquals(
            Logic.ListenerRecovery.TOGGLE_COMPONENT,
            Logic.listenerRecovery(accessGranted = true, connected = false, rebindAlreadyTried = true)
        )
    }

    @Test
    fun groupSummarySkippedOnlyWhenChildReallySpoke() {
        // 子真念过才跳过汇总；子只是存在（全被拦/失败）
        // 汇总照念，子在排队汇总等结果不终局跳过。
        assertEquals(
            Logic.SummarySpeakAction.SKIP,
            Logic.summarySpeakAction(
                isGroupSummary = true, skipSetting = false,
                summaryHasRealContent = true, childPresent = true,
                childSpoken = true, childPending = false,
            ),
        )
        assertEquals(
            Logic.SummarySpeakAction.SPEAK,
            Logic.summarySpeakAction(
                isGroupSummary = true, skipSetting = false,
                summaryHasRealContent = true, childPresent = true,
                childSpoken = false, childPending = false,
            ),
        )
        assertEquals(
            Logic.SummarySpeakAction.WAIT_FOR_CHILD,
            Logic.summarySpeakAction(
                isGroupSummary = true, skipSetting = false,
                summaryHasRealContent = true, childPresent = true,
                childSpoken = false, childPending = true,
            ),
        )
        // 真内容汇总即使开了合并通知不念，子全被拦也照念；
        // 计数汇总开了不念就跳过，没内容可带。
        assertEquals(
            Logic.SummarySpeakAction.SPEAK,
            Logic.summarySpeakAction(
                isGroupSummary = true, skipSetting = true,
                summaryHasRealContent = true, childPresent = true,
                childSpoken = false, childPending = false,
            ),
        )
        assertEquals(
            Logic.SummarySpeakAction.SKIP,
            Logic.summarySpeakAction(
                isGroupSummary = true, skipSetting = true,
                summaryHasRealContent = false, childPresent = true,
                childSpoken = false, childPending = true,
            ),
        )
        // Lone summary follows the setting, unless it carries real
        // content no child carries: then it must not be lost.
        assertFalse(Logic.shouldSkipGroupSummary(true, skipSetting = false, hasChildInGroup = false))
        assertTrue(Logic.shouldSkipGroupSummary(true, skipSetting = true, hasChildInGroup = false))
        assertFalse(
            Logic.shouldSkipGroupSummary(
                true, skipSetting = true, hasChildInGroup = false,
                summaryHasRealContent = true
            )
        )
        assertTrue(Logic.summaryHasRealContent("张三：晚上一起吃饭吗"))
        assertFalse(Logic.summaryHasRealContent("3条新消息"))
        assertFalse(Logic.summaryHasRealContent(""))
        // Children themselves are never skipped by this rule.
        assertFalse(Logic.shouldSkipGroupSummary(false, skipSetting = true, hasChildInGroup = true))
        // 判定层同口径：子真念过跳过、子排队等待、
        // 子全被拦（只存在）汇总照念。
        assertEquals(
            "合并通知，已跳过",
            Logic.ignoreReason(
                baseInput().copy(
                    isGroupSummary = true, groupHasChildren = true,
                    groupChildSpoken = true,
                    groupSummaryHasContent = true,
                )
            )
        )
        assertEquals(
            Logic.SUMMARY_WAITING_CHILD_REASON,
            Logic.ignoreReason(
                baseInput().copy(
                    isGroupSummary = true, groupHasChildren = true,
                    groupChildPending = true,
                    groupSummaryHasContent = true,
                )
            )
        )
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(
                    isGroupSummary = true, groupHasChildren = true,
                    groupSummaryHasContent = true,
                )
            )
        )
        assertNull(
            Logic.ignoreReason(baseInput().copy(isGroupSummary = true))
        )
    }

    @Test
    fun temporaryBlocksDoNotConsumeRegistrations() {
        // 临时拦截不提交已处理/水位/已念行/双包去重，
        // 解除后对账重试；终局决定才提交不再复活。
        for (reason in listOf(
            "总开关已暂停", "夜里不打扰时段", "勿扰模式",
            "媒体音量是 0", "亮屏时不念",
            "手机静音或震动", "通话中", "响铃中",
            Logic.SUMMARY_WAITING_CHILD_REASON,
            "排队太多，已跳过", "排队太久，已过期",
        )) {
            assertTrue(reason, Logic.isTemporaryBlock(reason))
        }
        for (reason in listOf(
            "不是勾选的应用", "合并通知，已跳过",
            "带不想听的词", "进行中的通知，已跳过",
            "重复的通知", "没有可念的内容", "没有新消息",
            "通知已划掉", "来电已结束",
        )) {
            assertFalse(reason, Logic.isTemporaryBlock(reason))
        }
        assertNull(Logic.blockKind(null))
        // 排队/引擎失败退避递增，对账不每轮重试刷屏。
        assertEquals(120_000L, Logic.failureRetryDelayMs(1))
        assertEquals(300_000L, Logic.failureRetryDelayMs(2))
        assertEquals(900_000L, Logic.failureRetryDelayMs(3))
        assertEquals(900_000L, Logic.failureRetryDelayMs(9))
    }

    @Test
    fun smsDualRepeatOnlyAfterCommitOrWhilePending() {
        val service = Logic.SMS_SERVICE_PACKAGE
        val smsApp = "com.example.sms"
        // 第一包静音被拦：没提交没占位，另一包带正文照念。
        assertFalse(
            Logic.smsDualPackageRepeat(
                committedPackage = null, committedPostTimeMs = 0L,
                pendingPackage = null, pendingPostTimeMs = 0L,
                packageName = smsApp, postTimeMs = 100_003L,
            )
        )
        // 第一包排队占位中：第二包先 hold，不念两遍。
        assertTrue(
            Logic.smsDualPackageRepeat(
                committedPackage = null, committedPostTimeMs = 0L,
                pendingPackage = service, pendingPostTimeMs = 100_000L,
                packageName = smsApp, postTimeMs = 100_003L,
            )
        )
        // 第一包真念成已提交：第二包重复跳过。
        assertTrue(
            Logic.smsDualPackageRepeat(
                committedPackage = service, committedPostTimeMs = 100_000L,
                pendingPackage = null, pendingPostTimeMs = 0L,
                packageName = smsApp, postTimeMs = 100_003L,
            )
        )
        // 同包真第二条不算双包重复；跨 5 秒也不算。
        assertFalse(
            Logic.smsDualPackageRepeat(
                committedPackage = smsApp, committedPostTimeMs = 100_000L,
                pendingPackage = smsApp, pendingPostTimeMs = 100_000L,
                packageName = smsApp, postTimeMs = 100_003L,
            )
        )
        assertFalse(
            Logic.smsDualPackageRepeat(
                committedPackage = service, committedPostTimeMs = 100_000L,
                pendingPackage = service, pendingPostTimeMs = 100_000L,
                packageName = smsApp, postTimeMs = 106_000L,
            )
        )
    }

    @Test
    fun tickedCountOrEmptySummaryIslandForwardDeferred() {
        fun defer(
            summary: Boolean = true,
            delayed: Boolean = false,
            children: Boolean = false,
            content: Boolean = true,
            body: String = "3条新消息",
        ) = shouldDeferTickedSummaryIslandForward(
            isGroupSummary = summary,
            summaryDelayed = delayed,
            groupHasChildren = children,
            hasContent = content,
            body = body,
        )

        // 计数正文/空正文汇总、子通知未到：只延迟岛转发
        // 等子通知，朗读判定不动（不在此判定内）。
        assertTrue(defer())
        assertTrue(defer(body = ""))
        assertTrue(defer(body = "[2条]"))
        // 正文有真实内容走整条延迟，不只延迟岛转发。
        assertFalse(defer(body = "张三：晚上一起吃饭吗"))
        // 子通知已到：立即转发，岛侧按有子过滤不弹汇总。
        assertFalse(defer(children = true))
        // 已等过一轮不再延迟，汇总作唯一载体照常弹。
        assertFalse(defer(delayed = true))
        // 非汇总/没内容可弹不延迟。
        assertFalse(defer(summary = false))
        assertFalse(defer(content = false, body = ""))
    }

    @Test
    fun summaryForwardRoundsAndReplayDnd() {
        assertEquals(
            SummaryForwardAction.Drop,
            summaryForwardAction(false, false, 1, 3),
        )
        assertEquals(
            SummaryForwardAction.Drop,
            summaryForwardAction(true, true, 1, 3),
        )
        assertEquals(
            SummaryForwardAction.WaitMore,
            summaryForwardAction(true, false, 1, 3),
        )
        assertEquals(
            SummaryForwardAction.WaitMore,
            summaryForwardAction(true, false, 2, 3),
        )
        assertEquals(
            SummaryForwardAction.Forward,
            summaryForwardAction(true, false, 3, 3),
        )
        assertTrue(resolveReplayDndBlocked(true, false))
        assertFalse(resolveReplayDndBlocked(false, true))
        assertTrue(resolveReplayDndBlocked(null, true))
        assertFalse(resolveReplayDndBlocked(null, false))
    }

    @Test
    fun progressLikeFiltering() {
        assertTrue(Logic.isProgressLike(isOngoing = true, category = "progress", hasProgress = false))
        assertFalse(Logic.isProgressLike(isOngoing = false, category = null, hasProgress = true))
        // Finished progress is a completion notification: speak it.
        assertFalse(
            Logic.isProgressLike(
                isOngoing = true, category = "progress", hasProgress = true,
                progress = 100, progressMax = 100
            )
        )
        assertTrue(
            Logic.isProgressLike(
                isOngoing = true, category = "progress", hasProgress = true,
                progress = 40, progressMax = 100
            )
        )
        assertTrue(Logic.isProgressLike(isOngoing = true, category = "transport", hasProgress = false))
        assertFalse(Logic.isProgressLike(isOngoing = true, category = "msg", hasProgress = false))
        assertFalse(Logic.isProgressLike(isOngoing = false, category = "msg", hasProgress = false))
        assertEquals(
            "进行中的通知，已跳过",
            Logic.ignoreReason(baseInput().copy(isProgressLike = true))
        )
    }

    private fun baseInput() = Logic.Input(
        masterEnabled = true,
        appSelected = true,
        isGroupSummary = false,
        skipGroupSummary = false,
        quietEnabled = false,
        inQuietWindow = false,
        screenOnSpeak = true,
        screenInteractiveAndUnlocked = false,
        silentNoSpeak = true,
        ringerSilentOrVibrate = false,
        inCall = false,
        hasIgnoreWord = false,
        dedupeEnabled = true,
        isRepeat = false,
        hasContent = true
    )

    @Test
    fun decisionReasons() {
        assertNull(Logic.ignoreReason(baseInput()))
        assertEquals(
            "总开关已暂停",
            Logic.ignoreReason(baseInput().copy(masterEnabled = false))
        )
        assertEquals(
            "不是勾选的应用",
            Logic.ignoreReason(baseInput().copy(appSelected = false))
        )
        assertEquals(
            "手机静音或震动",
            Logic.ignoreReason(baseInput().copy(ringerSilentOrVibrate = true))
        )
        assertEquals(
            "重复的通知",
            Logic.ignoreReason(baseInput().copy(isRepeat = true))
        )
        assertEquals(
            "媒体音量是 0",
            Logic.ignoreReason(baseInput().copy(mediaVolumeZero = true))
        )
        assertEquals(
            "勿扰模式",
            Logic.ignoreReason(baseInput().copy(doNotDisturb = true))
        )
        // Group summaries are spoken unless the user turns the skip on.
        assertNull(Logic.ignoreReason(baseInput().copy(isGroupSummary = true)))
        assertEquals(
            "合并通知，已跳过",
            Logic.ignoreReason(
                baseInput().copy(isGroupSummary = true, skipGroupSummary = true)
            )
        )
    }

    @Test
    fun historyPruneKeepsExactly24Hours() {
        val now = 1_700_000_000_000L
        val day = Logic.HISTORY_RETENTION_MS
        assertEquals(24L * 60 * 60 * 1000, day)
        // Newest first: fresh, exactly 24h old, 1ms older, ancient.
        val stamps = listOf(now, now - day, now - day - 1, now - 7 * day)
        val kept = Logic.pruneRecentRecords(
            stamps, now, Logic.HISTORY_MAX_ENTRIES
        ) { it }
        assertEquals(listOf(now, now - day), kept)
    }

    @Test
    fun historyPruneCapsAt50() {
        val now = 1_700_000_000_000L
        // 60 fresh records, newest first: only the newest 50 stay.
        val stamps = (0 until 60).map { now - it * 60_000L }
        val kept = Logic.pruneRecentRecords(
            stamps, now, Logic.HISTORY_MAX_ENTRIES
        ) { it }
        assertEquals(50, kept.size)
        assertEquals(now, kept.first())
        assertEquals(now - 49 * 60_000L, kept.last())
        // Cap and age together: old ones go even under the cap.
        val mixed = (0 until 10).map { now - it * 60_000L } +
            listOf(now - Logic.HISTORY_RETENTION_MS - 1)
        assertEquals(
            10,
            Logic.pruneRecentRecords(
                mixed, now, Logic.HISTORY_MAX_ENTRIES
            ) { it }.size
        )
    }

    @Test
    fun spokenRecordsPruneSameRetention() {
        val now = 1_700_000_000_000L
        val day = Logic.HISTORY_RETENTION_MS
        val records = listOf(1 to now, 2 to now - day, 3 to now - day - 1)
        val kept = Logic.pruneRecentRecords(records, now, 20) { it.second }
        assertEquals(listOf(1, 2), kept.map { it.first })
        // Catch-up entry stamped old and prepended: sorted newest
        // first, cap keeps the newest, not the prepended old one.
        val scrambled = listOf(now - 3_600_000L) +
            (0 until 60).map { now - it * 60_000L }
        val capped = Logic.pruneRecentRecords(
            scrambled, now, Logic.HISTORY_MAX_ENTRIES
        ) { it }
        assertEquals(now, capped.first())
        assertEquals(now - 49 * 60_000L, capped.last())
    }

    @Test
    fun preStartFailureRetriesOnceOnly() {
        // Failed before starting, never retried: rebuild and retry.
        assertEquals(
            Logic.PreStartFailureAction.RETRY_ONCE,
            Logic.preStartFailureAction(started = false, alreadyRetried = false)
        )
        // Second pre-start failure: give up, report failed.
        assertEquals(
            Logic.PreStartFailureAction.FAIL,
            Logic.preStartFailureAction(started = false, alreadyRetried = true)
        )
    }

    @Test
    fun startedUtteranceNeverRetried() {
        assertEquals(
            Logic.PreStartFailureAction.FAIL,
            Logic.preStartFailureAction(started = true, alreadyRetried = false)
        )
        assertEquals(
            Logic.PreStartFailureAction.FAIL,
            Logic.preStartFailureAction(started = true, alreadyRetried = true)
        )
    }

    @Test
    fun engineShutsDownOnlyWhenQueueEmpty() {
        assertTrue(Logic.shouldShutdownEngine(queueEmpty = true, hasCurrent = false))
        assertFalse(Logic.shouldShutdownEngine(queueEmpty = false, hasCurrent = false))
        assertFalse(Logic.shouldShutdownEngine(queueEmpty = true, hasCurrent = true))
        assertFalse(Logic.shouldShutdownEngine(queueEmpty = false, hasCurrent = true))
    }

    @Test
    fun staleEngineCallbacksIgnored() {
        // Current generation + current utterance: counts.
        assertTrue(Logic.isCurrentEngineCallback(3, 3, "dustspeak-7", "dustspeak-7"))
        // Late callback from the shut-down previous engine.
        assertFalse(Logic.isCurrentEngineCallback(2, 3, "dustspeak-7", "dustspeak-7"))
        // Old utterance on the current engine.
        assertFalse(Logic.isCurrentEngineCallback(3, 3, "dustspeak-6", "dustspeak-7"))
        // Null ids never count.
        assertFalse(Logic.isCurrentEngineCallback(3, 3, null, "dustspeak-7"))
        assertFalse(Logic.isCurrentEngineCallback(3, 3, "dustspeak-7", null))
    }

    @Test
    fun callAnnouncementDroppedAfterRingingEnds() {
        // While ringing the announcement speaks, ordinary drops.
        assertFalse(
            Logic.shouldDropQueuedItem(Logic.AUDIO_MODE_RINGTONE, true)
        )
        assertTrue(
            Logic.shouldDropQueuedItem(Logic.AUDIO_MODE_RINGTONE, false)
        )
        // Ringing over: announcement is not made up late.
        assertTrue(Logic.shouldDropQueuedItem(0, true))
        assertFalse(Logic.shouldDropQueuedItem(0, false))
        // Answered call drops everything.
        assertTrue(
            Logic.shouldDropQueuedItem(Logic.AUDIO_MODE_IN_CALL, true)
        )
        assertTrue(
            Logic.shouldDropQueuedItem(Logic.AUDIO_MODE_IN_CALL, false)
        )
    }

    @Test
    fun notificationSwitchTextFollowsMaster() {
        assertEquals(
            "朗读中" to "暂停朗读",
            Logic.notificationSwitchText(masterEnabled = true)
        )
        assertEquals(
            "已暂停" to "继续朗读",
            Logic.notificationSwitchText(masterEnabled = false)
        )
    }

    @Test
    fun notificationSwitchForegroundWhenServiceRunning() {
        // On + listener running: foreground notification, which the
        // system guarantees to show (plain ones get hidden on vivo).
        assertEquals(
            Logic.NotificationSwitchMode.FOREGROUND,
            Logic.notificationSwitchMode(switchOn = true, serviceRunning = true)
        )
        // On but service not up yet: plain for now, upgraded when
        // the listener connects.
        assertEquals(
            Logic.NotificationSwitchMode.PLAIN,
            Logic.notificationSwitchMode(switchOn = true, serviceRunning = false)
        )
        // Off: cancel and stop foreground, service running or not;
        // never start foreground with the switch off.
        assertEquals(
            Logic.NotificationSwitchMode.CANCEL,
            Logic.notificationSwitchMode(switchOn = false, serviceRunning = true)
        )
        assertEquals(
            Logic.NotificationSwitchMode.CANCEL,
            Logic.notificationSwitchMode(switchOn = false, serviceRunning = false)
        )
    }

    @Test
    fun cleanSpeechDropsLeadingCount() {
        assertEquals("张三", Logic.cleanSpeechText("[3条]张三"))
        assertEquals("张三", Logic.cleanSpeechText("[12条] 张三"))
        assertEquals("张三", Logic.cleanSpeechText("［3条］张三"))
        // Only at the start; a count later in the text stays.
        assertEquals("共[3条]消息", Logic.cleanSpeechText("共[3条]消息"))
        // Composed speech cleans title and body, original untouched
        // (history keeps the raw title/body).
        assertEquals(
            "微信。张三。在吗",
            Logic.composeSpeech("微信", "[3条]张三", "[2条]在吗", 0, 0)
        )
    }

    @Test
    fun cleanSpeechReadsUrlAsLink() {
        assertEquals(
            "看这个：链接",
            Logic.cleanSpeechText("看这个：https://example.com/a/b?x=1")
        )
        assertEquals(
            "链接",
            Logic.cleanSpeechText("http://example.com/path")
        )
        // Sentence punctuation after the address is kept.
        assertEquals(
            "地址是链接。",
            Logic.cleanSpeechText("地址是https://example.com/a。")
        )
        assertEquals(
            "微信。张三。链接",
            Logic.composeSpeech(
                "微信", "张三", "https://example.com/x", 0, 0
            )
        )
    }

    @Test
    fun cleanSpeechCollapsesRepeatedPunctuation() {
        assertEquals("真的吗？", Logic.cleanSpeechText("真的吗？？？"))
        assertEquals("好！", Logic.cleanSpeechText("好！！！"))
        assertEquals("嗯。", Logic.cleanSpeechText("嗯。。。"))
        // Different punctuation side by side is left alone.
        assertEquals("什么？！", Logic.cleanSpeechText("什么？！"))
    }

    @Test
    fun cleanSpeechDropsEmoji() {
        assertEquals("你好", Logic.cleanSpeechText("你好😀😀"))
        assertEquals("收到", Logic.cleanSpeechText("👍收到❤️"))
        assertEquals("好。", Logic.cleanSpeechText("好 🎉。"))
        assertEquals("", Logic.cleanSpeechText("😀🎉"))
    }

    @Test
    fun cleanSpeechLeavesNormalTextAlone() {
        assertEquals(
            "明天下午三点在公司楼下见，带上身份证。",
            Logic.cleanSpeechText("明天下午三点在公司楼下见，带上身份证。")
        )
        assertEquals(
            "Your code is 123456.",
            Logic.cleanSpeechText("Your code is 123456.")
        )
        assertEquals(
            "微信。张三。晚上一起吃饭吗？",
            Logic.composeSpeech("微信", "张三", "晚上一起吃饭吗？", 0, 0)
        )
    }

    @Test
    fun chineseVoiceDetectionIsGenerous() {
        // Any of the three setLanguage attempts available counts:
        // 0 = available, 1/2 = country/variant available.
        assertTrue(Logic.hasChineseVoice(listOf(0), emptyList()))
        assertTrue(Logic.hasChineseVoice(listOf(-1, 1), emptyList()))
        assertTrue(Logic.hasChineseVoice(listOf(-2, -1, 2), emptyList()))
        // All three missing/not-supported, but the engine lists a
        // zh language: still counts as having Chinese.
        assertTrue(
            Logic.hasChineseVoice(listOf(-1, -2, -1), listOf("en", "zh"))
        )
        assertTrue(
            Logic.hasChineseVoice(listOf(-1, -1, -1), listOf("ZH"))
        )
        // Nothing anywhere: no Chinese detected. Speech is still
        // attempted with the default voice; this alone is not a
        // failure (see below).
        assertFalse(
            Logic.hasChineseVoice(listOf(-1, -2, -1), listOf("en", "ja"))
        )
        assertFalse(Logic.hasChineseVoice(emptyList(), emptyList()))
    }

    @Test
    fun noChineseVoiceOnlyBlamedWhenSpeakingFails() {
        // No Chinese detected + speak() ERROR / onError: the
        // missing voice is named as the reason.
        assertTrue(
            Logic.isNoChineseVoiceFailure(
                chineseVoiceDetected = false, speakOrErrorFailed = true
            )
        )
        // No Chinese detected but speech worked (or only timed
        // out): not a missing-voice failure.
        assertFalse(
            Logic.isNoChineseVoiceFailure(
                chineseVoiceDetected = false, speakOrErrorFailed = false
            )
        )
        // Chinese detected and speaking failed: plain engine error.
        assertFalse(
            Logic.isNoChineseVoiceFailure(
                chineseVoiceDetected = true, speakOrErrorFailed = true
            )
        )
        assertFalse(
            Logic.isNoChineseVoiceFailure(
                chineseVoiceDetected = true, speakOrErrorFailed = false
            )
        )
    }

    @Test
    fun announcedCallKeysExpireAndPrune() {
        val now = 1_000_000L
        val ttl = Logic.ANNOUNCED_CALL_TTL_MS
        val announced = mapOf(
            "fresh" to now - 1_000,
            "stale" to now - ttl,
            "gone" to now - 1_000,
            // Clock moved backwards after announcing: a timestamp
            // in the future must not block announcements.
            "future" to now + 1_000
        )
        assertTrue(Logic.isCallAnnounced(announced, "fresh", now))
        // Exactly at the TTL the key no longer blocks.
        assertFalse(Logic.isCallAnnounced(announced, "stale", now))
        assertFalse(Logic.isCallAnnounced(announced, "never", now))
        assertFalse(Logic.isCallAnnounced(announced, "future", now))
        // Reconnect prune: only still-active, unexpired keys stay;
        // the future-dated key is dropped even while still active.
        assertEquals(
            mapOf("fresh" to now - 1_000),
            Logic.pruneAnnouncedCallKeys(
                announced, setOf("fresh", "stale", "future"), now
            )
        )
        assertEquals(
            emptyMap<String, Long>(),
            Logic.pruneAnnouncedCallKeys(announced, emptySet(), now)
        )
    }

    @Test
    fun stopCurrentWhileRebuildingPopsOnlyQueueHead() {
        val queue = ArrayDeque(listOf("first", "second", "third"))
        assertEquals("first", Logic.popQueueHead(queue))
        // Everything behind the head stays queued, in order.
        assertEquals(listOf("second", "third"), queue.toList())
        assertEquals("second", Logic.popQueueHead(queue))
        assertEquals("third", Logic.popQueueHead(queue))
        assertNull(Logic.popQueueHead(queue))
        assertTrue(queue.isEmpty())
    }

    @Test
    fun dndWhitelistAndSilentChannel() {
        // Priority DND: only the real whitelist passes -- bypass
        // channel, or ranking matches the filter. High importance
        // alone is not a whitelist entry.
        assertFalse(Logic.dndBlocks(Logic.FILTER_PRIORITY, true, 2, "msg"))
        assertTrue(
            Logic.dndBlocks(
                Logic.FILTER_PRIORITY, false, Logic.IMPORTANCE_HIGH, "msg"
            )
        )
        assertFalse(
            Logic.dndBlocks(
                Logic.FILTER_PRIORITY, false, Logic.IMPORTANCE_DEFAULT,
                "msg", matchesInterruptionFilter = true
            )
        )
        assertTrue(
            Logic.dndBlocks(
                Logic.FILTER_PRIORITY, false, Logic.IMPORTANCE_DEFAULT, "msg"
            )
        )
        assertFalse(Logic.dndBlocks(Logic.FILTER_ALL, false, 1, "msg"))
        assertFalse(Logic.dndBlocks(Logic.FILTER_ALARMS, false, 3, "alarm"))
        assertTrue(Logic.dndBlocks(Logic.FILTER_ALARMS, false, 3, "msg"))
        assertTrue(Logic.dndBlocks(Logic.FILTER_NONE, false, 4, "msg"))
        // Total silence blocks everything: bypass channel,
        // alarm/call category and ranking match included.
        assertTrue(Logic.dndBlocks(Logic.FILTER_NONE, true, 4, "call"))
        assertTrue(Logic.dndBlocks(Logic.FILTER_NONE, true, 4, "alarm"))
        assertTrue(
            Logic.dndBlocks(
                Logic.FILTER_NONE, true, 4, "call",
                matchesInterruptionFilter = true
            )
        )
        // Silent channel does not block speech (DustSpeak rule):
        // ignoreReason takes no channel-importance fact at all,
        // and the island pops the same notifications it reads.
        assertNull(Logic.ignoreReason(baseInput()))
        // Silent-ringer and DND switches are independent.
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(
                    silentNoSpeak = false, ringerSilentOrVibrate = true,
                    dndNoSpeak = true, doNotDisturb = false
                )
            )
        )
        assertEquals(
            "勿扰模式",
            Logic.ignoreReason(
                baseInput().copy(
                    silentNoSpeak = false, ringerSilentOrVibrate = true,
                    dndNoSpeak = true, doNotDisturb = true
                )
            )
        )
        // Bluetooth output: phone stream 0 does not silence.
        assertTrue(Logic.mediaVolumeBlocks(true, bluetoothOutput = false))
        assertFalse(Logic.mediaVolumeBlocks(true, bluetoothOutput = true))
        assertFalse(Logic.mediaVolumeBlocks(false, bluetoothOutput = false))
    }

    @Test
    fun voipIncomingAndStuckMode() {
        assertTrue(
            Logic.isVoipIncomingCall(
                Logic.AUDIO_MODE_IN_COMMUNICATION, true,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = 60_000
            )
        )
        // Age cap: a stale call notification is not ringing
        // forever, full-screen intent or not.
        assertFalse(
            Logic.isVoipIncomingCall(
                Logic.AUDIO_MODE_IN_COMMUNICATION, true,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = Logic.VOIP_INCOMING_MAX_AGE_MS + 1
            )
        )
        assertFalse(
            Logic.isVoipIncomingCall(
                Logic.AUDIO_MODE_IN_COMMUNICATION, true,
                usesChronometer = false, hasFullScreenIntent = false,
                notificationAgeMs = 16_000
            )
        )
        // Answered VoIP call carries the timer: not incoming.
        assertFalse(
            Logic.isVoipIncomingCall(
                Logic.AUDIO_MODE_IN_COMMUNICATION, true,
                usesChronometer = true, hasFullScreenIntent = true,
                notificationAgeMs = 1_000
            )
        )
        assertFalse(
            Logic.isVoipIncomingCall(
                Logic.AUDIO_MODE_IN_COMMUNICATION, false,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = 1_000
            )
        )
        // Pre-start re-judgement from fresh facts: still ringing
        // speaks; answered while queued drops every way it shows.
        assertTrue(
            Logic.shouldSpeakVoipAnnouncement(
                Logic.AUDIO_MODE_IN_COMMUNICATION,
                activeCallNotificationPresent = true,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = 5_000
            )
        )
        // Answered: call timer now showing.
        assertFalse(
            Logic.shouldSpeakVoipAnnouncement(
                Logic.AUDIO_MODE_IN_COMMUNICATION,
                activeCallNotificationPresent = true,
                usesChronometer = true, hasFullScreenIntent = true,
                notificationAgeMs = 5_000
            )
        )
        // Answered/ended: notification gone.
        assertFalse(
            Logic.shouldSpeakVoipAnnouncement(
                Logic.AUDIO_MODE_IN_COMMUNICATION,
                activeCallNotificationPresent = false,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = 5_000
            )
        )
        // Full-screen intent gone and past the no-FSI age cap.
        assertFalse(
            Logic.shouldSpeakVoipAnnouncement(
                Logic.AUDIO_MODE_IN_COMMUNICATION,
                activeCallNotificationPresent = true,
                usesChronometer = false, hasFullScreenIntent = false,
                notificationAgeMs =
                    Logic.VOIP_INCOMING_NO_FSI_MAX_AGE_MS + 1
            )
        )
        // Too old to still be ringing, FSI or not.
        assertFalse(
            Logic.shouldSpeakVoipAnnouncement(
                Logic.AUDIO_MODE_IN_COMMUNICATION,
                activeCallNotificationPresent = true,
                usesChronometer = false, hasFullScreenIntent = true,
                notificationAgeMs = Logic.VOIP_INCOMING_MAX_AGE_MS + 1
            )
        )
        assertTrue(
            Logic.stuckCommunicationMode(
                Logic.AUDIO_MODE_IN_COMMUNICATION, false
            )
        )
        assertFalse(
            Logic.stuckCommunicationMode(
                Logic.AUDIO_MODE_IN_COMMUNICATION, null
            )
        )
        assertFalse(Logic.stuckCommunicationMode(0, false))
    }

    @Test
    fun recoveryLadderAndCatchUp() {
        assertEquals(Logic.RecoveryStep.REBIND, Logic.recoveryStep(0))
        assertEquals(Logic.RecoveryStep.REBIND, Logic.recoveryStep(2))
        assertEquals(
            Logic.RecoveryStep.TOGGLE_COMPONENT, Logic.recoveryStep(3)
        )
        assertEquals(Logic.RecoveryStep.GIVE_UP, Logic.recoveryStep(4))
        assertTrue(Logic.recoveryDelayMs(3) > Logic.recoveryDelayMs(0))
        // A disconnect mid-ladder must not restart at attempt 0:
        // no new ladder while one is climbing, so the running
        // ladder keeps its attempt and can reach toggle/give-up.
        assertNull(Logic.recoveryStartAttempt(recoveryInProgress = true))
        assertEquals(
            0, Logic.recoveryStartAttempt(recoveryInProgress = false)
        )

        val now = 10_000_000L
        // Posted while away: catch up. Posted before last alive: no.
        assertTrue(Logic.shouldCatchUp(now - 60_000, now - 300_000, now, false))
        assertFalse(Logic.shouldCatchUp(now - 600_000, now - 300_000, now, false))
        // Already recorded never repeats; stale never speaks late.
        assertFalse(Logic.shouldCatchUp(now - 60_000, now - 300_000, now, true))
        assertFalse(
            Logic.shouldCatchUp(
                now - Logic.CATCH_UP_MAX_AGE_MS - 1, now - 300_000, now, false
            )
        )
        // First connect: only the last few minutes.
        assertTrue(Logic.shouldCatchUp(now - 60_000, 0, now, false))
        assertFalse(Logic.shouldCatchUp(now - 3_600_000, 0, now, false))
    }

    @Test
    fun packageDiagnosticThrottled() {
        val now = 10_000_000L
        assertTrue(
            Logic.shouldRecordPackageDiagnostic(
                isDefaultSmsPackage = true, sameLabelAsTicked = false,
                anyTicked = true, masterEnabled = true,
                lastDiagnosticAtMs = 0, nowMs = now
            )
        )
        assertTrue(
            Logic.shouldRecordPackageDiagnostic(
                isDefaultSmsPackage = false, sameLabelAsTicked = true,
                anyTicked = true, masterEnabled = true,
                lastDiagnosticAtMs = 0, nowMs = now
            )
        )
        // Within the hour: no spam. Nothing ticked: no diagnostic.
        assertFalse(
            Logic.shouldRecordPackageDiagnostic(
                true, false, true, true, now - 60_000, now
            )
        )
        assertFalse(
            Logic.shouldRecordPackageDiagnostic(
                true, true, false, true, 0, now
            )
        )
        assertFalse(
            Logic.shouldRecordPackageDiagnostic(
                false, false, true, true, 0, now
            )
        )
    }

    @Test
    fun queuePriorityExpiryAndFlood() {
        assertEquals(
            Logic.PRIORITY_CALL,
            Logic.queuePriority("call", 4, false, true, false)
        )
        assertEquals(
            Logic.PRIORITY_MANUAL,
            Logic.queuePriority(null, -1000, false, false, true)
        )
        assertEquals(
            Logic.PRIORITY_IMPORTANT,
            Logic.queuePriority("msg", 3, false, false, false)
        )
        assertEquals(
            Logic.PRIORITY_IMPORTANT,
            Logic.queuePriority(null, 3, true, false, false)
        )
        assertEquals(
            Logic.PRIORITY_NORMAL,
            Logic.queuePriority(null, 3, false, false, false)
        )
        // Insert: important ahead of normal, FIFO inside priority.
        assertEquals(1, Logic.queueInsertIndex(listOf(50, 0, 0), 50))
        assertEquals(0, Logic.queueInsertIndex(listOf(0, 0), 80))
        assertEquals(2, Logic.queueInsertIndex(listOf(50, 50), 0))
        // Flood: oldest lowest evicted; important never by normal.
        assertEquals(1, Logic.queueEvictionIndex(listOf(50, 0, 0), 0))
        assertEquals(-1, Logic.queueEvictionIndex(listOf(50, 50), 0))
        assertEquals(0, Logic.queueEvictionIndex(listOf(50, 50), 100))
        assertEquals(-1, Logic.queueEvictionIndex(listOf(80, 80), 50))
        // Expiry tiers: 5 minutes unless the call gate really
        // held the item (actuallyHeld), then 15, never forever.
        // The hold policy alone (actuallyHeld=false, what every
        // notification item enqueues with) stays on 5 minutes.
        assertEquals(5L * 60_000, Logic.queueExpiryMs(false))
        assertEquals(15L * 60_000, Logic.queueExpiryMs(true))
        assertFalse(Logic.isQueueItemExpired(0, 4 * 60_000, false))
        assertTrue(Logic.isQueueItemExpired(0, 6 * 60_000, false))
        assertFalse(Logic.isQueueItemExpired(0, 6 * 60_000, true))
        assertTrue(Logic.isQueueItemExpired(0, 16 * 60_000, true))
    }

    @Test
    fun messagingSpeaksAllNewSkipsSelfAndOld() {
        val messages = listOf(
            Logic.ChatMessage("张三", "第一条", 100, false),
            Logic.ChatMessage("我", "我发的", 200, true),
            Logic.ChatMessage("李四", "第二条", 300, false)
        )
        val firstResult = Logic.composeMessaging(
            "家人群", isGroup = true, messages, lastSeen = null,
            nowMs = 100_000L,
        )
        assertEquals("家人群", firstResult.title)
        assertEquals("张三：第一条；李四：第二条", firstResult.body)
        assertEquals(300L, firstResult.seen.timeMs)
        assertTrue(firstResult.hasFresh)
        // Update of the same notification: only the new message.
        val body2 = Logic.composeMessaging(
            "家人群", true,
            messages + Logic.ChatMessage("张三", "第三条", 400, false),
            lastSeen = firstResult.seen, nowMs = 100_000L,
        ).body
        assertEquals("张三：第三条", body2)
        // One-to-one: sender is the title, body is just the text.
        val (title3, body3, _) = Logic.composeMessaging(
            "", false,
            listOf(Logic.ChatMessage("张三", "在吗", 100, false)), 0,
            nowMs = 100_000L,
        )
        assertEquals("张三", title3)
        assertEquals("在吗", body3)
        // Same millisecond: a new copy at the watermark time is
        // not lost, a plain repost of the same list is silent.
        val first = Logic.composeMessaging(
            "家人群", true,
            listOf(Logic.ChatMessage("张三", "好的", 500, false)),
            lastSeen = null, nowMs = 100_000L,
        )
        assertEquals("张三：好的", first.body)
        val repost = Logic.composeMessaging(
            "家人群", true,
            listOf(Logic.ChatMessage("张三", "好的", 500, false)),
            lastSeen = first.seen, nowMs = 100_000L,
        )
        assertEquals("", repost.body)
        // No new message: hasFresh=false so the title is kept
        // for island/history but never spoken on its own; the
        // watermark still stands at the handled message.
        assertFalse(repost.hasFresh)
        assertEquals("家人群", repost.title)
        assertEquals(500L, repost.seen.timeMs)
        val sameMsNew = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage("张三", "好的", 500, false),
                Logic.ChatMessage("张三", "好的", 500, false),
                Logic.ChatMessage("李四", "收到", 500, false)
            ),
            lastSeen = first.seen, nowMs = 100_000L,
        )
        assertEquals("张三：好的；李四：收到", sameMsNew.body)
        assertTrue(sameMsNew.hasFresh)
        // Own message at the newest time: empty body, watermark
        // still advances past it (no EXTRA_TEXT resurrection is
        // the extraction layer's job, tested by construction).
        val selfOnly = Logic.composeMessaging(
            "家人群", true,
            listOf(Logic.ChatMessage("我", "我发的", 600, true)),
            lastSeen = sameMsNew.seen, nowMs = 100_000L,
        )
        assertEquals("", selfOnly.body)
        assertEquals(600L, selfOnly.seen.timeMs)
        // Own message only: nothing fresh to speak, title kept,
        // watermark advanced past it as before.
        assertFalse(selfOnly.hasFresh)
        assertEquals("家人群", selfOnly.title)
    }

    @Test
    fun verificationCodeNeverTruncatedAndDigitsSpaced() {
        val text = "【银行】您正在登录，验证码 482913，5分钟内有效，请勿泄露给任何人"
        assertEquals("482913", Logic.extractVerificationCode(text))
        assertEquals(
            "1234",
            Logic.extractVerificationCode("1234是您的校验码")
        )
        assertNull(Logic.extractVerificationCode("订单金额123456元"))
        val truncated = Logic.truncateSpeech(text, 10)
        assertTrue(truncated.contains("4 8 2 9 1 3"))
        // Long digit runs spaced, amounts and short numbers left.
        assertEquals(
            "电话 1 3 8 0 0 1 3 8 0 0 0",
            Logic.speakDigits("电话13800138000")
        )
        assertEquals("金额1234.56元", Logic.speakDigits("金额1234.56元"))
        assertEquals("3条消息", Logic.speakDigits("3条消息"))
        assertEquals(
            "信息。验证码是 4 8 2 9 1 3",
            Logic.composeSpeech("信息", "", "验证码是482913", 0, 0)
        )
        assertEquals(
            "电话，1 3 8 0 0 1 3 8 0 0 0来电",
            Logic.composeCallSpeech("电话", "13800138000", "")
        )
    }

    @Test
    fun ignoreWordsSpaceDunhaoAndCaps() {
        assertEquals(
            listOf("广告", "优惠", "抽奖", "返利"),
            Logic.parseIgnoreWords("广告 优惠、抽奖，返利")
        )
        // English phrase keeps its space.
        assertEquals(
            listOf("limited offer"),
            Logic.parseIgnoreWords("limited offer")
        )
        // Overlong entries dropped, duplicates removed, count capped.
        val long = "广".repeat(Logic.IGNORE_WORD_MAX_LENGTH + 1)
        assertEquals(
            listOf("广告"),
            Logic.parseIgnoreWords("广告，广告，$long")
        )
        val many = (1..200).joinToString("，") { "词$it" }
        assertEquals(
            Logic.IGNORE_WORD_MAX_COUNT,
            Logic.parseIgnoreWords(many).size
        )
    }

    @Test
    fun dedupeIdentityDistinguishesNotifications() {
        val a = Logic.dedupeHash("pkg", "key1", "张三", "好的")
        val b = Logic.dedupeHash("pkg", "key2", "张三", "好的")
        val c = Logic.dedupeHash("pkg", "key1", "张三", "好的", 200)
        // Same text, different notification: not a repeat.
        assertTrue(a != b)
        // Same conversation, newer identical message: not a repeat.
        assertTrue(a != c)
        assertEquals(a, Logic.dedupeHash("pkg", "key1", "张三", "好的"))
    }

    @Test
    fun circleNeverFakeOnAndShakeDebounce() {
        assertEquals(
            Logic.CircleState.NO_APPS_TICKED,
            Logic.circleState(
                speaking = false, permissionGranted = true,
                connected = true, masterEnabled = true, selectedCount = 0
            )
        )
        assertEquals(
            Logic.CircleState.ON,
            Logic.circleState(false, true, true, true, 3)
        )
        assertEquals(
            Logic.CircleState.NOT_CONNECTED,
            Logic.circleState(false, true, false, true, 3)
        )
        assertFalse(Logic.shouldAcceptShake(1_000, 500))
        assertTrue(Logic.shouldAcceptShake(2_000, 500))
    }

    @Test
    fun removalReasonsDropQueued() {
        assertTrue(Logic.shouldDropOnRemoval(2)) // user swipe
        assertTrue(Logic.shouldDropOnRemoval(1)) // click
        assertTrue(Logic.shouldDropOnRemoval(8)) // app cancel
        // 12: member of a canceled group (whole group swiped) drops.
        assertTrue(Logic.shouldDropOnRemoval(12))
        // 13: group optimisation only -- never drops, never clears keys.
        assertFalse(Logic.shouldDropOnRemoval(13))
    }

    @Test
    fun listenerDeafDetection() {
        // 连上后有晚 2 分钟以上的新通知且没投递：绑着但聋了。
        assertTrue(Logic.isListenerDeaf(1_000, 1_000, 200_000, 0L, 200_000L))
        // 刚连上/有投递/没新通知：不误判。
        assertFalse(Logic.isListenerDeaf(1_000, 1_000, 60_000, 0L, 60_000L))
        assertFalse(Logic.isListenerDeaf(1_000, 190_000, 200_000, 0L, 200_000L))
        assertFalse(Logic.isListenerDeaf(0, 0, 200_000, 0L, 200_000L))
        assertFalse(Logic.isListenerDeaf(1_000, 1_000, 0, 0L, 0L))
    }

    @Test
    fun summaryForwardUnreadableListAndChildWindow() {
        // Active list transiently unreadable: wait, do not drop.
        assertEquals(
            SummaryForwardAction.WaitMore,
            summaryForwardAction(null, false, 1, 3),
        )
        assertEquals(
            SummaryForwardAction.WaitMore,
            summaryForwardAction(null, false, 2, 3),
        )
        // Rounds exhausted and still unreadable: drop the
        // stale post, never forward possibly-changed content.
        assertEquals(
            SummaryForwardAction.Drop,
            summaryForwardAction(null, false, 3, 3),
        )
        // Readable and still active at the last round: forward.
        assertEquals(
            SummaryForwardAction.Forward,
            summaryForwardAction(true, false, 3, 3),
        )
        // Children already present still drop the summary.
        assertEquals(
            SummaryForwardAction.Drop,
            summaryForwardAction(null, true, 1, 3),
        )
        // Old child from a previous message must not kill a
        // fresh summary; a near-simultaneous child counts.
        val summaryAt = 1_000_000L
        assertFalse(groupChildCounts(summaryAt - 30_000L, summaryAt))
        assertFalse(groupChildCounts(summaryAt - 60_000L, summaryAt))
        assertTrue(groupChildCounts(summaryAt - 5_000L, summaryAt))
        assertTrue(groupChildCounts(summaryAt, summaryAt))
        assertTrue(groupChildCounts(summaryAt + 7_000L, summaryAt))
        // Slow app: child handled first, summary arrives
        // 30-120s later as the same content's aggregate --
        // counts, so the summary does not pop a second time.
        assertTrue(
            groupChildCounts(
                summaryAt - 30_000L, summaryAt,
                firstSummaryAfterHandledChild = true,
            )
        )
        assertTrue(
            groupChildCounts(
                summaryAt - 120_000L, summaryAt,
                firstSummaryAfterHandledChild = true,
            )
        )
        assertFalse(
            groupChildCounts(
                summaryAt - 121_000L, summaryAt,
                firstSummaryAfterHandledChild = true,
            )
        )
        // Unchanged summary repost: old child still counts.
        assertTrue(
            groupChildCounts(
                summaryAt - 60_000L, summaryAt,
                summaryUnchanged = true,
            )
        )
        // Changed summary body (new content) with only an
        // old child: does not count, summary must pop.
        assertFalse(
            groupChildCounts(
                summaryAt - 30_000L, summaryAt,
                firstSummaryAfterHandledChild = false,
                summaryUnchanged = false,
            )
        )
    }


    @Test
    fun smsServiceAliasSelectedWithDefaultSmsApp() {
        val selected = setOf("com.vivo.message")
        assertTrue(
            Logic.isSelectedWithSmsAlias(
                "com.android.mms.service", selected, "com.vivo.message",
            ),
        )
        assertFalse(
            Logic.isSelectedWithSmsAlias(
                "com.android.mms.service", emptySet(), "com.vivo.message",
            ),
        )
        // 手动勾选组件本身也算；别的系统包不自动勾选。
        assertTrue(
            Logic.isSelectedWithSmsAlias(
                "com.android.mms.service",
                setOf("com.android.mms.service"), "com.vivo.message",
            ),
        )
        assertFalse(
            Logic.isSelectedWithSmsAlias(
                "com.android.other", selected, "com.vivo.message",
            ),
        )
        // 同一条短信两包各发一条：去重身份相同。
        assertEquals(
            Logic.smsDedupeHash("10000", "验证码123456"),
            Logic.smsDedupeHash("10000", "验证码123456"),
        )
    }

    @Test
    fun inboxLinesNewestFirstAndOldNotRepeated() {
        val lines = listOf("旧消息一", "旧消息二", "新消息")
        val (fresh, seen) = Logic.inboxLinesToSpeak(lines, "新消息", emptyMap())
        assertEquals(listOf("新消息", "旧消息一", "旧消息二"), fresh)
        // 更新多一条：只念新行，旧行不重复。
        val (fresh2, _) = Logic.inboxLinesToSpeak(
            lines + "更新的消息", "更新的消息", seen,
        )
        assertEquals(listOf("更新的消息"), fresh2)
        // 没新行：不念。
        val (fresh3, _) = Logic.inboxLinesToSpeak(lines, "新消息", seen)
        assertEquals(emptyList<String>(), fresh3)
        // 同一条通知新来相同内容：次数多一次，照常念一条。
        val (fresh4, seen4) = Logic.inboxLinesToSpeak(
            lines + "新消息", "新消息", seen,
        )
        assertEquals(listOf("新消息"), fresh4)
        // 再更新没多：不重复。
        val (fresh5, _) = Logic.inboxLinesToSpeak(
            lines + "新消息", "新消息", seen4,
        )
        assertEquals(emptyList<String>(), fresh5)
        // 移除后清掉已念行（空记录）：相同内容照常念。
        val (fresh6, _) = Logic.inboxLinesToSpeak(
            lines, "新消息", emptyMap(),
        )
        assertEquals(listOf("新消息", "旧消息一", "旧消息二"), fresh6)
    }

    @Test
    fun processedIdStableAndReconcileIntervalOneMinute() {
        assertEquals(
            "0|pkg|1|null|10123|123456|0",
            Logic.processedNotificationId("0|pkg|1|null|10123", 123456L),
        )
        assertEquals(60_000L, Logic.RECONCILE_INTERVAL_MS)
    }

    @Test
    fun inboxSaltFingerprintLruAndDeafReconcile() {
        // 新相同内容次数变、移除重发发布时间变，盐都变。
        val seen1 = mapOf("好的".hashCode() to 1)
        val seen2 = mapOf("好的".hashCode() to 2)
        assertTrue(
            Logic.inboxDedupeSalt(1000L, seen1) !=
                Logic.inboxDedupeSalt(1000L, seen2),
        )
        assertTrue(
            Logic.inboxDedupeSalt(1000L, seen1) !=
                Logic.inboxDedupeSalt(2000L, seen1),
        )
        // 内容指纹：更新带新内容指纹变。
        assertTrue(
            Logic.contentFingerprint(listOf("t", "a")) !=
                Logic.contentFingerprint(listOf("t", "b")),
        )
        // 年龄取最大。
        assertEquals(
            300L, Logic.effectiveNotificationTime(100L, 300L, 200L, 1_000L),
        )
        // LRU：重复登记刷新位置，长活不被挤出。
        val ids = (1..300).map { "id$it" }
        val merged = Logic.mergeProcessedIds(ids, listOf("id1", "new"))
        assertEquals(300, merged.size)
        assertTrue("id1" in merged && "new" in merged)
        assertFalse("id2" in merged)
        // 对账刚跑过不判聋；没跑过照常判。
        val now = 1_800_000_000_000L
        assertFalse(
            Logic.isListenerDeaf(
                now - 600_000L, now - 600_000L, now - 60_000L,
                lastReconcileAt = now - 30_000L, nowMs = now,
            ),
        )
        assertTrue(
            Logic.isListenerDeaf(
                now - 600_000L, now - 600_000L, now - 60_000L,
                lastReconcileAt = 0L, nowMs = now,
            ),
        )
    }

    @Test
    fun reconcileMissedOnlyUnseenUnrecordedRecent() {
        val now = 1_800_000_000_000L
        assertTrue(
            Logic.shouldReconcileMissed(now - 60_000L, now, false, false),
        )
        assertFalse(
            Logic.shouldReconcileMissed(now - 60_000L, now, true, false),
        )
        assertFalse(
            Logic.shouldReconcileMissed(now - 60_000L, now, false, true),
        )
        assertFalse(
            Logic.shouldReconcileMissed(
                now - Logic.CATCH_UP_MAX_AGE_MS - 1, now, false, false,
            ),
        )
    }

    @Test
    fun smsDualPackageSaltAndFutureCapAndRenew() {
        // 短信双包多行：盐带 5 秒时间桶，两包差毫秒同桶盐相同。
        val seen = mapOf("验证码".hashCode() to 1)
        assertEquals(
            Logic.smsInboxDedupeSalt(seen, 100_000L),
            Logic.smsInboxDedupeSalt(seen, 100_003L),
        )
        assertEquals(
            Logic.smsDedupeHash(
                "10000", "验证码",
                Logic.smsInboxDedupeSalt(seen, 100_000L),
            ),
            Logic.smsDedupeHash(
                "10000", "验证码",
                Logic.smsInboxDedupeSalt(seen, 100_003L),
            ),
        )
        // 新相同内容次数变，盐变照常念。
        assertTrue(
            Logic.smsInboxDedupeSalt(seen, 100_000L) !=
                Logic.smsInboxDedupeSalt(
                    mapOf("验证码".hashCode() to 2), 100_000L,
                ),
        )
        // 字符串盐不做加法：发布时间差 1 次数差 1 不碰撞。
        assertTrue(
            Logic.inboxDedupeSalt(1000L, mapOf(1 to 2)) !=
                Logic.inboxDedupeSalt(1001L, mapOf(1 to 1)),
        )
        // when 在未来直接忽略：刚发布的倒计时按发布
        // 时间算，漏收不被挡死。
        val now = 1_800_000_000_000L
        assertEquals(
            now - 60_000L,
            Logic.effectiveNotificationTime(
                now - 60_000L, now + 86_400_000L, 0L, now,
            ),
        )
        assertTrue(
            Logic.shouldReconcileMissed(
                Logic.effectiveNotificationTime(
                    now - 60_000L, now + 86_400_000L, 0L, now,
                ),
                now, false, false,
            ),
        )
        // 登记续期清同 key 旧指纹与旧格式，只留最新。
        val key = "0|pkg|1|null|10123"
        val merged = Logic.mergeProcessedIds(
            listOf(
                key + "|1000|111",
                key + "|1000",
                "0|other|2|null|10124|1000|222",
            ),
            listOf(key + "|1000|333"),
        )
        assertEquals(
            listOf(
                "0|other|2|null|10124|1000|222",
                key + "|1000|333",
            ),
            merged,
        )
        // 旧格式登记认已处理，新帖发布时间不同不认。
        assertTrue(
            Logic.isProcessedRegistered(
                setOf(key + "|1000"), key, 1000L, 999,
            ),
        )
        assertFalse(
            Logic.isProcessedRegistered(
                setOf(key + "|1000"), key, 2000L, 999,
            ),
        )
        // 新勾选短信别名双向。
        assertTrue(
            Logic.isNewlySelectedWithSmsAlias(
                "com.android.mms.service",
                setOf("com.vivo.message"), "com.vivo.message",
            ),
        )
        assertTrue(
            Logic.isNewlySelectedWithSmsAlias(
                "com.vivo.message",
                setOf("com.android.mms.service"), "com.vivo.message",
            ),
        )
        assertFalse(
            Logic.isNewlySelectedWithSmsAlias(
                "com.other",
                setOf("com.vivo.message"), "com.vivo.message",
            ),
        )
    }

    @Test
    fun fingerprintMigrationFutureIgnoreAndSmsBucket() {
        val key = "0|pkg|1|null|10123"
        // 指纹迁移：同 key 同发布时间旧指纹登记续期
        // 新指纹，只登记不补。
        val ids = setOf(key + "|1000|111")
        assertEquals(
            listOf(key + "|1000|222"),
            Logic.fingerprintMigrationIds(
                ids, listOf(Triple(key, 1000L, 222)),
            ),
        )
        // 已是新指纹登记的不迁移。
        assertEquals(
            emptyList<String>(),
            Logic.fingerprintMigrationIds(
                setOf(key + "|1000|222"),
                listOf(Triple(key, 1000L, 222)),
            ),
        )
        // 没旧登记的真新消息不迁移，照常补念。
        assertEquals(
            emptyList<String>(),
            Logic.fingerprintMigrationIds(
                emptySet(), listOf(Triple(key, 1000L, 222)),
            ),
        )
        // 同 key 不同发布时间的新帖不迁移，不被吞。
        assertEquals(
            emptyList<String>(),
            Logic.fingerprintMigrationIds(
                ids, listOf(Triple(key, 2000L, 222)),
            ),
        )
        // 旧格式无指纹登记本就被认已处理，不靠迁移，
        // 对账续期时换新指纹并清掉旧格式。
        assertEquals(
            emptyList<String>(),
            Logic.fingerprintMigrationIds(
                setOf(key + "|1000"),
                listOf(Triple(key, 1000L, 222)),
            ),
        )
        assertTrue(
            Logic.isProcessedRegistered(
                setOf(key + "|1000"), key, 1000L, 222,
            ),
        )
        // 未来 when 不封顶：昨天发布、when 明天，年龄
        // 按昨天算，超过 2 小时不补、不挤占封顶。
        val now = 1_800_000_000_000L
        val yesterday = now - 86_400_000L
        assertEquals(
            yesterday,
            Logic.effectiveNotificationTime(
                yesterday, now + 86_400_000L, 0L, now,
            ),
        )
        assertFalse(
            Logic.shouldReconcileMissed(
                Logic.effectiveNotificationTime(
                    yesterday, now + 86_400_000L, 0L, now,
                ),
                now, false, false,
            ),
        )
        // 发布时间旧、消息时间新、when 未来：按消息
        // 时间算，真更新漏收照常补。
        assertEquals(
            now - 60_000L,
            Logic.effectiveNotificationTime(
                yesterday, now + 86_400_000L, now - 60_000L, now,
            ),
        )
        // 分量全在未来返回 0，按极旧不补。
        assertEquals(
            0L,
            Logic.effectiveNotificationTime(
                now + 60_000L, now + 86_400_000L, 0L, now,
            ),
        )
        // 短信盐时间桶：双包同桶只念一次，划掉后真
        // 第二条同文跨桶盐变照常念。
        val seen = mapOf("验证码".hashCode() to 1)
        assertEquals(
            Logic.smsInboxDedupeSalt(seen, 100_000L),
            Logic.smsInboxDedupeSalt(seen, 104_999L),
        )
        assertTrue(
            Logic.smsInboxDedupeSalt(seen, 100_000L) !=
                Logic.smsInboxDedupeSalt(seen, 105_000L),
        )
        assertTrue(
            Logic.smsDedupeHash(
                "10000", "验证码",
                Logic.smsInboxDedupeSalt(seen, 100_000L),
            ) != Logic.smsDedupeHash(
                "10000", "验证码",
                Logic.smsInboxDedupeSalt(seen, 130_000L),
            ),
        )
        // 普通短信盐同桶口径。
        assertEquals(
            Logic.smsPlainDedupeSalt(100_000L),
            Logic.smsPlainDedupeSalt(100_003L),
        )
        assertTrue(
            Logic.smsPlainDedupeSalt(100_000L) !=
                Logic.smsPlainDedupeSalt(130_000L),
        )
        // 短信身份认最后一条消息自己的时间（extractSms 返回
        // bundle time 作盐）：同文真第二条消息时间不同盐就
        // 不同，不被 5 秒桶吞；双包同一条消息时间相同盐
        // 相同，迟到也不重念。
        assertEquals(
            Logic.smsDedupeHash("10000", "验证码", "1700000000000"),
            Logic.smsDedupeHash("10000", "验证码", "1700000000000"),
        )
        assertTrue(
            Logic.smsDedupeHash("10000", "验证码", "1700000000000") !=
                Logic.smsDedupeHash(
                    "10000", "验证码", "1700000003000",
                ),
        )
        // 续期刷新 LRU 位置：没到封顶也把续期条目挪
        // 到队尾，表填满时不先挤长活通知。
        val renewed = Logic.mergeProcessedIds(
            listOf("a", "b", "c"), listOf("a"),
        )
        assertEquals(listOf("b", "c", "a"), renewed)
    }

    @Test
    fun futureMessageSpeaksWithoutPoisoningWatermark() {
        val now = 1_800_000_000_000L
        val future = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "未来消息", now + 86_400_000L, false,
                ),
            ),
            lastSeen = null, nowMs = now,
        )
        assertEquals("张三：未来消息", future.body)
        assertEquals(now, future.seen.timeMs)
        // Repost of the same future message stays silent.
        val repost = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "未来消息", now + 86_400_000L, false,
                ),
            ),
            lastSeen = future.seen, nowMs = now + 60_000L,
        )
        assertEquals("", repost.body)
        // A normal message after it is new, not "old".
        val normal = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "未来消息", now + 86_400_000L, false,
                ),
                Logic.ChatMessage("李四", "正常消息", now + 120_000L, false),
            ),
            lastSeen = future.seen, nowMs = now + 120_000L,
        )
        assertEquals("李四：正常消息", normal.body)
        // An already-poisoned watermark heals to now.
        val healed = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage("李四", "又一条", now + 180_000L, false),
            ),
            lastSeen = Logic.MessagingSeen(
                now + 86_400_000L,
                mapOf(
                    "张三\u0001未来消息\u0001false" +
                        "\u0001${now + 86_400_000L}" to 1,
                ),
            ),
            nowMs = now + 180_000L,
        )
        assertEquals("李四：又一条", healed.body)
        assertEquals(now + 180_000L, healed.seen.timeMs)
    }

    @Test
    fun allFutureNotificationCatchesUpAfterClockPasses() {
        val now = 1_800_000_000_000L
        val post = now + 120_000L
        // All components future: effective time is 0, but the
        // catch-up basis is the earliest future component, so
        // now it is too new and later it ages normally.
        assertEquals(
            0L,
            Logic.effectiveNotificationTime(
                post, now + 86_400_000L, 0L, now,
            ),
        )
        assertEquals(
            post,
            Logic.catchUpNotificationTime(
                post, now + 86_400_000L, 0L, now,
            ),
        )
        assertFalse(
            Logic.shouldReconcileMissed(post, now, false, false),
        )
        assertTrue(
            Logic.shouldReconcileMissed(
                post, post + 60_000L, false, false,
            ),
        )
        // Group child with a future when: effective time is
        // its real post time, not tomorrow.
        assertEquals(
            now - 60_000L,
            Logic.effectiveNotificationTime(
                now - 60_000L, now + 86_400_000L, 0L, now,
            ),
        )
    }

    @Test
    fun smsDualPackageCrossBucketRepeat() {
        assertTrue(
            Logic.smsDualPackageRepeat(
                "com.android.mms", 104_999L,
                "com.android.mms.service", 105_001L,
            ),
        )
        // Same package: a true second message is not blocked.
        assertFalse(
            Logic.smsDualPackageRepeat(
                "com.android.mms", 104_999L,
                "com.android.mms", 105_001L,
            ),
        )
        // Other package but far apart: not a dual delivery.
        assertFalse(
            Logic.smsDualPackageRepeat(
                "com.android.mms", 100_000L,
                "com.android.mms.service", 120_000L,
            ),
        )
        assertFalse(
            Logic.smsDualPackageRepeat(
                null, 0L, "com.android.mms", 100_000L,
            ),
        )
    }

    @Test
    fun futureSameTextDifferentTimestampIsNewMessage() {
        val now = 1_800_000_000_000L
        val first = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "好的", now + 3_600_000L, false,
                ),
            ),
            lastSeen = null, nowMs = now,
        )
        assertEquals("张三：好的", first.body)
        // Same sender, same text, different future timestamp:
        // a genuinely new message, not a repost of the first.
        val second = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "好的", now + 3_600_000L, false,
                ),
                Logic.ChatMessage(
                    "张三", "好的", now + 7_200_000L, false,
                ),
            ),
            lastSeen = first.seen, nowMs = now + 60_000L,
        )
        assertEquals("张三：好的", second.body)
        // Repost of both stays silent.
        val repost = Logic.composeMessaging(
            "家人群", true,
            listOf(
                Logic.ChatMessage(
                    "张三", "好的", now + 3_600_000L, false,
                ),
                Logic.ChatMessage(
                    "张三", "好的", now + 7_200_000L, false,
                ),
            ),
            lastSeen = second.seen, nowMs = now + 120_000L,
        )
        assertEquals("", repost.body)
        assertFalse(repost.hasFresh)
    }

    @Test
    fun summarySkipBindsSpokenChildFingerprintAndTime() {
        val summaryTime = 1_800_000_000_000L
        val spoken = listOf(
            Logic.SpokenChildRecord(
                "child|1|111", summaryTime - 30_000L,
                summaryTime - 10_000L,
            ),
        )
        // Counting active child is exactly the spoken one.
        assertTrue(
            Logic.summarySkipForSpokenChildren(
                spoken, listOf("child|1|111"), summaryTime,
            ),
        )
        // Another counting child never spoken: summary must
        // not skip, it carries the unspoken child.
        assertFalse(
            Logic.summarySkipForSpokenChildren(
                spoken,
                listOf("child|1|111", "child|2|222"),
                summaryTime,
            ),
        )
        // Same child updated with new content (fingerprint
        // changed): the old spoken record does not cover it.
        assertFalse(
            Logic.summarySkipForSpokenChildren(
                spoken, listOf("child|1|999"), summaryTime,
            ),
        )
        // Child spoken then swiped away, summary arrives
        // late: bound record still skips the summary.
        assertTrue(
            Logic.summarySkipForSpokenChildren(
                spoken, emptyList(), summaryTime,
            ),
        )
        // A child spoken long after this summary's time does
        // not retroactively suppress the old summary.
        assertFalse(
            Logic.summarySkipForSpokenChildren(
                listOf(
                    Logic.SpokenChildRecord(
                        "child|3|333", summaryTime + 600_000L,
                        summaryTime + 610_000L,
                    ),
                ),
                emptyList(), summaryTime,
            ),
        )
        assertFalse(
            Logic.summarySkipForSpokenChildren(
                emptyList(), listOf("child|1|111"), summaryTime,
            ),
        )
    }

    @Test
    fun groupChildrenMarkedOnlyFromSnapshot() {
        assertEquals(
            listOf("a", "c"),
            Logic.groupChildrenToMark(
                listOf("a", "b", "c", "a"), listOf("b"),
            ),
        )
        // Child arriving while the summary speaks is not in
        // the snapshot and is never marked here.
        assertEquals(
            listOf("a"),
            Logic.groupChildrenToMark(listOf("a"), emptyList()),
        )
        assertEquals(
            emptyList<String>(),
            Logic.groupChildrenToMark(emptyList(), listOf("a")),
        )
        // A suppressed snapshot child was never spoken and
        // the summary body may not carry its new content:
        // it is not marked, reconcile speaks it once the
        // gate lifts instead of the snapshot swallowing it.
        assertEquals(
            listOf("a"),
            Logic.groupChildrenToMark(
                listOf("a", "b"), emptyList(), listOf("b"),
            ),
        )
    }

    @Test
    fun futureMessageNotRespokenAfterItsStampPasses() {
        val now = 1_800_000_000_000L
        val stamp = now + 3_600_000L
        val message = Logic.ChatMessage("张三", "未来消息", stamp, false)
        val first = Logic.composeMessaging(
            "家人群", true, listOf(message),
            lastSeen = null, nowMs = now,
        )
        assertEquals("张三：未来消息", first.body)
        // The clock passes the stamp while the watermark is
        // still behind it: the same message reposted must
        // not speak a second time.
        val arrived = Logic.composeMessaging(
            "家人群", true, listOf(message),
            lastSeen = first.seen, nowMs = stamp + 10_000L,
        )
        assertEquals("", arrived.body)
        assertFalse(arrived.hasFresh)
        // A genuinely new second copy at the same stamp
        // still speaks exactly once.
        val secondCopy = Logic.composeMessaging(
            "家人群", true, listOf(message, message),
            lastSeen = first.seen, nowMs = stamp + 10_000L,
        )
        assertEquals("张三：未来消息", secondCopy.body)
        // And a different new message after arrival speaks.
        val newer = Logic.composeMessaging(
            "家人群", true,
            listOf(
                message,
                Logic.ChatMessage(
                    "李四", "新消息", stamp + 20_000L, false,
                ),
            ),
            lastSeen = first.seen, nowMs = stamp + 30_000L,
        )
        assertEquals("李四：新消息", newer.body)
    }

    @Test
    fun catchUpCapTakesOldestSoBacklogCannotStarve() {
        val backlog = (1..25).toList()
        val (capped, dropped) = Logic.catchUpCapSelection(backlog)
        assertEquals((1..10).toList(), capped)
        assertEquals((11..25).toList(), dropped)
        // Next round the deferred oldest go first even with
        // newer arrivals appended: nothing waits forever.
        val (next, rest) = Logic.catchUpCapSelection(
            dropped + listOf(26, 27),
        )
        assertEquals((11..20).toList(), next)
        assertEquals(listOf(21, 22, 23, 24, 25, 26, 27), rest)
        val (all, none) = Logic.catchUpCapSelection(listOf(1, 2))
        assertEquals(listOf(1, 2), all)
        assertEquals(emptyList<Int>(), none)
    }

    @Test
    fun spokenChildRecordsEncodePruneCapAndExpire() {
        val now = 1_800_000_000_000L
        val record = Logic.SpokenChildRecord(
            "key|123|456", now - 60_000L, now - 30_000L,
        )
        val line = Logic.encodeSpokenChildRecord("pkg|group", record)
        assertEquals(
            "pkg|group" to record,
            Logic.decodeSpokenChildRecord(line),
        )
        assertEquals(null, Logic.decodeSpokenChildRecord("junk"))
        assertEquals(
            null,
            Logic.decodeSpokenChildRecord("a\u0001b\u0001x\u00011"),
        )
        // Expired records are pruned, fresh ones kept.
        val expired = "g" to Logic.SpokenChildRecord(
            "old|1|1", now - 90_000_000L,
            now - Logic.SPOKEN_CHILD_RECORD_MAX_AGE_MS - 1L,
        )
        val fresh = "g" to record
        assertEquals(
            listOf(fresh),
            Logic.pruneSpokenChildRecords(
                listOf(expired, fresh), now,
            ),
        )
        // Same group+id keeps only the newest write.
        val older = "g" to Logic.SpokenChildRecord(
            "key|123|456", now - 120_000L, now - 90_000L,
        )
        assertEquals(
            listOf(fresh),
            Logic.pruneSpokenChildRecords(
                listOf(older, fresh), now,
            ),
        )
        // Per-group cap keeps the newest records of one
        // group, same cap the in-memory table uses.
        val many = (1..250).map { i ->
            "g" to Logic.SpokenChildRecord(
                "k|$i|1", now - i * 1_000L, now - i * 1_000L,
            )
        }
        val pruned = Logic.pruneSpokenChildRecords(many, now)
        assertEquals(Logic.SPOKEN_CHILD_PER_GROUP_CAP, pruned.size)
        assertEquals("k|250|1", pruned.last().second.processedId)
        // Total cap across groups keeps the newest overall.
        val acrossGroups = (1..300).map { i ->
            "g${i % 10}" to Logic.SpokenChildRecord(
                "k|$i|1", now - i * 1_000L, now - i * 1_000L,
            )
        }
        val totalPruned =
            Logic.pruneSpokenChildRecords(acrossGroups, now)
        assertEquals(Logic.SPOKEN_CHILD_RECORD_CAP, totalPruned.size)
        assertEquals(
            "k|300|1", totalPruned.last().second.processedId,
        )
        // Group cap keeps the newest groups only.
        val manyGroups = (1..150).map { i ->
            "g$i" to Logic.SpokenChildRecord(
                "k|$i|1", now - i * 1_000L, now - i * 1_000L,
            )
        }
        val groupPruned =
            Logic.pruneSpokenChildRecords(manyGroups, now)
        assertEquals(Logic.SPOKEN_CHILD_GROUP_CAP, groupPruned.size)
        assertEquals(
            "g150", groupPruned.last().first,
        )
    }

    @Test
    fun futureTruncatedMessagesRegisterOnlyWhenSpoken() {
        val now = 1_800_000_000_000L
        // First sight with seven future messages speaks the
        // newest five; the two truncated away must not be
        // registered as handled.
        val messages = (1..7).map { i ->
            Logic.ChatMessage(
                "张三", "消息$i", now + i * 3_600_000L, false,
            )
        }
        val first = Logic.composeMessaging(
            "家人群", true, messages,
            lastSeen = null, nowMs = now,
        )
        assertTrue(first.body.contains("消息7"))
        assertFalse(first.body.contains("消息1"))
        assertEquals(5, first.seen.futureCounts.size)
        // Repost speaks the two truncated ones, not silence.
        val repost = Logic.composeMessaging(
            "家人群", true, messages,
            lastSeen = first.seen, nowMs = now + 60_000L,
        )
        assertTrue(repost.body.contains("消息1"))
        assertTrue(repost.body.contains("消息2"))
        assertFalse(repost.body.contains("消息7"))
        // After that the same list is fully handled.
        val third = Logic.composeMessaging(
            "家人群", true, messages,
            lastSeen = repost.seen, nowMs = now + 120_000L,
        )
        assertEquals("", third.body)
        assertFalse(third.hasFresh)
    }

    @Test
    fun futureSecondCopyRegistersOnlySpokenCopies() {
        val now = 1_800_000_000_000L
        val message = Logic.ChatMessage(
            "张三", "好的", now + 3_600_000L, false,
        )
        val first = Logic.composeMessaging(
            "家人群", true, listOf(message),
            lastSeen = null, nowMs = now,
        )
        // A genuinely new second copy speaks once and raises
        // the registered count to two.
        val second = Logic.composeMessaging(
            "家人群", true, listOf(message, message),
            lastSeen = first.seen, nowMs = now + 60_000L,
        )
        assertEquals("张三：好的", second.body)
        assertEquals(
            listOf(2), second.seen.futureCounts.values.toList(),
        )
        val repost = Logic.composeMessaging(
            "家人群", true, listOf(message, message),
            lastSeen = second.seen, nowMs = now + 120_000L,
        )
        assertEquals("", repost.body)
        // After the stamp passes, a third copy speaks once
        // and is registered too, so its repost stays silent.
        val stamp = now + 3_600_000L
        val third = Logic.composeMessaging(
            "家人群", true, listOf(message, message, message),
            lastSeen = second.seen, nowMs = stamp + 10_000L,
        )
        assertEquals("张三：好的", third.body)
        assertEquals(
            listOf(3), third.seen.futureCounts.values.toList(),
        )
        val thirdRepost = Logic.composeMessaging(
            "家人群", true, listOf(message, message, message),
            lastSeen = third.seen, nowMs = stamp + 20_000L,
        )
        assertEquals("", thirdRepost.body)
    }

    @Test
    fun suppressedAttemptsEncodePruneAndRestoreMerge() {
        val now = 1_800_000_000_000L
        fun record(
            id: String, key: String, atMs: Long = now,
        ) = Logic.SuppressedAttemptRecord(
            processedId = id, notificationKey = key,
            reason = "勿扰模式", atMs = atMs,
            historyId = "h-$id", failureCount = 2,
            nextRetryAtMs = atMs + 120_000L,
        )
        val one = record("key1|100|7", "key1")
        assertEquals(
            one,
            Logic.decodeSuppressedAttempt(
                Logic.encodeSuppressedAttempt(one),
            ),
        )
        assertEquals(null, Logic.decodeSuppressedAttempt("junk"))
        assertEquals(
            null,
            Logic.decodeSuppressedAttempt(
                "a\u0001b\u0001c\u0001x\u0001h\u00010\u00010",
            ),
        )
        // Same key keeps only the newest record: an updated
        // fingerprint replaces the zombie, never both.
        val updated = record("key1|100|9", "key1", now + 1_000L)
        assertEquals(
            listOf(updated),
            Logic.pruneSuppressedAttempts(listOf(one, updated)),
        )
        // Cap keeps the newest records.
        val many = (1..250).map { i ->
            record("key$i|100|1", "key$i", now + i)
        }
        val pruned = Logic.pruneSuppressedAttempts(many)
        assertEquals(Logic.SUPPRESSED_ATTEMPT_CAP, pruned.size)
        assertEquals("key250", pruned.last().notificationKey)
        // Restart restore: persisted records come back when
        // memory is empty (process was killed overnight).
        assertEquals(
            listOf(one),
            Logic.mergeSuppressedAttempts(
                persisted = listOf(one), current = emptyList(),
                processedIds = emptyList(),
                activeKeys = setOf("key1"),
            ),
        )
        // Memory wins over persisted for the same key.
        assertEquals(
            listOf(updated),
            Logic.mergeSuppressedAttempts(
                persisted = listOf(one), current = listOf(updated),
                processedIds = emptyList(),
                activeKeys = setOf("key1"),
            ),
        )
        // Already processed (spoken, delete lost) and no
        // longer active (swiped while dead) records drop.
        assertEquals(
            emptyList<Logic.SuppressedAttemptRecord>(),
            Logic.mergeSuppressedAttempts(
                persisted = listOf(one), current = emptyList(),
                processedIds = listOf(one.processedId),
                activeKeys = setOf("key1"),
            ),
        )
        assertEquals(
            emptyList<Logic.SuppressedAttemptRecord>(),
            Logic.mergeSuppressedAttempts(
                persisted = listOf(one), current = emptyList(),
                processedIds = emptyList(),
                activeKeys = setOf("other"),
            ),
        )
        // Unknown active list keeps the record for next round.
        assertEquals(
            listOf(one),
            Logic.mergeSuppressedAttempts(
                persisted = listOf(one), current = emptyList(),
                processedIds = emptyList(), activeKeys = null,
            ),
        )
    }

    @Test
    fun primeGateOnlyWhenEveryItemSucceeded() {
        // One failed prime item keeps the flag unset so the
        // next reconcile retries it instead of losing the
        // chat watermark and re-speaking old messages.
        assertTrue(Logic.primeRegisteredGateReady(0))
        assertFalse(Logic.primeRegisteredGateReady(1))
        assertFalse(Logic.primeRegisteredGateReady(5))
    }

    @Test
    fun migrationGateSeedAndSuppressionCaps() {
        // Version gate only when every item migrated.
        assertTrue(Logic.fingerprintMigrationGateReady(0))
        assertFalse(Logic.fingerprintMigrationGateReady(1))
        val now = 1_800_000_000_000L
        // Plain old active notification may be seeded.
        assertTrue(
            Logic.seedEligible(
                now - 60_000L, now - 60_000L, now,
                pending = false, suppressedExempt = false,
                waitingSummary = false, heldBySummary = false,
                pendingSummary = false,
            ),
        )
        // Future post time / future catch-up basis: no seed.
        assertFalse(
            Logic.seedEligible(
                now + 60_000L, now - 60_000L, now,
                pending = false, suppressedExempt = false,
                waitingSummary = false, heldBySummary = false,
                pendingSummary = false,
            ),
        )
        assertFalse(
            Logic.seedEligible(
                now - 60_000L, now + 60_000L, now,
                pending = false, suppressedExempt = false,
                waitingSummary = false, heldBySummary = false,
                pendingSummary = false,
            ),
        )
        // Waiting summary, held child, delayed summary,
        // pending and suppression-exempt items: no seed.
        for (flags in listOf(
            booleanArrayOf(true, false, false, false, false),
            booleanArrayOf(false, true, false, false, false),
            booleanArrayOf(false, false, true, false, false),
            booleanArrayOf(false, false, false, true, false),
            booleanArrayOf(false, false, false, false, true),
        )) {
            assertFalse(
                Logic.seedEligible(
                    now - 60_000L, now - 60_000L, now,
                    pending = flags[0],
                    suppressedExempt = flags[1],
                    waitingSummary = flags[2],
                    heldBySummary = flags[3],
                    pendingSummary = flags[4],
                ),
            )
        }
        // Suppression exemption never expires by age: a
        // temporarily held item still catches up after the
        // gate lifts, even past 2 hours.
        assertTrue(
            Logic.suppressionExemptionActive(
                now - Logic.CATCH_UP_MAX_AGE_MS, now,
            ),
        )
        assertTrue(
            Logic.suppressionExemptionActive(
                now - Logic.CATCH_UP_MAX_AGE_MS - 1L, now,
            ),
        )
        assertTrue(
            Logic.suppressionExemptionActive(
                now - 7L * 24 * 60 * 60 * 1000, now,
            ),
        )
        // Only items WITH a suppression record bypass the
        // age limit; unrecorded old notifications keep it,
        // so a shade full of ancient posts never floods.
        val ancient = now - Logic.CATCH_UP_MAX_AGE_MS - 60_000L
        assertFalse(
            Logic.shouldReconcileMissed(ancient, now, false, false),
        )
        assertTrue(
            Logic.shouldReconcileMissed(
                ancient, now, false, false,
                hasSuppressionRecord = true,
            ),
        )
        assertFalse(
            Logic.shouldCatchUp(ancient, ancient - 60_000L, now, false),
        )
        assertTrue(
            Logic.shouldCatchUp(
                ancient, ancient - 60_000L, now, false,
                hasSuppressionRecord = true,
            ),
        )
        // A suppressed item stamped far in the future still
        // waits for the clock.
        assertFalse(
            Logic.shouldReconcileMissed(
                now + 3_600_000L, now, false, false,
                hasSuppressionRecord = true,
            ),
        )
        // Capped drops retry after the first failure backoff
        // instead of being registered as processed.
        assertEquals(
            now + Logic.failureRetryDelayMs(1),
            Logic.cappedDropRetryAtMs(now),
        )
    }

    @Test
    fun waitingSummaryStaleRejudgeWindows() {
        val since = 1_800_000_000_000L
        // Child no longer pending: short grace, then stale.
        assertFalse(
            Logic.waitingSummaryStale(
                since, since + Logic.WAITING_SUMMARY_REJUDGE_MS - 1L,
                childPending = false,
            ),
        )
        assertTrue(
            Logic.waitingSummaryStale(
                since, since + Logic.WAITING_SUMMARY_REJUDGE_MS,
                childPending = false,
            ),
        )
        // Child really pending: only the queue-expiry cap.
        assertFalse(
            Logic.waitingSummaryStale(
                since, since + Logic.WAITING_SUMMARY_REJUDGE_MS,
                childPending = true,
            ),
        )
        assertTrue(
            Logic.waitingSummaryStale(
                since, since + Logic.WAITING_SUMMARY_MAX_WAIT_MS,
                childPending = true,
            ),
        )
    }

    @Test
    fun smsIdentityRegistrySeparatesSpokenAndIsland() {
        val now = 1_000_000_000L
        val identity = Logic.smsIdentityHash(
            "10086", "验证码 123456", now - 60_000L,
        )!!
        // Same words, different message time: another text.
        val second = Logic.smsIdentityHash(
            "10086", "验证码 123456", now,
        )!!
        assertTrue(identity != second)
        // No message time: no exact identity to record.
        assertNull(Logic.smsIdentityHash("10086", "hi", 0L))

        var records = Logic.mergeSmsIdentity(
            emptyList(), identity, Logic.SMS_IDENTITY_SPOKEN, now,
        )
        assertTrue(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_SPOKEN, now,
            ),
        )
        // Spoken does not mark the island done, and the
        // genuine second text is not covered either.
        assertFalse(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_ISLAND, now,
            ),
        )
        assertFalse(
            Logic.smsIdentityHas(
                records, second, Logic.SMS_IDENTITY_SPOKEN, now,
            ),
        )
        // Island commits separately, flags merge on one entry.
        records = Logic.mergeSmsIdentity(
            records, identity, Logic.SMS_IDENTITY_ISLAND, now,
        )
        assertEquals(1, records.size)
        assertTrue(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_SPOKEN, now,
            ),
        )
        assertTrue(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_ISLAND, now,
            ),
        )
        // Late arrival inside retention still recognised;
        // past retention it is forgotten.
        assertTrue(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_SPOKEN,
                now + Logic.SMS_IDENTITY_RETENTION_MS,
            ),
        )
        assertFalse(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_SPOKEN,
                now + Logic.SMS_IDENTITY_RETENTION_MS + 1,
            ),
        )
        // Expired entries drop out on the next write.
        val pruned = Logic.mergeSmsIdentity(
            records, second, Logic.SMS_IDENTITY_SPOKEN,
            now + Logic.SMS_IDENTITY_RETENTION_MS + 1,
        )
        assertEquals(1, pruned.size)
        assertEquals(second, pruned.single().first)
    }

    @Test
    fun smsDualPackageIdentityDifferentSecondTextNotSwallowed() {
        val t = 1_000_000L
        // Same identity, other package, inside 5s: dual copy.
        assertTrue(
            Logic.smsDualPackageRepeat(
                "com.a", t, 111, "com.b", t + 1_000L, 111,
            ),
        )
        // Different identities: genuine second text with the
        // same words, never swallowed by the 5s window.
        assertFalse(
            Logic.smsDualPackageRepeat(
                "com.a", t, 111, "com.b", t + 1_000L, 222,
            ),
        )
        // No identity on either side: window still applies.
        assertTrue(
            Logic.smsDualPackageRepeat(
                "com.a", t, null, "com.b", t + 1_000L, 222,
            ),
        )
        assertTrue(
            Logic.smsDualPackageRepeat(
                "com.a", t, 111, "com.b", t + 1_000L, null,
            ),
        )
        // Same package or outside the window: not dual.
        assertFalse(
            Logic.smsDualPackageRepeat(
                "com.a", t, 111, "com.a", t + 1_000L, 111,
            ),
        )
        assertFalse(
            Logic.smsDualPackageRepeat(
                "com.a", t, 111, "com.b", t + 6_000L, 111,
            ),
        )
    }

    @Test
    fun smsIdentityClockRollbackStillRecognised() {
        val now = 1_000_000_000L
        val records = Logic.mergeSmsIdentity(
            emptyList(), 42, Logic.SMS_IDENTITY_SPOKEN, now,
        )
        // Clock moved backwards after the commit: the text
        // stays recognised instead of being read again.
        assertTrue(
            Logic.smsIdentityHas(
                records, 42, Logic.SMS_IDENTITY_SPOKEN,
                now - 3_600_000L,
            ),
        )
        val kept = Logic.mergeSmsIdentity(
            records, 43, Logic.SMS_IDENTITY_SPOKEN,
            now - 3_600_000L,
        )
        assertEquals(2, kept.size)
    }

    @Test
    fun smsIdentityCapEvictsOldestByTime() {
        val now = 1_000_000_000L
        // Out-of-order records past the cap: eviction follows
        // commit time, a recent identity is never dropped
        // while an older one is kept.
        val records = (0 until Logic.SMS_IDENTITY_CAP).map {
            Triple(it, Logic.SMS_IDENTITY_ISLAND, now - it * 1_000L)
        }
        val merged = Logic.mergeSmsIdentity(
            records, 999_999, Logic.SMS_IDENTITY_ISLAND, now,
        )
        assertEquals(Logic.SMS_IDENTITY_CAP, merged.size)
        assertTrue(merged.any { it.first == 999_999 })
        assertTrue(merged.any { it.first == 0 })
        assertFalse(
            merged.any {
                it.first == Logic.SMS_IDENTITY_CAP - 1
            },
        )
    }

    @Test
    fun smsIslandRepopFreshnessBound() {
        val now = 1_000_000_000L
        assertTrue(Logic.smsIslandRepopFresh(now, now))
        assertTrue(
            Logic.smsIslandRepopFresh(
                now - Logic.SMS_ISLAND_REPOP_MAX_AGE_MS, now,
            ),
        )
        assertFalse(
            Logic.smsIslandRepopFresh(
                now - Logic.SMS_ISLAND_REPOP_MAX_AGE_MS - 1, now,
            ),
        )
        // Small clock skew ahead still counts fresh.
        assertTrue(
            Logic.smsIslandRepopFresh(now + 60_000L, now),
        )
        assertFalse(
            Logic.smsIslandRepopFresh(now + 3_600_000L, now),
        )
    }

    @Test
    fun onceResolveOnlyFirstWins() {
        val gate = Logic.OnceResolve()
        assertTrue(gate.tryResolve())
        assertFalse(gate.tryResolve())
        assertFalse(gate.tryResolve())
    }
    @Test
    fun islandPendingKeepsEveryHeldRetry() {
        // Two held-back copies: both retries survive and
        // both run when the entry does not show. One slot
        // used to drop the second copy for good.
        val entry = Logic.SmsIslandPendingEntry()
        val ran = mutableListOf<String>()
        entry.addRetry { ran += "first" }
        entry.addRetry { ran += "second" }
        val retries = entry.resolveNotShown()
        assertEquals(2, retries.size)
        retries.forEach { it() }
        assertEquals(listOf("first", "second"), ran)
        // Not-shown resolves once only.
        assertTrue(entry.resolveNotShown().isEmpty())
    }

    @Test
    fun islandLateShownAfterExpiryStillRegisters() {
        // Expiry resolved the entry as not-shown, then the
        // island truly shows late: shown still registers
        // exactly once so identity/forwarded commit and a
        // further copy does not pop again.
        val entry = Logic.SmsIslandPendingEntry()
        entry.addRetry { }
        assertEquals(1, entry.resolveNotShown().size)
        assertTrue(entry.resolveShown())
        assertFalse(entry.resolveShown())
    }

    @Test
    fun islandAddRetryAfterNotShownIsNotSwallowed() {
        // Entry already resolved not-shown: a late held copy
        // registering its retry used to be swallowed (the
        // retry list was already handed out). addRetry must
        // say so, and the entry must read resolved-not-shown
        // so the caller drops the stale placeholder and
        // retries the copy itself.
        val entry = Logic.SmsIslandPendingEntry()
        assertTrue(entry.addRetry { })
        assertEquals(1, entry.resolveNotShown().size)
        assertFalse(entry.addRetry { })
        assertTrue(entry.isResolvedNotShown())
        // Shown is handled the other way: the held copy is
        // a duplicate and must not pop, so addRetry reports
        // handled and resolved-not-shown stays false.
        val shown = Logic.SmsIslandPendingEntry()
        assertTrue(shown.resolveShown())
        assertTrue(shown.addRetry { })
        assertFalse(shown.isResolvedNotShown())
        // Full held list also reports not-handled.
        val full = Logic.SmsIslandPendingEntry()
        repeat(50) { assertTrue(full.addRetry { }) }
        assertFalse(full.addRetry { })
        assertFalse(full.isResolvedNotShown())
    }

    @Test
    fun islandShownFirstSuppressesRetries() {
        val entry = Logic.SmsIslandPendingEntry()
        entry.addRetry { }
        entry.addRetry { }
        assertTrue(entry.resolveShown())
        assertTrue(entry.resolveNotShown().isEmpty())
        assertFalse(entry.resolveShown())
    }

    @Test
    fun smsIslandRetryDepthSharedAndDeferredFree() {
        // One counter for the whole chain: layers consuming
        // from it hit the cap together, never reset.
        val depth = SmsIslandRetryDepth(maxDepth = 3)
        assertTrue(depth.tryConsume())
        assertTrue(depth.tryConsume())
        assertEquals(2, depth.depth)
        // A delayed re-entry does not call tryConsume: the
        // budget is untouched by waiting.
        assertEquals(2, depth.depth)
        assertTrue(depth.tryConsume())
        assertFalse(depth.tryConsume())
        assertFalse(depth.tryConsume())
        assertEquals(3, depth.depth)
    }

    @Test
    fun silentChannelNoSpeakSwitch() {
        // Default off: a silent channel still reads.
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(channelImportance = 2),
            ),
        )
        // On + silent channel (NONE/MIN/LOW): not read,
        // terminal so reconcile does not retry-loop it.
        for (importance in listOf(0, 1, 2)) {
            val reason = Logic.ignoreReason(
                baseInput().copy(
                    silentChannelNoSpeak = true,
                    channelImportance = importance,
                ),
            )
            assertEquals("静音通知不念", reason)
            assertEquals(
                Logic.BlockKind.TERMINAL, Logic.blockKind(reason),
            )
        }
        // SMS is exempt.
        assertNull(
            Logic.ignoreReason(
                baseInput().copy(
                    silentChannelNoSpeak = true,
                    channelImportance = 0,
                    isSms = true,
                ),
            ),
        )
        // Default/high importance and unreadable importance
        // never block.
        for (importance in listOf(
            Logic.IMPORTANCE_DEFAULT, Logic.IMPORTANCE_HIGH,
            Logic.IMPORTANCE_UNSPECIFIED,
        )) {
            assertNull(
                Logic.ignoreReason(
                    baseInput().copy(
                        silentChannelNoSpeak = true,
                        channelImportance = importance,
                    ),
                ),
            )
        }
        assertTrue(Logic.isSilentChannel(2))
        assertFalse(Logic.isSilentChannel(3))
        assertFalse(
            Logic.isSilentChannel(Logic.IMPORTANCE_UNSPECIFIED),
        )
    }

    @Test
    fun smsIdentityCommitAndGateDoNotDoublePop() {
        // Item 9 reproduction attempt at the pure-logic
        // level: copy A holds the placeholder, copy B is
        // held behind it. A shows and commits the island
        // identity; B's retry must be suppressed by the
        // gate, and a later copy must be stopped by the
        // committed identity. No sequence here pops twice.
        val now = 1_000_000_000L
        val identity = Logic.smsIdentityHash(
            "10086", "验证码 123456", now - 60_000L,
        )!!
        val entry = Logic.SmsIslandPendingEntry()
        var bPopped = 0
        assertTrue(entry.addRetry { bPopped++ })
        // A truly shows: identity commits, held retries die.
        assertTrue(entry.resolveShown())
        val records = Logic.mergeSmsIdentity(
            emptyList(), identity, Logic.SMS_IDENTITY_ISLAND, now,
        )
        assertTrue(entry.resolveNotShown().isEmpty())
        assertEquals(0, bPopped)
        // A third copy arriving after the commit is stopped
        // by the identity registry before any gate.
        assertTrue(
            Logic.smsIdentityHas(
                records, identity, Logic.SMS_IDENTITY_ISLAND, now,
            ),
        )
        // Other order: A resolves not-shown, B retries once
        // and shows; A late-shown still registers once and
        // cannot release B a second time.
        val entry2 = Logic.SmsIslandPendingEntry()
        var bRetries = 0
        assertTrue(entry2.addRetry { bRetries++ })
        entry2.resolveNotShown().forEach { it() }
        assertEquals(1, bRetries)
        assertTrue(entry2.resolveShown())
        assertTrue(entry2.resolveNotShown().isEmpty())
        assertEquals(1, bRetries)
    }

}
