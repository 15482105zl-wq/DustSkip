package li.gkd.app.calldnd

import li.gkd.app.ui.settings.CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS
import li.gkd.app.ui.settings.CallDndAutoRestoreDecision
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndHomeBannerClick
import li.gkd.app.ui.settings.CallDndHomeBannerKind
import li.gkd.app.ui.settings.CallDndImsOffOutcome
import li.gkd.app.ui.settings.CallDndImsReadState
import li.gkd.app.ui.settings.CallDndImsRestoreOutcome
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.callDndCommandSucceeded
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndHomeBannerClick
import li.gkd.app.ui.settings.callDndHomeBannerKind
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.CallDndAlarmAction
import li.gkd.app.ui.settings.CallDndBootAction
import li.gkd.app.ui.settings.callDndAggregateImsRestoreOutcome
import li.gkd.app.ui.settings.callDndAutoRestoreBackoffMillis
import li.gkd.app.ui.settings.callDndAutoRestoreDecision
import li.gkd.app.ui.settings.callDndImsOffOutcome
import li.gkd.app.ui.settings.callDndImsReadState
import li.gkd.app.ui.settings.callDndImsRestoreOutcome
import li.gkd.app.ui.settings.callDndAlarmAction
import li.gkd.app.ui.settings.callDndBootAction
import li.gkd.app.ui.settings.callDndRestoreSlotMapping
import li.gkd.app.ui.settings.callDndReadCommandSucceeded
import li.gkd.app.ui.settings.callDndMaskRestoreConfirmed
import li.gkd.app.ui.settings.callDndRetryAlarmKey
import li.gkd.app.ui.settings.callDndSlotRestoreRequired
import li.gkd.app.ui.settings.callDndTurnOnSlots
import li.gkd.app.ui.settings.callDndLogCommandLine
import li.gkd.app.ui.settings.callDndMigrateUnverifiedRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Call do-not-disturb pure logic: slot selection never substitutes
 * another SIM, IMS read-back parsing never claims off while a
 * registered token is present, command success needs more than
 * exit 0, and force-clear is only the pending-restore exit.
 */
class CallDndLogicTest {

    @Test
    fun selectedSimRemovedNeverTouchesTheOther() {
        // 选卡2、卡2拔了只剩卡1：不关卡1。
        assertEquals(
            emptyList<Int>(),
            callDndTurnOnSlots(
                CallDndSimSelection.Sim2, null, listOf(0),
            ),
        )
        assertEquals(
            emptyList<Int>(),
            callDndTurnOnSlots(
                CallDndSimSelection.Sim1, null, listOf(1),
            ),
        )
        // Selected SIM present alone: that one, and only that one.
        assertEquals(
            listOf(1),
            callDndTurnOnSlots(
                CallDndSimSelection.Sim2, null, listOf(1),
            ),
        )
        assertEquals(
            listOf(0),
            callDndTurnOnSlots(
                CallDndSimSelection.Sim1, null, listOf(0, 1),
            ),
        )
    }

    @Test
    fun bothMeansEveryActiveSlotIncludingEsim() {
        assertEquals(
            listOf(0, 2, 3),
            callDndTurnOnSlots(
                CallDndSimSelection.Both, null, listOf(3, 0, 2),
            ),
        )
        // Explicit eSIM slot selection beyond 0/1.
        assertEquals(
            listOf(2),
            callDndTurnOnSlots(
                CallDndSimSelection.Both, listOf(2), listOf(0, 2),
            ),
        )
        // Explicit selection whose slot was removed: nothing.
        assertEquals(
            emptyList<Int>(),
            callDndTurnOnSlots(
                CallDndSimSelection.Both, listOf(2), listOf(0, 1),
            ),
        )
    }

    @Test
    fun imsRegisteredParsing() {
        assertEquals(
            true,
            callDndParseImsRegistered("imsRegistered=true"),
        )
        assertEquals(
            false,
            callDndParseImsRegistered("imsRegistered=false"),
        )
        assertEquals(
            false,
            callDndParseImsRegistered(
                "mImsRegistrationState=not_registered",
            ),
        )
        // Any registered token wins over a not-registered one.
        assertEquals(
            true,
            callDndParseImsRegistered(
                "imsRegistered=false\nimsVoiceRegistered=true",
            ),
        )
        assertNull(callDndParseImsRegistered(""))
        assertNull(callDndParseImsRegistered("garbage"))
    }

    @Test
    fun commandSuccessNeedsMoreThanExitZero() {
        assertTrue(callDndCommandSucceeded(0, "", ""))
        assertFalse(callDndCommandSucceeded(1, "", ""))
        assertFalse(
            callDndCommandSucceeded(
                0, "", "java.lang.SecurityException: nope",
            ),
        )
        assertFalse(
            callDndCommandSucceeded(
                0, "SecurityException: nope", "",
            ),
        )
    }

    @Test
    fun imsRestoreJudgedAgainstOriginalSnapshot() {
        val reg = CallDndImsReadState.Registered
        val notReg = CallDndImsReadState.NotRegistered
        val noToken = CallDndImsReadState.NoToken
        val failed = CallDndImsReadState.ReadFailed
        // Registered on any reading (immediate or delayed
        // re-read) confirms, whatever the original was.
        assertTrue(callDndImsRestoreConfirmed(true, listOf(reg)))
        assertTrue(
            callDndImsRestoreConfirmed(
                true, listOf(notReg, failed, reg),
            ),
        )
        assertTrue(
            callDndImsRestoreConfirmed(null, listOf(noToken, reg)),
        )
        // Originally registered, explicitly still not
        // registered after delayed re-reads: unconfirmed.
        assertFalse(
            callDndImsRestoreConfirmed(true, listOf(notReg, notReg)),
        )
        // Unreadable state after a successful enable command
        // is accepted as restored; no dial test is asked for.
        assertTrue(
            callDndImsRestoreConfirmed(true, listOf(noToken, noToken)),
        )
        assertTrue(
            callDndImsRestoreConfirmed(true, listOf(failed, noToken)),
        )
        // Original unknown (legacy snapshot / emergency
        // restore): explicit not-registered never confirms,
        // unreadable is accepted on command success.
        assertFalse(callDndImsRestoreConfirmed(null, listOf(notReg)))
        assertTrue(
            callDndImsRestoreConfirmed(null, listOf(failed, failed)),
        )
        // Originally not registered: back to the original state
        // once the enable command succeeded, even though it
        // still reads not-registered or token-less. Demanding
        // registration it never had would trap pending-restore.
        assertTrue(callDndImsRestoreConfirmed(false, listOf(notReg)))
        assertTrue(
            callDndImsRestoreConfirmed(false, listOf(noToken, noToken)),
        )
    }

