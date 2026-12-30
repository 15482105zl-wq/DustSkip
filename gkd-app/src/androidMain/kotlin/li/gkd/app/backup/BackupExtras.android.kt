package li.gkd.app.backup

import com.dustan.skipread.island.IslandController
import com.dustan.skipread.quiet.CarrierQuietController
import com.dustan.skipread.speak.NotificationSwitch
import com.dustan.skipread.speak.Prefs
import com.dustan.skipread.speak.SpeakEngine
import com.dustan.skipread.speak.SpeakState
import li.gkd.app.app
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.calldnd.CallDndStateStore
import li.gkd.app.logging.LogUtils
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import org.json.JSONObject

actual fun exportSpeakBackup(): String? =
    runCatching { Prefs.exportBackupJson(app) }
        .onFailure { LogUtils.d("export speak backup failed", it) }
        .getOrNull()

actual fun importSpeakBackup(text: String): BackupSectionResult {
    // Reading settings go through the reading module's own storage
    // interface; a bad section never fails the rest of the import, but
    // it is reported instead of silently counting as restored.
    val sanitized = sanitizeSpeakBackup(text) ?: run {
        LogUtils.d("speak backup section unreadable, skipped")
        return BackupSectionResult.Failed
    }
    return runCatching {
        if (!Prefs.importBackupJson(app, sanitized.first)) {
            LogUtils.d("speak backup section unreadable, skipped")
            return@runCatching BackupSectionResult.Failed
        }
        SpeakState.refresh(app)
        NotificationSwitch.refresh(app)
        // Restoring the master switch off must stop speech already in
        // progress, and engine-side switches (volume/shake stop, duck)
        // must re-read now instead of from the next notification.
        if (!Prefs.masterEnabled(app)) {
            SpeakEngine.stopAll()
        }
        SpeakEngine.refreshSettings(app)
        if (sanitized.second) BackupSectionResult.Partial
        else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import speak backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }
}

/**
 * Clamps numeric reading settings to the ranges the UI can produce and
 * drops wrongly typed values before they reach storage, where they
 * would otherwise be skipped silently or stored out of range.
 * Returns the cleaned JSON plus whether anything had to be corrected,
 * or null when the section is not a readable object at all.
 */
private fun sanitizeSpeakBackup(text: String): Pair<String, Boolean>? {
    val json = try {
        JSONObject(text)
    } catch (e: Exception) {
        return null
    }
    var corrected = false
    fun clamp(key: String, range: IntRange) {
        if (!json.has(key) || json.isNull(key)) return
        val value = json.opt(key) as? Number
        if (value == null) {
            json.remove(key)
            corrected = true
            return
        }
        val clamped = value.toInt().coerceIn(range)
        if (clamped != value.toInt()) {
            json.put(key, clamped)
            corrected = true
        }
    }
    fun checkBoolean(key: String) {
        if (!json.has(key) || json.isNull(key)) return
        if (json.opt(key) !is Boolean) {
            json.remove(key)
            corrected = true
        }
    }
    listOf(
        "masterEnabled",
        "volumeStop",
        "shakeStop",
        "notificationSwitch",
        "screenOnSpeak",
        "silentNoSpeak",
        "dndNoSpeak",
        "quietEnabled",
        "dedupe",
        "skipGroupSummary",
        "duckMusic",
    ).forEach(::checkBoolean)
    clamp("readMode", 0..1)
    // 0 means no length limit; the UI offers up to 200 otherwise.
    clamp("maxLength", 0..200)
    clamp("quietStart", 0..1439)
    clamp("quietEnd", 0..1439)
    clamp("shakeLevel", 0..2)
    clamp("shakeSensitivity", 0..100)
    if (json.has("ignoreWords") && !json.isNull("ignoreWords") &&
        json.opt("ignoreWords") !is String
    ) {
        json.remove("ignoreWords")
        corrected = true
    }
    if (json.has("selectedApps") && !json.isNull("selectedApps") &&
        json.optJSONArray("selectedApps") == null
    ) {
        json.remove("selectedApps")
        corrected = true
    }
    return json.toString() to corrected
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

actual fun importCallDndBackup(text: String): BackupSectionResult =
    runCatching {
        val json = JSONObject(text)
        var partial = false
        val snapshot = CallDndController.snapshot.value
        // While call do-not-disturb is on (or waiting to restore), the
        // SIM selection is locked to the slots recorded at turn-on and
        // changing auto-off would restart the full duration from now.
        // Hold both back and report partial instead of silently
        // dropping the selection or extending the current session.
        val locked = snapshot.state != CallDndFeatureState.Off
        val simSelection =
            CallDndSimSelection.entries
                .firstOrNull { it.name == json.optString("simSelection") }
        if (json.has("simSelection") && simSelection == null) partial = true
        if (simSelection != null && simSelection != snapshot.simSelection) {
            if (locked) partial = true
            else CallDndController.setSimSelection(simSelection)
        }
        val autoOff =
            CallDndAutoOff.entries
                .firstOrNull { it.name == json.optString("autoOff") }
        if (json.has("autoOff") && autoOff == null) partial = true
        if (autoOff != null && autoOff != snapshot.autoOff) {
            if (locked) partial = true
            else CallDndController.setAutoOff(autoOff)
        }
        if (json.optBoolean("firstConfirmSeen", false)) {
            CallDndController.markFirstConfirmSeen()
        }
        if (partial) BackupSectionResult.Partial else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import call dnd backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }

actual fun exportQuietBackup(): String? =
    runCatching { QuietBackup.encode(CarrierQuietController.backupState()) }
        .onFailure { LogUtils.d("export carrier quiet backup failed", it) }
        .getOrNull()

actual fun importQuietBackup(text: String): BackupSectionResult {
    val decoded = QuietBackup.decode(text) ?: run {
        LogUtils.d("carrier quiet backup section unreadable, skipped")
        return BackupSectionResult.Failed
    }
    return runCatching {
        CarrierQuietController.restoreBackupState(decoded.state)
        if (decoded.corrected) BackupSectionResult.Partial
        else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import carrier quiet backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }
}

actual fun exportIslandBackup(): String? =
    runCatching {
        val p = app.getSharedPreferences("dust_island", android.content.Context.MODE_PRIVATE)
        val json = JSONObject()
        p.all.forEach { (k, v) -> json.put(k, v) }
        json.toString()
    }.onFailure { LogUtils.d("export island backup failed", it) }.getOrNull()

actual fun importIslandBackup(text: String): BackupSectionResult =
    runCatching {
        val json = JSONObject(text)
        val p = app.getSharedPreferences("dust_island", android.content.Context.MODE_PRIVATE)
        val editor = p.edit()
        var partial = false
        json.keys().forEach { key ->
            when (val v = json.opt(key)) {
                is Boolean -> editor.putBoolean(key, v)
                is Int -> editor.putInt(key, v)
                is Long -> editor.putLong(key, v)
                is Double -> editor.putFloat(key, v.toFloat())
                is String -> editor.putString(key, v)
                else -> partial = true
            }
        }
        editor.apply()
        IslandController.ensureStarted(app)
        if (partial) BackupSectionResult.Partial else BackupSectionResult.Restored
    }.onFailure { LogUtils.d("import island backup failed, skipped", it) }
        .getOrElse { BackupSectionResult.Failed }
