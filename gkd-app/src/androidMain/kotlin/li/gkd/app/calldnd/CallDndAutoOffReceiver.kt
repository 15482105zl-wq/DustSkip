package li.gkd.app.calldnd

import li.gkd.app.ui.settings.CallDndImsRestoreOutcome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Exact-alarm expiry and notification actions for call do-not-disturb.
 * All paths funnel into the controller restore, which is serialized
 * with manual turn-off and emergency restore.
 */
class CallDndAutoOffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_AUTO_OFF ->
                        CallDndController.restoreFromAlarm(
                            intent.getLongExtra(EXTRA_DEADLINE, -1L)
                                .takeIf { it > 0 },
                        )
                    ACTION_TURN_OFF, ACTION_RESTORE -> {
                        val snapshot = CallDndController.snapshot.value
                        val simLabel =
                            CallDndNotifications.simLabel(
                                snapshot.activeSlots,
                                snapshot.simSelection,
                            )
                        val result = CallDndController.restore()
                        // An unverified restore is reported as
                        // unverified here too, never as 已还原.
                        CallDndNotifications.showRestoreResult(
                            result.success,
                            simLabel,
                            unverified = result.restoreOutcome ==
                                CallDndImsRestoreOutcome.Unverified,
                        )
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_AUTO_OFF = "li.gkd.app.calldnd.AUTO_OFF"
        const val ACTION_TURN_OFF = "li.gkd.app.calldnd.TURN_OFF"
        const val ACTION_RESTORE = "li.gkd.app.calldnd.RESTORE"

        /** Deadline the alarm was armed for; -1 when unknown. */
        const val EXTRA_DEADLINE = "li.gkd.app.calldnd.DEADLINE"
    }
}
