package li.gkd.app.calldnd

import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.callDndCommandSucceeded
import li.gkd.app.ui.settings.callDndForceClearAllowed
import li.gkd.app.ui.settings.callDndImsRestoreConfirmed
import li.gkd.app.ui.settings.callDndParseImsRegistered
import li.gkd.app.ui.settings.CallDndBootAction
import li.gkd.app.ui.settings.callDndBootAction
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
    fun imsRestoreNeedsRegisteredReadBack() {
        // Registered on the first read-back: confirmed.
        assertTrue(callDndImsRestoreConfirmed(true, null))
        // Unreadable first, registered on the delayed re-read.
        assertTrue(callDndImsRestoreConfirmed(null, true))
        // Explicitly not registered never confirms.
        assertFalse(callDndImsRestoreConfirmed(false, null))
        assertFalse(callDndImsRestoreConfirmed(null, false))
        // Still unreadable after the delayed re-read is not a
        // restore: it lands in pending-restore, never fake-off.
        assertFalse(callDndImsRestoreConfirmed(null, null))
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