    @Test
    fun dualSimVerifiedOffNeedsEverySlotRead() {
        val reg = CallDndImsReadState.Registered
        val notReg = CallDndImsReadState.NotRegistered
        val noToken = CallDndImsReadState.NoToken
        val failed = CallDndImsReadState.ReadFailed
        // Both slots explicitly not registered: verified off.
        assertEquals(
            CallDndImsOffOutcome.VerifiedOff,
            callDndImsOffOutcome(
                listOf(listOf(notReg), listOf(notReg)),
            ),
        )
        // One slot still registered: not off, whichever order.
        assertEquals(
            CallDndImsOffOutcome.StillRegistered,
            callDndImsOffOutcome(listOf(listOf(notReg), listOf(reg))),
        )
        assertEquals(
            CallDndImsOffOutcome.StillRegistered,
            callDndImsOffOutcome(listOf(listOf(reg), listOf(notReg))),
        )
        // A later failed/token-less read does not erase an
        // explicit not-registered (not only the last read
        // counts), but registering again after reading off does.
        assertEquals(
            CallDndImsOffOutcome.VerifiedOff,
            callDndImsOffOutcome(listOf(listOf(notReg, failed))),
        )
        assertEquals(
            CallDndImsOffOutcome.StillRegistered,
            callDndImsOffOutcome(listOf(listOf(notReg, reg))),
        )
        assertEquals(
            CallDndImsOffOutcome.VerifiedOff,
            callDndImsOffOutcome(listOf(listOf(reg, notReg))),
        )
        // Token-less or failed reads with no explicit
        // registered reading: accepted on disable-command
        // success and displayed as on, never as verified.
        assertEquals(
            CallDndImsOffOutcome.AcceptedUnreadable,
            callDndImsOffOutcome(
                listOf(listOf(notReg), listOf(noToken, noToken)),
            ),
        )
        assertEquals(
            CallDndImsOffOutcome.AcceptedUnreadable,
            callDndImsOffOutcome(
                listOf(listOf(notReg), listOf(failed)),
            ),
        )
        assertEquals(
            CallDndImsOffOutcome.AcceptedUnreadable,
            callDndImsOffOutcome(listOf(listOf(failed, noToken))),
        )
        assertEquals(
            CallDndImsOffOutcome.ReadFailed,
            callDndImsOffOutcome(emptyList()),
        )
        assertEquals(
            CallDndImsOffOutcome.ReadFailed,
            callDndImsOffOutcome(listOf(emptyList())),
        )
    }

    @Test
    fun imsReadStateSplitsNoTokenFromReadFailure() {
        // Successful read, no token anywhere: the ROM exposes
        // no registration state.
        assertEquals(
            CallDndImsReadState.NoToken,
            callDndImsReadState(true, "", slot = 0, allowUntagged = false),
        )
        assertEquals(
            CallDndImsReadState.NoToken,
            callDndImsReadState(
                true, "garbage", slot = 0, allowUntagged = false,
            ),
        )
        // Failed/timed-out read command: never no-state, even
        // with empty output.
        assertEquals(
            CallDndImsReadState.ReadFailed,
            callDndImsReadState(false, "", slot = 0, allowUntagged = false),
        )
        // A token for the other slot only: state exists but
        // cannot be judged for this slot.
        assertEquals(
            CallDndImsReadState.ReadFailed,
            callDndImsReadState(
                true, "slot=1 imsregistered=true",
                slot = 0, allowUntagged = false,
            ),
        )
        // A token whose value cannot be judged (registering).
        assertEquals(
            CallDndImsReadState.ReadFailed,
            callDndImsReadState(
                true, "slot=0 imsRegistrationState=3",
                slot = 0, allowUntagged = false,
            ),
        )
        // Explicit readings pass through.
        assertEquals(
            CallDndImsReadState.Registered,
            callDndImsReadState(
                true, "slot=0 imsregistered=true",
                slot = 0, allowUntagged = false,
            ),
        )
        assertEquals(
            CallDndImsReadState.NotRegistered,
            callDndImsReadState(
                true, "slot=0 imsregistered=false",
                slot = 0, allowUntagged = false,
            ),
        )
    }

    @Test
    fun readBackTokensNeverCrossSlots() {
        val dump = "slot=0 imsregistered=false\n" +
            "slot=1 imsregistered=true"
        // Each slot is judged by its own tagged token only.
        assertEquals(
            false,
            callDndParseImsRegistered(dump, slot = 0, allowUntagged = false),
        )
        assertEquals(
            true,
            callDndParseImsRegistered(dump, slot = 1, allowUntagged = false),
        )
        // No token for the requested slot: unknown, not the
        // other card's state.
        assertNull(
            callDndParseImsRegistered(dump, slot = 2, allowUntagged = false),
        )
        // Untagged global tokens are dropped on multi-SIM
        // (allowUntagged=false) and only count when the caller
        // knows a single active SIM makes them unambiguous.
        assertNull(
            callDndParseImsRegistered(
                "imsregistered=true", slot = 0, allowUntagged = false,
            ),
        )
        assertEquals(
            true,
            callDndParseImsRegistered(
                "imsregistered=true", slot = 0, allowUntagged = true,
            ),
        )
        // Vendor state spellings.
        assertEquals(
            true,
            callDndParseImsRegistered(
                "imsRegistrationState=REGISTRATION_STATE_REGISTERED",
            ),
        )
        assertEquals(
            false,
            callDndParseImsRegistered(
                "imsRegistrationState=REGISTRATION_STATE_NOT_REGISTERED",
            ),
        )
    }

    @Test
    fun restoreFollowsSimMovedToAnotherSlot() {
        // Cards swapped slots while on: each subscription is
        // restored where it sits now.
        assertEquals(
            listOf(1, 0),
            callDndRestoreSlotMapping(
                recorded = listOf(0 to 10, 1 to 11),
                active = listOf(0 to 11, 1 to 10),
            ),
        )
        // Recorded SIM removed, another card in its slot: null,
        // so restore fails honestly and never touches the
        // replacement card.
        assertEquals(
            listOf(null, 1),
            callDndRestoreSlotMapping(
                recorded = listOf(0 to 10, 1 to 11),
                active = listOf(0 to 99, 1 to 11),
            ),
        )
        // Legacy record without subscription id, slot still
        // active: recorded slot.
        assertEquals(
            listOf(1),
            callDndRestoreSlotMapping(
                recorded = listOf(1 to null),
                active = listOf(0 to 10, 1 to 11),
            ),
        )
        // Active list without subscription ids (permission):
        // recorded slot when still active, null when gone.
        assertEquals(
            listOf(0, null),
            callDndRestoreSlotMapping(
                recorded = listOf(0 to 10, 1 to 11),
                active = listOf(0 to null),
            ),
        )
        // Two records claiming the same current slot are
        // ambiguous: both null.
        assertEquals(
            listOf(null, null),
            callDndRestoreSlotMapping(
                recorded = listOf(0 to 10, 1 to 10),
                active = listOf(0 to 10, 1 to 11),
            ),
        )
    }

