package li.gkd.app.calldnd

import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.callDndCommandSucceeded
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.CallDndAlarmAction
import li.gkd.app.ui.settings.CallDndBootAction
import li.gkd.app.ui.settings.callDndAggregateImsVerifiedOff
import li.gkd.app.ui.settings.callDndAlarmAction
import li.gkd.app.ui.settings.callDndBootAction
import li.gkd.app.ui.settings.callDndRestoreSlotMapping
import li.gkd.app.ui.settings.callDndTurnOnSlots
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
        // Registered on any reading (immediate or delayed
        // re-read) confirms, whatever the original was.
        assertTrue(
            callDndImsRestoreConfirmed(true, listOf(true)),
        )
        assertTrue(
            callDndImsRestoreConfirmed(true, listOf(false, null, true)),
        )
        assertTrue(
            callDndImsRestoreConfirmed(null, listOf(null, true)),
        )
        // Originally registered, never reads registered again:
        // unconfirmed, even after delayed re-reads.
        assertFalse(
            callDndImsRestoreConfirmed(true, listOf(false, false)),
        )
        assertFalse(
            callDndImsRestoreConfirmed(true, listOf(null, null)),
        )
        // Original unknown (legacy snapshot / emergency restore):
        // not-registered or unreadable never confirms.
        assertFalse(
            callDndImsRestoreConfirmed(null, listOf(false)),
        )
        assertFalse(
            callDndImsRestoreConfirmed(null, listOf(null, null)),
        )
        // Originally not registered: back to the original state
        // once the enable command succeeded, even though it
        // still reads not-registered or unreadable. Demanding
        // registration it never had would trap pending-restore.
        assertTrue(
            callDndImsRestoreConfirmed(false, listOf(false)),
        )
        assertTrue(
            callDndImsRestoreConfirmed(false, listOf(null, null)),
        )
    }

    @Test
    fun dualSimVerifiedOffNeedsEverySlotRead() {
        // Both slots explicitly not registered: verified off.
        assertEquals(
            true,
            callDndAggregateImsVerifiedOff(listOf(false, false)),
        )
        // One slot still registered: not off, whichever order.
        assertEquals(
            false,
            callDndAggregateImsVerifiedOff(listOf(false, true)),
        )
        assertEquals(
            false,
            callDndAggregateImsVerifiedOff(listOf(true, false)),
        )
        // One slot unreadable: unknown, never covered by the
        // other card reading not-registered.
        assertNull(
            callDndAggregateImsVerifiedOff(listOf(false, null)),
        )
        assertNull(
            callDndAggregateImsVerifiedOff(listOf(null, false)),
        )
        assertNull(callDndAggregateImsVerifiedOff(listOf(null)))
        assertNull(callDndAggregateImsVerifiedOff(emptyList()))
        assertEquals(
            true,
            callDndAggregateImsVerifiedOff(listOf(false)),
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
        // Every recorded card explicitly not registered:
        // verified claim may come back.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnVerified,
            callDndRestartVerifyOutcome(
                true, mapOf(0 to false, 1 to false),
            ),
        )
        // One card registered again after the restart: not
        // verified, lands in pending restore if re-disable
        // does not fix the final reading.
        assertEquals(
            CallDndRestartVerifyOutcome.PendingRestore,
            callDndRestartVerifyOutcome(
                true, mapOf(0 to false, 1 to true),
            ),
        )
        // One card unreadable: unconfirmed, never covered by
        // the other card reading not-registered.
        assertEquals(
            CallDndRestartVerifyOutcome.PendingRestore,
            callDndRestartVerifyOutcome(
                true, mapOf(0 to false, 1 to null),
            ),
        )
        // No readings at all is not a verification.
        assertEquals(
            CallDndRestartVerifyOutcome.PendingRestore,
            callDndRestartVerifyOutcome(true, emptyMap()),
        )
        // Shizuku not ready: stay On but unverified (the
        // verified claim was cleared at restart), whatever
        // stale readings say.
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnUnverified,
            callDndRestartVerifyOutcome(
                false, mapOf(0 to false, 1 to false),
            ),
        )
        assertEquals(
            CallDndRestartVerifyOutcome.StayOnUnverified,
            callDndRestartVerifyOutcome(false, emptyMap()),
        )
    }

    @Test
    fun restartRedisableTargetsRegisteredAndUnreadableCards() {
        // Only the card read back not-registered is left alone;
        // registered and unreadable cards are re-disabled.
        assertEquals(
            listOf(1, 2),
            callDndSlotsNeedingRedisable(
                mapOf(0 to false, 1 to true, 2 to null),
            ),
        )
        assertEquals(
            emptyList<Int>(),
            callDndSlotsNeedingRedisable(
                mapOf(0 to false, 1 to false),
            ),
        )
        assertEquals(
            listOf(0),
            callDndSlotsNeedingRedisable(mapOf(0 to true)),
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
        // On with no deadline: prompt to restore.
        assertEquals(
            CallDndBootAction.PromptPending,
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
}
