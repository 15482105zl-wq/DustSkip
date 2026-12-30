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
        val json = JSONObject()
        // 只导出已知设置键，类型与导入白名单一一对应。
        // 默认值也导出：源机没拨过的开关在备份里是明确的关，
        // 导入机才能恢复成关，而不是缺席保留现状。
        val ip = com.dustan.skipread.island.IslandPrefs
        json.put("enabled", ip.enabled(app))
        json.put("chargingResident", ip.chargingResident(app))
        json.put("a11yOverlay", ip.a11yOverlay(app))
        json.put("mascotAnimation", ip.mascotAnimation(app))
        json.put("offsetYBaseMigrated", true)
        json.put("offsetYDefaultMigrated", true)
        json.put("offsetX", ip.offsetXDp(app))
        json.put("offsetY", ip.offsetYDp(app))
        json.put("sizeLevel", ip.sizeLevel(app))
        json.put("widthAdjust", ip.widthAdjustDp(app))
        json.put("mascot", ip.mascot(app))
        json.put("customQuip", ip.customQuip(app))
        // 自定义形象图随备份走（Base64）：不带的话恢复后选了
        // 自定义却没图、形象不显示。选图时已降采样转 PNG，
        // 正常远小于上限；超上限不带，避免备份文件被撑爆。
        val image = java.io.File(app.filesDir, "island_mascot_custom.img")
        if (image.exists() && image.length() in 1..MAX_BACKUP_IMAGE_BYTES) {
            json.put(
                "customMascotImageBase64",
                android.util.Base64.encodeToString(
                    image.readBytes(), android.util.Base64.NO_WRAP,
                ),
            )
        } else if (image.exists() && image.length() > 0) {
            // 超上限带不走必须在备份里明说：导入方据此报部分
            // 恢复，不静默丢图还报 Restored。
            json.put("customMascotImageOmitted", true)
        }
        json.toString()
    }.onFailure { LogUtils.d("export island backup failed", it) }.getOrNull()

private const val MAX_BACKUP_IMAGE_BYTES = 4L * 1024 * 1024

private fun islandBooleanDefault(key: String): Boolean =
    key == "mascotAnimation" || key == "offsetYBaseMigrated"

private val islandBooleanKeys = listOf(
    "enabled",
    "chargingResident",
    "a11yOverlay",
    "mascotAnimation",
    "offsetYBaseMigrated",
    "offsetYDefaultMigrated",
)

private val islandIntKeys = listOf(
    "offsetX",
    "offsetY",
    "sizeLevel",
    "widthAdjust",
    "mascot",
)

actual fun importIslandBackup(text: String): BackupSectionResult =
    runCatching {
        val json = JSONObject(text)
        val p = app.getSharedPreferences(
            "dust_island", android.content.Context.MODE_PRIVATE,
        )
        val editor = p.edit()
        var partial = false
        // 类型安全解析：只认已知键且类型必须对，写坏类型会让
        // 设置页读偏好时崩；错类型/未知键丢弃并报部分恢复。
        // 数值夹到界面能产生的范围。
        islandBooleanKeys.forEach { key ->
            if (!json.has(key) || json.isNull(key)) {
                // 缺席=源机默认值，恢复默认值不保留现状。
                editor.putBoolean(key, islandBooleanDefault(key))
                return@forEach
            }
            val value = json.opt(key)
            if (value is Boolean) editor.putBoolean(key, value)
            else { partial = true; editor.putBoolean(key, islandBooleanDefault(key)) }
        }
        islandIntKeys.forEach { key ->
            if (!json.has(key) || json.isNull(key)) {
                editor.putInt(key, 0)
                return@forEach
            }
            val value = (json.opt(key) as? Number)?.toInt()
            if (value == null) {
                partial = true
                editor.putInt(key, 0)
                return@forEach
            }
            val clamped = when (key) {
                "offsetX" ->
                    com.dustan.skipread.island.IslandLogic
                        .clampOffsetX(value)
                "offsetY" ->
                    com.dustan.skipread.island.IslandLogic
                        .clampOffsetY(value)
                "widthAdjust" ->
                    com.dustan.skipread.island.IslandLogic
                        .clampWidthAdjust(value)
                "sizeLevel" -> value.coerceIn(0, 2)
                "mascot" ->
                    com.dustan.skipread.island.IslandLogic
                        .clampMascot(value)
                else -> value
            }
            if (clamped != value) partial = true
            editor.putInt(key, clamped)
        }
        if (json.has("customQuip") && !json.isNull("customQuip")) {
            val quip = json.opt("customQuip") as? String
            if (quip != null) editor.putString("customQuip", quip.take(20))
            else { partial = true; editor.putString("customQuip", "") }
        } else {
            editor.putString("customQuip", "")
        }
        val knownKeys = islandBooleanKeys.toSet() + islandIntKeys +
            setOf(
                "customQuip", "customMascotImageBase64",
                "customMascotImageOmitted",
            )
        json.keys().forEach { key ->
            if (key !in knownKeys) partial = true
        }
        // 自定义图：解码校验是真图才落盘，坏数据不覆盖现有图。
        if (json.has("customMascotImageBase64") &&
            !json.isNull("customMascotImageBase64")
        ) {
            val encoded = json.opt("customMascotImageBase64") as? String
            // Base64 长度先卡上限再解码，超大串不整串解进内存。
            val bytes = encoded
                ?.takeIf { it.length <= MAX_BACKUP_IMAGE_BYTES * 4 / 3 + 4 }
                ?.let {
                runCatching {
                    android.util.Base64.decode(
                        it, android.util.Base64.NO_WRAP,
                    )
                }.getOrNull()
            }
            val bounds = android.graphics.BitmapFactory.Options()
                .apply { inJustDecodeBounds = true }
            if (bytes != null && bytes.size <= MAX_BACKUP_IMAGE_BYTES) {
                android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size, bounds,
                )
            }
            if (bytes != null && bounds.outWidth > 0 &&
                bounds.outHeight > 0
            ) {
                val target = java.io.File(
                    app.filesDir, "island_mascot_custom.img",
                )
                val temp = java.io.File.createTempFile(
                    "island_mascot_custom-", ".tmp", app.filesDir,
                )
                temp.writeBytes(bytes)
                if (!temp.renameTo(target)) {
                    temp.delete()
                    partial = true
                }
            } else {
                partial = true
            }
        } else if (json.opt("customMascotImageOmitted") == true) {
            // 源机有图但超上限没带走：报部分恢复，本机旧图
            // 不动（删了更没图），用户知道要重新选图。
            partial = true
        } else {
            // 源机没自定义图：删掉本机旧图，恢复后不残留。
            runCatching {
                java.io.File(app.filesDir, "island_mascot_custom.img").delete()
            }
        }
        editor.apply()
        // 导入后按新设置对账：关岛必须拆窗（只 ensureStarted
        // 关岛时直接返回、旧窗还留着），开岛立即对账常驻，
        // 形象按新设置/新图重画。
        IslandController.onEnabledChanged(app)
        // 充电常驻导入关：正插电也要立刻收起，不能等拔电。
        IslandController.onChargingResidentChanged(app)
        IslandController.onMascotSettingsChanged(app)
        if (partial) BackupSectionResult.Partial else BackupSectionResult.Restored
    }.onFailure { LogUtils.d("import island backup failed, skipped", it) }
        .getOrElse { BackupSectionResult.Failed }