    @Test
    fun earlyAlarmRearmsInsteadOfRestoringEarly() {
        val now = 1_800_000_000_000L
        // Fired before the deadline (early/stale): re-arm, never
        // restore the new restriction early, never drop auto-off.
        assertEquals(
            CallDndAlarmAction.RearmAlarm,
            callDndAlarmAction(
                CallDndFeatureState.On, now + 3_600_000L, now,
            ),
        )
        assertEquals(
            CallDndAlarmAction.RestoreNow,
            callDndAlarmAction(
                CallDndFeatureState.On, now, now,
            ),
        )
        assertEquals(
            CallDndAlarmAction.RestoreNow,
            callDndAlarmAction(
                CallDndFeatureState.On, now - 1_000L, now,
            ),
        )
        // No deadline: leftover alarm does nothing.
        assertEquals(
            CallDndAlarmAction.Ignore,
            callDndAlarmAction(CallDndFeatureState.On, null, now),
        )
        // Pending restore is already owed; firing retries it.
        assertEquals(
            CallDndAlarmAction.RestoreNow,
            callDndAlarmAction(
                CallDndFeatureState.PendingRestore,
                now + 3_600_000L,
                now,
            ),
        )
        assertEquals(
            CallDndAlarmAction.Ignore,
            callDndAlarmAction(CallDndFeatureState.Off, now - 1L, now),
        )
    }

    @Test
    fun forceClearOnlyForPendingRestore() {
        assertTrue(
            callDndForceClearAllowed(
                CallDndFeatureState.PendingRestore,
            ),
        )
        assertFalse(
            callDndForceClearAllowed(CallDndFeatureState.On),
        )
        assertFalse(
            callDndForceClearAllowed(CallDndFeatureState.Off),
        )
        assertFalse(
            callDndForceClearAllowed(
                CallDndFeatureState.Unsupported,
            ),
        )
    }

