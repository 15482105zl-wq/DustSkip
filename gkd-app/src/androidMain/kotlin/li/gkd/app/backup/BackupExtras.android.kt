package li.gkd.app.backup

import com.dustan.skipread.speak.NotificationSwitch
import com.dustan.skipread.speak.Prefs
import com.dustan.skipread.speak.SpeakState
import li.gkd.app.app
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.calldnd.CallDndStateStore
import li.gkd.app.logging.LogUtils
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndSimSelection
import org.json.JSONObject

actual fun exportSpeakBackup(): String? =
    runCatching { Prefs.exportBackupJson(app) }
        .onFailure { LogUtils.d("export speak backup failed", it) }
        .getOrNull()

actual fun importSpeakBackup(text: String) {
    // Reading settings go through the reading module's own storage
    // interface; a bad section never fails the rest of the import.
    runCatching {
        if (Prefs.importBackupJson(app, text)) {
            SpeakState.refresh(app)
            NotificationSwitch.refresh(app)
        } else {
            LogUtils.d("speak backup section unreadable, skipped")
        }
    }.onFailure { LogUtils.d("import speak backup failed, skipped", it) }
}

actual fun exportCallDndBackup(): String? =
    runCatching {
        // Settings only: running state and per-slot snapshots are
        // deliberately not backed up, so restoring can never overwrite
        // a pending restore.
        val persisted = CallDndStateStore.load()
        JSONObject()
            .put("version", 1)
            .put("simSelection", persisted.simSelection.name)
            .put("autoOff", persisted.autoOff.name)
            .put("firstConfirmSeen", persisted.firstConfirmSeen)
            .toString()
    }.onFailure { LogUtils.d("export call dnd backup failed", it) }.getOrNull()

actual fun importCallDndBackup(text: String) {
    runCatching {
        val json = JSONObject(text)
        CallDndSimSelection.entries
            .firstOrNull { it.name == json.optString("simSelection") }
            ?.let { CallDndController.setSimSelection(it) }
        CallDndAutoOff.entries
            .firstOrNull { it.name == json.optString("autoOff") }
            ?.let { CallDndController.setAutoOff(it) }
        if (json.optBoolean("firstConfirmSeen", false)) {
            CallDndController.markFirstConfirmSeen()
        }
    }.onFailure { LogUtils.d("import call dnd backup failed, skipped", it) }
}