    @Test
    fun restartReverifyJudgesPerCardReadings() {
        val reg = CallDndImsReadState.Registered
        val notReg = CallDndImsReadState.NotRegistered
        val noToken = CallDndImsReadState.NoToken
        val failed = CallDndImsReadState.ReadFailed
        // Every recorded card explicitly not registered:
        // verified claim may come back.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnVerified,
            callDndRestartVerifyOutcome(
                true,
                mapOf(0 to listOf(notReg), 1 to listOf(notReg)),
            ),
        )
        // Token-less after successful re-disable: same
        // acceptance as turn-on, stays On instead of dying
        // in pending-restore at every restart.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnAccepted,
            callDndRestartVerifyOutcome(
                true,
                mapOf(0 to listOf(noToken), 1 to listOf(notReg)),
            ),
        )
        // One card registered again after the restart.
        assertEquals(
            CallDndRestartVerifyOutcome.PendingRestore,
            callDndRestartVerifyOutcome(
                true, mapOf(0 to listOf(notReg), 1 to listOf(reg)),
            ),
        )
        // A failed read is unreadable, accepted on
        // re-disable command success like turn-on.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnAccepted,
            callDndRestartVerifyOutcome(
                true,
                mapOf(0 to listOf(notReg), 1 to listOf(failed)),
            ),
        )
        // No readings at all is not a verification.
        assertEquals(
            CallDndRestartVerifyOutcome.PendingRestore,
            callDndRestartVerifyOutcome(true, emptyMap()),
        )
        // Shizuku not ready: stay On displayed as on,
        // whatever stale readings say; re-verification
        // stays owed.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnAccepted,
            callDndRestartVerifyOutcome(
                false,
                mapOf(0 to listOf(notReg), 1 to listOf(notReg)),
            ),
        )
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnAccepted,
            callDndRestartVerifyOutcome(false, emptyMap()),
        )
    }

    @Test
    fun restartRedisableTargetsRegisteredAndUnreadableCards() {
        // Only the card read back not-registered is left alone;
        // registered, token-less and failed-read cards are
        // re-disabled.
        assertEquals(
            listOf(1, 2, 3),
            callDndSlotsNeedingRedisable(
                mapOf(
                    0 to CallDndImsReadState.NotRegistered,
                    1 to CallDndImsReadState.Registered,
                    2 to CallDndImsReadState.NoToken,
                    3 to CallDndImsReadState.ReadFailed,
                ),
            ),
        )
        assertEquals(
            emptyList<Int>(),
            callDndSlotsNeedingRedisable(
                mapOf(
                    0 to CallDndImsReadState.NotRegistered,
                    1 to CallDndImsReadState.NotRegistered,
                ),
            ),
        )
    }

    @Test
    fun stateFileMissingIsOffButUnreadableOrCorruptIsPending() {
        // Genuinely no file: nothing recorded, Off.
        assertEquals(
            CallDndFeatureState.Off,
            callDndStateLoadFallback(
                CallDndStateFileStatus.Missing,
            ).state,
        )
        // IO failure is not "missing": the file may hold a
        // live restriction snapshot.
        assertEquals(
            CallDndFeatureState.PendingRestore,
            callDndStateLoadFallback(
                CallDndStateFileStatus.Unreadable,
            ).state,
        )
        // Corrupt content likewise keeps a pending restore.
        assertEquals(
            CallDndFeatureState.PendingRestore,
            callDndStateLoadFallback(
                CallDndStateFileStatus.Corrupt,
            ).state,
        )
    }

    @Test
    fun preservedStateFileIsNotOverwrittenUntilResolved() {
        // While preserving an unreadable/corrupt file,
        // automatic pending-restore saves (log appends,
        // failure marks) must not overwrite it.
        assertFalse(
            callDndSaveAllowed(
                true, CallDndFeatureState.PendingRestore,
            ),
        )
        assertFalse(
            callDndSaveAllowed(true, CallDndFeatureState.On),
        )
        // Resolved to Off (restore succeeded or user
        // force-cleared): replacing the file is the point.
        assertTrue(
            callDndSaveAllowed(true, CallDndFeatureState.Off),
        )
        // Normal operation saves every state as before.
        assertTrue(
            callDndSaveAllowed(
                false, CallDndFeatureState.PendingRestore,
            ),
        )
        assertTrue(
            callDndSaveAllowed(false, CallDndFeatureState.On),
        )
        assertTrue(
            callDndSaveAllowed(false, CallDndFeatureState.Off),
        )
    }

    @Test
    fun bootRestoresOverdueAndRearmsFutureDeadline() {
        val now = 1_800_000_000_000L
        // On, deadline passed while off: restore at boot.
        assertEquals(
            CallDndBootAction.RestoreNow,
            callDndBootAction(
                CallDndFeatureState.On, now - 1_000L, now,
            ),
        )
        // On, deadline still ahead: stay on, re-arm the alarm.
        assertEquals(
            CallDndBootAction.RearmAlarm,
            callDndBootAction(
                CallDndFeatureState.On, now + 3_600_000L, now,
            ),
        )
        // On with no deadline (never auto-off): stays On and
        // re-verifies, not demoted to pending-restore.
        assertEquals(
            CallDndBootAction.RearmAlarm,
            callDndBootAction(CallDndFeatureState.On, null, now),
        )
        // Pending restore already overdue: try restoring.
        assertEquals(
            CallDndBootAction.RestoreNow,
            callDndBootAction(
                CallDndFeatureState.PendingRestore, now - 1_000L, now,
            ),
        )
        assertEquals(
            CallDndBootAction.PromptPending,
            callDndBootAction(
                CallDndFeatureState.PendingRestore, null, now,
            ),
        )
        assertEquals(
            CallDndBootAction.None,
            callDndBootAction(CallDndFeatureState.Off, null, now),
        )
        assertEquals(
            CallDndBootAction.None,
            callDndBootAction(
                CallDndFeatureState.Unsupported, now - 1_000L, now,
            ),
        )
    }

    @Test
    fun imsParsingVendorSpellings() {
        // Spaced / hyphenated keys and two-word values: a
        // spelling the parser misses reads back null, which
        // used to trap restore in pending-restore.
        assertEquals(
            true,
            callDndParseImsRegistered(
                "IMS registration state: registered",
            ),
        )
        assertEquals(
            false,
            callDndParseImsRegistered(
                "IMS registration state: not registered",
            ),
        )
        assertEquals(
            true,
            callDndParseImsRegistered("ims-registered = true"),
        )
        assertEquals(
            true,
            callDndParseImsRegistered("ims state = registered"),
        )
        assertEquals(
            true,
            callDndParseImsRegistered("volteRegistered=yes"),
        )
        assertEquals(
            false,
            callDndParseImsRegistered("volteRegistered=no"),
        )
        // Quoted values.
        assertEquals(
            true,
            callDndParseImsRegistered("imsRegistered=\"true\""),
        )
        // Reg-state keys, including the numeric AOSP enum:
        // 2 registered, 1 not registered, and
        // unknown/registering/deregistering stay unreadable
        // instead of deciding either way.
        assertEquals(
            true,
            callDndParseImsRegistered("imsRegState=2"),
        )
        assertEquals(
            false,
            callDndParseImsRegistered("mImsRegistrationState=1"),
        )
        assertNull(callDndParseImsRegistered("imsRegState=0"))
        assertNull(callDndParseImsRegistered("imsRegState=3"))
        assertNull(callDndParseImsRegistered("imsRegState=4"))
        assertNull(
            callDndParseImsRegistered(
                "imsRegistrationState=registering",
            ),
        )
        // A boolean 1/0 on a non-state key still decides.
        assertEquals(
            true,
            callDndParseImsRegistered("imsRegistered=1"),
        )
        assertEquals(
            false,
            callDndParseImsRegistered("imsRegistered=0"),
        )
    }

    @Test
    fun imsParsingSectionHeadersAttributePerSlot() {
        // Raw dump sections in vendor header spellings: each
        // card is judged by its own section only.
        val dump = "Phone Id=0\n" +
            "  mImsRegistered=false\n" +
            "mSlotIndex=1\n" +
            "  IMS registration state: registered"
        assertEquals(
            false,
            callDndParseImsRegistered(
                dump, slot = 0, allowUntagged = false,
            ),
        )
        assertEquals(
            true,
            callDndParseImsRegistered(
                dump, slot = 1, allowUntagged = false,
            ),
        )
        // No section for the requested slot: unreadable, never
        // the other card's state.
        assertNull(
            callDndParseImsRegistered(
                dump, slot = 2, allowUntagged = false,
            ),
        )
        val bracketed = "slot[0] imsRegistered=false\n" +
            "slot[1] imsRegistered=true"
        assertEquals(
            false,
            callDndParseImsRegistered(
                bracketed, slot = 0, allowUntagged = false,
            ),
        )
        assertEquals(
            true,
            callDndParseImsRegistered(
                bracketed, slot = 1, allowUntagged = false,
            ),
        )
        // Header and token on one line.
        assertEquals(
            true,
            callDndParseImsRegistered(
                "mPhoneId=1 mImsRegistered=true",
                slot = 1,
                allowUntagged = false,
            ),
        )
        assertNull(
            callDndParseImsRegistered(
                "mPhoneId=1 mImsRegistered=true",
                slot = 0,
                allowUntagged = false,
            ),
        )
    }

    @Test
    fun restoreOutcomeAcceptsUnreadableOnCommandSuccess() {
        val reg = CallDndImsReadState.Registered
        val notReg = CallDndImsReadState.NotRegistered
        val noToken = CallDndImsReadState.NoToken
        val failed = CallDndImsReadState.ReadFailed
        // Token-less or failed readings after a successful
        // enable command: accepted as restored, displayed
        // as off, no dial test.
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(true, listOf(noToken, noToken)),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(null, listOf(noToken)),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(true, listOf(noToken, failed)),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(null, listOf(failed)),
        )
        // No readings at all judged nothing.
        assertEquals(
            CallDndImsRestoreOutcome.NotRegistered,
            callDndImsRestoreOutcome(null, emptyList()),
        )
        // An explicit not-registered reading is confirmed
        // un-restored, even mixed with token-less reads.
        assertEquals(
            CallDndImsRestoreOutcome.NotRegistered,
            callDndImsRestoreOutcome(true, listOf(noToken, notReg)),
        )
        assertEquals(
            CallDndImsRestoreOutcome.NotRegistered,
            callDndImsRestoreOutcome(null, listOf(notReg, notReg)),
        )
        // Registered on any reading, or originally not
        // registered, confirms.
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(true, listOf(noToken, reg)),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(false, listOf(noToken, noToken)),
        )
        // Aggregation: every slot must confirm; the most
        // definite failure names the attempt, and a confirmed
        // slot does not cover an unverified one.
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Confirmed,
                    CallDndImsRestoreOutcome.Confirmed,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Unverified,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Confirmed,
                    CallDndImsRestoreOutcome.Unverified,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.Unreadable,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Unverified,
                    CallDndImsRestoreOutcome.Unreadable,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.NotRegistered,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Unreadable,
                    CallDndImsRestoreOutcome.NotRegistered,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.CommandFailed,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Unreadable,
                    CallDndImsRestoreOutcome.CommandFailed,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.NotAttempted,
            callDndAggregateImsRestoreOutcome(emptyList()),
        )
    }

    @Test
    fun automaticRestoreRetriesAreFiniteAndSpaced() {
        val now = 1_800_000_000_000L
        // Deadline expiry of a live restriction always gets
        // its first attempt.
        assertEquals(
            CallDndAutoRestoreDecision.Allow,
            callDndAutoRestoreDecision(
                CallDndFeatureState.On, 0, null, now,
            ),
        )
        // Pending restore with budget left and backoff elapsed
        // may retry; inside the backoff it waits instead of
        // re-issuing ims-enable on every refresh.
        assertEquals(
            CallDndAutoRestoreDecision.Allow,
            callDndAutoRestoreDecision(
                CallDndFeatureState.PendingRestore, 1, now, now,
            ),
        )
        assertEquals(
            CallDndAutoRestoreDecision.Wait,
            callDndAutoRestoreDecision(
                CallDndFeatureState.PendingRestore,
                1,
                now + 30_000L,
                now,
            ),
        )
        // Budget spent: automatic retries stop for good, even
        // long after the last backoff. Only a manual tap or
        // force-clear moves it from here.
        assertEquals(
            CallDndAutoRestoreDecision.Stop,
            callDndAutoRestoreDecision(
                CallDndFeatureState.PendingRestore,
                CALL_DND_MAX_AUTO_RESTORE_ATTEMPTS,
                null,
                now + 86_400_000L,
            ),
        )
        assertEquals(
            CallDndAutoRestoreDecision.Stop,
            callDndAutoRestoreDecision(
                CallDndFeatureState.Off, 0, null, now,
            ),
        )
        // Backoff spaces retries out as failures accumulate,
        // and a just-failed manual attempt (0) also waits.
        assertTrue(callDndAutoRestoreBackoffMillis(0) >= 30_000L)
        assertTrue(
            callDndAutoRestoreBackoffMillis(2) >
                callDndAutoRestoreBackoffMillis(1),
        )
        assertTrue(
            callDndAutoRestoreBackoffMillis(3) >=
                callDndAutoRestoreBackoffMillis(2),
        )
    }

    @Test
    fun forceClearIsTheExitWhenReadBackStaysUnreadable() {
        // Unreadable read-back after a successful enable
        // command is accepted as restored now; force-clear
        // stays available in pending-restore, and only there.
        assertEquals(
            CallDndImsRestoreOutcome.Confirmed,
            callDndImsRestoreOutcome(
                null,
                listOf(
                    CallDndImsReadState.ReadFailed,
                    CallDndImsReadState.ReadFailed,
                ),
            ),
        )
        assertTrue(
            callDndForceClearAllowed(
                CallDndFeatureState.PendingRestore,
            ),
        )
        assertFalse(
            callDndForceClearAllowed(CallDndFeatureState.On),
        )
    }

    @Test
    fun untaggedAndOtherSlotTokensAreEvidenceNotNoToken() {
        // The command service now emits every token with its
        // attribution (slot=-1 before any header): a dual-SIM
        // dump whose only token is untagged, or sits in the
        // other card's section, is a failed read for this
        // slot — never the token-less ROM state.
        assertEquals(
            CallDndImsReadState.ReadFailed,
            callDndImsReadState(
                true, "slot=-1 imsregistered=true",
                slot = 0, allowUntagged = false,
            ),
        )
        assertEquals(
            CallDndImsReadState.ReadFailed,
            callDndImsReadState(
                true, "slot=1 imsregistered=false",
                slot = 0, allowUntagged = false,
            ),
        )
        // Single SIM: the untagged token is unambiguous.
        assertEquals(
            CallDndImsReadState.Registered,
            callDndImsReadState(
                true, "slot=-1 imsregistered=true",
                slot = 0, allowUntagged = true,
            ),
        )
        // Own token still decides beside other evidence.
        assertEquals(
            CallDndImsReadState.NotRegistered,
            callDndImsReadState(
                true,
                "slot=-1 imsregistered=true\n" +
                    "slot=0 imsregistered=false",
                slot = 0, allowUntagged = false,
            ),
        )
    }

    @Test
    fun readCommandSuccessNeedsEveryPipelineStage() {
        val ok = "__DUSTSKIP_DUMPSYS_EXIT__=0\n" +
            "__DUSTSKIP_AWK_EXIT__=0"
        assertTrue(callDndReadCommandSucceeded(true, ok))
        // Stream timeout: independent marker, never clean.
        assertFalse(
            callDndReadCommandSucceeded(
                true, ok + "\n__DUSTSKIP_STREAM_TIMEOUT__",
            ),
        )
        // awk failed / dumpsys failed / marker missing
        // (stale service) / command itself failed.
        assertFalse(
            callDndReadCommandSucceeded(
                true,
                "__DUSTSKIP_DUMPSYS_EXIT__=0\n" +
                    "__DUSTSKIP_AWK_EXIT__=1",
            ),
        )
        assertFalse(
            callDndReadCommandSucceeded(
                true,
                "__DUSTSKIP_DUMPSYS_EXIT__=255\n" +
                    "__DUSTSKIP_AWK_EXIT__=0",
            ),
        )
        assertFalse(
            callDndReadCommandSucceeded(
                true, "__DUSTSKIP_DUMPSYS_EXIT__=0",
            ),
        )
        assertFalse(callDndReadCommandSucceeded(false, ok))
        assertFalse(callDndReadCommandSucceeded(true, ""))
    }

    @Test
    fun networkLockKeepsOnlyOriginalDataTypes() {
        // Original with everything: lock keeps NR+LTE+LTE_CA.
        val all = NetworkMask.fromTypes((1..20).toSet())
        assertEquals(
            setOf(13, 19, 20),
            NetworkMask.toTypes(NetworkMask.lockedMask(all)!!),
        )
        // No NR originally: LTE + LTE_CA only, NR not invented.
        val noNr = NetworkMask.fromTypes(setOf(1, 2, 3, 13, 19))
        assertEquals(
            setOf(13, 19),
            NetworkMask.toTypes(NetworkMask.lockedMask(noNr)!!),
        )
        // LTE only stays LTE only.
        val lteOnly = NetworkMask.fromTypes(setOf(13, 16))
        assertEquals(
            setOf(13),
            NetworkMask.toTypes(NetworkMask.lockedMask(lteOnly)!!),
        )
        // No data type to keep: lock impossible, turn-on
        // must fail instead of killing data too.
        assertNull(
            NetworkMask.lockedMask(
                NetworkMask.fromTypes(setOf(1, 2, 3, 16)),
            ),
        )
        assertNull(NetworkMask.lockedMask("00000000000000000000"))
    }

    @Test
    fun emergencyRestoreOnlyUnlocksLockedLookingMask() {
        assertTrue(
            NetworkMask.looksLocked(
                NetworkMask.fromTypes(setOf(13, 19, 20)),
            ),
        )
        assertTrue(
            NetworkMask.looksLocked(
                NetworkMask.fromTypes(setOf(13, 18)),
            ),
        )
        // 还允许 2G/3G 回落的不是锁，不动用户自设。
        assertFalse(
            NetworkMask.looksLocked(
                NetworkMask.fromTypes(setOf(1, 3, 13, 19, 20)),
            ),
        )
        assertFalse(NetworkMask.looksLocked("00000000000000000000"))
        assertEquals(
            (1..20).toSet(),
            NetworkMask.toTypes(NetworkMask.automaticMask()),
        )
    }

    @Test
    fun networkLockReadBackMustShowNoFallbackAndKeptData() {
        val locked = NetworkMask.fromTypes(setOf(13, 19, 20))
        assertTrue(NetworkMask.maskLockConfirmed(locked, locked))
        // Extra non-fallback type (IWLAN 18) a ROM reports
        // does not fail the lock.
        assertTrue(
            NetworkMask.maskLockConfirmed(
                NetworkMask.fromTypes(setOf(13, 18, 19, 20)),
                locked,
            ),
        )
        // Any fallback type still allowed: not locked, for
        // every fallback type.
        for (type in NetworkMask.CS_FALLBACK_TYPES) {
            assertFalse(
                "fallback type $type",
                NetworkMask.maskLockConfirmed(
                    NetworkMask.fromTypes(setOf(13, 19, 20, type)),
                    locked,
                ),
            )
        }
        // Kept data type missing: data was collateral.
        assertFalse(
            NetworkMask.maskLockConfirmed(
                NetworkMask.fromTypes(setOf(13, 19)), locked,
            ),
        )
        assertFalse(
            NetworkMask.maskLockConfirmed(
                "00000000000000000000", locked,
            ),
        )
    }

    @Test
    fun maskParseRejectsUnknownTokens() {
        // An original that cannot be parsed whole is never
        // written back or locked from.
        assertNull(NetworkMask.parse("LTE|UNKNOWN_TYPE"))
        assertNull(NetworkMask.parse(""))
        assertEquals(
            setOf(13, 20),
            NetworkMask.toTypes(NetworkMask.parse("LTE|NR")!!),
        )
    }

    @Test
    fun slotRestoreRequiredPerCard() {
        // Explicit mark wins both ways.
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                true, imsDisabled = false,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
        assertFalse(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                false, imsDisabled = true,
                maskChanged = true,
                hasDisabledPackages = true,
            ),
        )
        // Legacy record with no marks at all: null defaults
        // to must-restore, never skip the whole card and
        // report success touching nothing.
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                null, imsDisabled = false,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
        // Legacy record, any attempt mark: restore it.
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                null, imsDisabled = true,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                null, imsDisabled = false,
                maskChanged = true,
                hasDisabledPackages = false,
            ),
        )
    }

    @Test
    fun maskLockAcceptedOnCommandSuccessUnlessExplicitlyWrong() {
        val locked = NetworkMask.fromTypes(setOf(13, 19, 20))
        // Read-back confirms the lock.
        assertTrue(
            NetworkMask.maskLockAccepted(true, locked, locked),
        )
        // Read-back unreadable after a successful set-mask:
        // accepted, no dial test, no unconfirmed banner.
        assertTrue(
            NetworkMask.maskLockAccepted(true, null, locked),
        )
        // Set-mask itself failed: never accepted, readable
        // or not.
        assertFalse(
            NetworkMask.maskLockAccepted(false, locked, locked),
        )
        assertFalse(
            NetworkMask.maskLockAccepted(false, null, locked),
        )
        // Readable mask still allowing a 2G/3G fallback
        // type: explicitly wrong, turn-on rolls back.
        for (type in NetworkMask.CS_FALLBACK_TYPES) {
            assertFalse(
                "fallback type $type",
                NetworkMask.maskLockAccepted(
                    true,
                    NetworkMask.fromTypes(
                        setOf(13, 19, 20, type),
                    ),
                    locked,
                ),
            )
        }
        // Readable mask that lost a kept data type, or
        // allows nothing at all: explicitly wrong.
        assertFalse(
            NetworkMask.maskLockAccepted(
                true,
                NetworkMask.fromTypes(setOf(13, 19)),
                locked,
            ),
        )
        assertFalse(
            NetworkMask.maskLockAccepted(
                true, "00000000000000000000", locked,
            ),
        )
    }

    @Test
    fun maskRestoreReadBackNeedsCommandSuccess() {
        val original = setOf(1, 13, 19, 20)
        assertTrue(
            callDndMaskRestoreConfirmed(true, original, original),
        )
        // Set-mask failed: never restored, whatever the
        // read-back prints.
        assertFalse(
            callDndMaskRestoreConfirmed(false, original, original),
        )
        assertFalse(
            callDndMaskRestoreConfirmed(false, null, original),
        )
        // Read-back unreadable after a successful set-mask:
        // accepted as restored.
        assertTrue(
            callDndMaskRestoreConfirmed(true, null, original),
        )
        // Symmetric: extra or missing types both fail.
        assertFalse(
            callDndMaskRestoreConfirmed(
                true, original + 18, original,
            ),
        )
        assertFalse(
            callDndMaskRestoreConfirmed(
                true, original - 1, original,
            ),
        )
        // Empty sets never confirm each other, and a
        // readable empty mask is explicitly wrong.
        assertFalse(
            callDndMaskRestoreConfirmed(
                true, emptySet(), emptySet(),
            ),
        )
        assertFalse(
            callDndMaskRestoreConfirmed(
                true, emptySet(), original,
            ),
        )
        assertFalse(
            NetworkMask.sameTypes(
                "00000000000000000000",
                "00000000000000000000",
            ),
        )
        assertFalse(
            NetworkMask.maskLockConfirmed(
                NetworkMask.fromTypes(setOf(13, 19, 20)),
                "00000000000000000000",
            ),
        )
    }

    @Test
    fun retryAlarmKeyIncludesExactPermission() {
        val at = 1_000_000L
        assertEquals(
            callDndRetryAlarmKey(at, true, armedExact = true),
            callDndRetryAlarmKey(at, true, armedExact = true),
        )
        // Same retry time, permission changed: different
        // key, so the alarm re-arms instead of being
        // swallowed as already scheduled.
        assertFalse(
            callDndRetryAlarmKey(at, true, armedExact = true) ==
                callDndRetryAlarmKey(
                    at, false, armedExact = false,
                ),
        )
        // Granted but the exact call failed and an inexact
        // fallback is armed: a different key from exact
        // armed, so refresh retries exact instead of
        // swallowing the fallback as already scheduled.
        assertFalse(
            callDndRetryAlarmKey(at, true, armedExact = true) ==
                callDndRetryAlarmKey(
                    at, true, armedExact = false,
                ),
        )
    }
    @Test
    fun legacyOnRecordRestoresEveryRecordedCard() {
        // Legacy On record with no attempt marks at all:
        // derivation used to say "never attempted" for
        // every card, restore touched nothing and still
        // reported success. On includes every recorded
        // card; pending-restore keeps the per-card marks.
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.On,
                null, imsDisabled = false,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.On,
                false, imsDisabled = false,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
        // Pending legacy record: null mark must restore too.
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                null, imsDisabled = false,
                maskChanged = false,
                hasDisabledPackages = false,
            ),
        )
    }

    @Test
    fun arbitraryImsStateFieldsAreNotRegistrationTokens() {
        // ims*state fields that are not registration keys
        // must neither decide the read-back nor count as
        // a token that exists but cannot be judged.
        for (dump in listOf(
            "imsCallState=2",
            "imsServiceState=registered",
            "imsFeatureState=true",
            "volteCallState=1",
            "mImsMmTelState=registered",
        )) {
            assertNull(dump, callDndParseImsRegistered(dump))
            assertEquals(
                dump,
                CallDndImsReadState.NoToken,
                callDndImsReadState(true, dump),
            )
        }
        // Real registration keys still decide, voice
        // registration included.
        assertEquals(
            true,
            callDndParseImsRegistered(
                "imsVoiceRegistered=true",
            ),
        )
        assertEquals(
            false,
            callDndParseImsRegistered(
                "slot=0 imsCallState=2\n" +
                    "slot=0 imsRegistered=false",
                slot = 0, allowUntagged = false,
            ),
        )
    }

    @Test
    fun maskOriginalUnknownOutcomeStaysDistinct() {
        // Mask-unknown is its own outcome, outranking the
        // accepted-unverified IMS outcome, so the record
        // stays pending instead of clearing to Off.
        assertEquals(
            CallDndImsRestoreOutcome.MaskOriginalUnknown,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Confirmed,
                    CallDndImsRestoreOutcome
                        .MaskOriginalUnknown,
                ),
            ),
        )
        assertEquals(
            CallDndImsRestoreOutcome.MaskOriginalUnknown,
            callDndAggregateImsRestoreOutcome(
                listOf(
                    CallDndImsRestoreOutcome.Unverified,
                    CallDndImsRestoreOutcome
                        .MaskOriginalUnknown,
                ),
            ),
        )
    }

    @Test
    fun legacyMaskRestoreDerivationShared() {
        // Global flag only, no per-slot mark: legacy lock,
        // every card counts as mask-changed in both restore
        // and re-verification, so the locked current mask
        // is never adopted as the original.
        assertEquals(
            true,
            callDndLegacyMaskRestore(true, listOf(false, false)),
        )
        assertEquals(
            true,
            callDndEffectiveMaskChanged(false, true),
        )
        // A per-slot mark makes the global flag redundant,
        // not a reason to touch the unmarked card.
        assertEquals(
            false,
            callDndLegacyMaskRestore(true, listOf(true, false)),
        )
        assertEquals(
            false,
            callDndEffectiveMaskChanged(false, false),
        )
        assertEquals(
            false,
            callDndLegacyMaskRestore(false, listOf(false)),
        )
    }

    @Test
    fun reverifyMaskDecisionNeedsDataTypeAndKnownOriginal() {
        val locked = setOf(13, 19, 20)
        val unlocked = setOf(1, 13, 16, 19, 20)
        // Already locked, original unknown: stay
        // unverified, do not adopt the locked mask.
        assertEquals(
            CallDndReverifyMaskDecision.UnknownAlreadyLocked,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = true,
                maskOriginalUnknown = true,
                currentTypes = locked,
            ),
        )
        // Fallback types back, original unknown: re-lock
        // without recording current as the original.
        assertEquals(
            CallDndReverifyMaskDecision.UnknownLockNow,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = true,
                maskOriginalUnknown = false,
                currentTypes = unlocked,
            ),
        )
        // No data type at all is not a locked mask: fail
        // instead of staying On unverified.
        assertEquals(
            CallDndReverifyMaskDecision.FailNoDataType,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = true,
                maskOriginalUnknown = true,
                currentTypes = setOf(18),
            ),
        )
        assertEquals(
            CallDndReverifyMaskDecision.FailNoDataType,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = false,
                maskOriginalUnknown = true,
                currentTypes = emptySet(),
            ),
        )
        // Never locked by this build: current is the
        // untouched original.
        assertEquals(
            CallDndReverifyMaskDecision
                .AdoptCurrentAsOriginal,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = false,
                maskOriginalUnknown = false,
                currentTypes = unlocked,
            ),
        )
        // Known original always locks from the original.
        assertEquals(
            CallDndReverifyMaskDecision
                .LockWithKnownOriginal,
            callDndReverifyMaskDecision(
                originalKnown = true, maskChanged = true,
                maskOriginalUnknown = false,
                currentTypes = null,
            ),
        )
        assertEquals(
            CallDndReverifyMaskDecision.FailUnreadable,
            callDndReverifyMaskDecision(
                originalKnown = false, maskChanged = true,
                maskOriginalUnknown = true,
                currentTypes = null,
            ),
        )
    }


    @Test
    fun legacyGlobalMaskPendingCardIsRestored() {
        // Legacy pending record: only the global mask flag,
        // no per-slot marks. Restore must pass the effective
        // mask-changed into the per-card decision; the raw
        // false skipped the whole card and reported success.
        val legacy = callDndLegacyMaskRestore(
            globalMaskRestoreRequired = true,
            slotMaskChanged = listOf(false, false),
        )
        assertTrue(legacy)
        assertTrue(
            callDndSlotRestoreRequired(
                CallDndFeatureState.PendingRestore,
                null, imsDisabled = false,
                maskChanged = callDndEffectiveMaskChanged(
                    slotMaskChanged = false,
                    legacyMaskRestore = legacy,
                ),
                hasDisabledPackages = false,
            ),
        )
        // One slot marked: the global flag no longer
        // derives the other card.
        assertFalse(
            callDndLegacyMaskRestore(
                globalMaskRestoreRequired = true,
                slotMaskChanged = listOf(true, false),
            ),
        )
    }

    @Test
    fun forceClearGateByStateAndOutcome() {
        assertTrue(
            callDndForceClearAllowed(
                CallDndFeatureState.PendingRestore,
                CallDndImsRestoreOutcome.NotAttempted,
            ),
        )
        assertTrue(
            callDndForceClearAllowed(
                CallDndFeatureState.Off,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
            ),
        )
        // On with that outcome: no dead button, the live
        // restriction's record is not clearable.
        assertFalse(
            callDndForceClearAllowed(
                CallDndFeatureState.On,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
            ),
        )
        assertFalse(
            callDndForceClearAllowed(
                CallDndFeatureState.Off,
                CallDndImsRestoreOutcome.Unverified,
            ),
        )
        assertFalse(
            callDndForceClearAllowed(
                CallDndFeatureState.Off,
                CallDndImsRestoreOutcome.Confirmed,
            ),
        )
    }

    @Test
    fun homeBannerKindTextAndClickAgree() {
        fun kind(
            state: CallDndFeatureState,
            verified: Boolean?,
            outcome: CallDndImsRestoreOutcome,
            shizuku: Boolean,
            notif: Boolean,
        ) = callDndHomeBannerKind(
            state, verified, outcome, shizuku, notif,
        )
        // Confirmed On: never "not restored yet", whatever
        // Shizuku/notification did afterwards.
        assertEquals(
            CallDndHomeBannerKind.On,
            kind(
                CallDndFeatureState.On, true,
                CallDndImsRestoreOutcome.NotAttempted,
                shizuku = false, notif = false,
            ),
        )
        // Unreadable while on: plain on banner, no prompt.
        assertEquals(
            CallDndHomeBannerKind.On,
            kind(
                CallDndFeatureState.On, null,
                CallDndImsRestoreOutcome.NotAttempted,
                shizuku = true, notif = false,
            ),
        )
        // Explicitly still registered while on: prompts.
        assertEquals(
            CallDndHomeBannerKind.OnStillRegistered,
            kind(
                CallDndFeatureState.On, false,
                CallDndImsRestoreOutcome.NotAttempted,
                shizuku = true, notif = false,
            ),
        )
        // Blocked texts only for pending-restore.
        assertEquals(
            CallDndHomeBannerKind.PendingBlockedShizuku,
            kind(
                CallDndFeatureState.PendingRestore, null,
                CallDndImsRestoreOutcome.CommandFailed,
                shizuku = false, notif = false,
            ),
        )
        assertEquals(
            CallDndHomeBannerKind.PendingBlockedNotification,
            kind(
                CallDndFeatureState.PendingRestore, null,
                CallDndImsRestoreOutcome.CommandFailed,
                shizuku = true, notif = false,
            ),
        )
        assertEquals(
            CallDndHomeBannerKind.Pending,
            kind(
                CallDndFeatureState.PendingRestore, null,
                CallDndImsRestoreOutcome.CommandFailed,
                shizuku = true, notif = true,
            ),
        )
        // A legacy unverified Off record no longer banners;
        // the upgrade migration clears it.
        assertNull(
            kind(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.Unverified,
                shizuku = true, notif = false,
            ),
        )
        // Mask-unknown banners even while on, outranking the
        // plain on text.
        assertEquals(
            CallDndHomeBannerKind.MaskOriginalUnknown,
            kind(
                CallDndFeatureState.On, true,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
                shizuku = true, notif = true,
            ),
        )
        assertEquals(
            CallDndHomeBannerKind.MaskOriginalUnknown,
            kind(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
                shizuku = true, notif = true,
            ),
        )
        // Pending mask-unknown outranks blocked wording.
        assertEquals(
            CallDndHomeBannerKind.MaskOriginalUnknown,
            kind(
                CallDndFeatureState.PendingRestore, null,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
                shizuku = false, notif = false,
            ),
        )
        assertNull(
            kind(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.Confirmed,
                shizuku = true, notif = true,
            ),
        )
        // Click: only the notification-blocked text goes to
        // notification settings; "see details" texts land
        // on the feature page.
        assertEquals(
            CallDndHomeBannerClick.NotificationSettings,
            callDndHomeBannerClick(
                CallDndHomeBannerKind
                    .PendingBlockedNotification,
            ),
        )
        for (other in CallDndHomeBannerKind.entries) {
            if (other != CallDndHomeBannerKind
                    .PendingBlockedNotification
            ) {
                assertEquals(
                    CallDndHomeBannerClick.FeaturePage,
                    callDndHomeBannerClick(other),
                )
            }
        }
    }

    @Test
    fun unverifiedRecordMigrationClearsOnlyLegacyUnconfirmed() {
        // Off + legacy unverified/unreadable clears.
        assertEquals(
            null to CallDndImsRestoreOutcome.Confirmed,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.Unverified,
            ),
        )
        assertEquals(
            null to CallDndImsRestoreOutcome.Confirmed,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.Unreadable,
            ),
        )
        // On with no claim is accepted as on.
        assertEquals(
            true to CallDndImsRestoreOutcome.NotAttempted,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.On, null,
                CallDndImsRestoreOutcome.NotAttempted,
            ),
        )
        // Explicit still-registered, pending restore and
        // mask-unknown are owed work, never cleared.
        assertEquals(
            false to CallDndImsRestoreOutcome.NotAttempted,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.On, false,
                CallDndImsRestoreOutcome.NotAttempted,
            ),
        )
        assertEquals(
            null to CallDndImsRestoreOutcome.Unverified,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.PendingRestore, null,
                CallDndImsRestoreOutcome.Unverified,
            ),
        )
        assertEquals(
            null to CallDndImsRestoreOutcome.MaskOriginalUnknown,
            callDndMigrateUnverifiedRecord(
                CallDndFeatureState.Off, null,
                CallDndImsRestoreOutcome.MaskOriginalUnknown,
            ),
        )
    }

    @Test
    fun logCommandLineNeverPrintsLongCommandsWhole() {
        assertEquals(
            "cmd phone ims disable -s 0",
            callDndLogCommandLine("cmd phone ims disable -s 0"),
        )
        // Whitespace collapses to one line.
        assertEquals(
            "dumpsys telephony.registry | grep x",
            callDndLogCommandLine(
                "dumpsys  telephony.registry\n  | grep x",
            ),
        )
        val long = "dumpsys " + "x".repeat(200)
        val line = callDndLogCommandLine(long)
        assertTrue(line.length < long.length)
        assertTrue(line.endsWith("…(208 chars)"))
        assertTrue(line.startsWith("dumpsys xxx"))
    }

}
