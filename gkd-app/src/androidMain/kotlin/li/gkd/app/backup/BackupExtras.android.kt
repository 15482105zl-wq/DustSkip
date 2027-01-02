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

// Export failures throw: BackupManager names the failed section
// instead of silently omitting it from a "successful" backup.
actual fun backupExtrasExistOnPlatform(): Boolean = true

actual fun exportSpeakBackup(): String? = Prefs.exportBackupJson(app)

actual suspend fun importSpeakBackup(text: String): BackupSectionResult {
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
        // The setters above use apply(); a commit on the same
        // preferences file waits for the queued writes, so success
        // is only reported once the restore is on disk and
        // survives the process being killed right after.
        if (!Prefs.prefs(app).edit().commit()) {
            LogUtils.d("speak backup restore did not persist")
            return@runCatching BackupSectionResult.Failed
        }
        if (sanitized.second) BackupSectionResult.Partial
        else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import speak backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }
}

/**
 * Clamps numeric reading settings to the ranges the UI can produce,
 * resets missing or wrongly typed values to fresh-install defaults,
 * and flags unknown keys, before anything reaches storage.
 * Returns the cleaned JSON plus whether anything had to be corrected,
 * or null when the section is not a readable object at all or its
 * format version is newer than this build understands.
 */
private fun sanitizeSpeakBackup(text: String): Pair<String, Boolean>? {
    val json = try {
        JSONObject(text)
    } catch (e: Exception) {
        return null
    }
    var corrected = false
    // Version gate: a newer section format must fail loudly
    // instead of half-applying; a missing version is read as the
    // current format and reported as partial.
    if (json.has("version") && !json.isNull("version")) {
        val version = (json.opt("version") as? Number)?.toInt()
        if (version == null || version < 1 || version > 1) return null
    } else {
        corrected = true
    }
    // Restore is not a merge: a missing or wrongly typed key goes
    // back to the same default a fresh install has, never keeps
    // the current value behind a plain success.
    fun bool(key: String, default: Boolean) {
        val value = if (json.has(key) && !json.isNull(key)) {
            json.opt(key) as? Boolean
        } else {
            null
        }
        if (value == null) {
            json.put(key, default)
            corrected = true
        }
    }
    fun clamp(key: String, range: IntRange, default: Int) {
        val value = if (json.has(key) && !json.isNull(key)) {
            (json.opt(key) as? Number)?.toInt()
        } else {
            null
        }
        if (value == null) {
            json.put(key, default)
            corrected = true
            return
        }
        val clamped = value.coerceIn(range)
        if (clamped != value) {
            json.put(key, clamped)
            corrected = true
        }
    }
    bool("masterEnabled", true)
    bool("volumeStop", true)
    bool("shakeStop", true)
    bool("notificationSwitch", false)
    bool("screenOnSpeak", true)
    bool("silentNoSpeak", true)
    bool("dndNoSpeak", true)
    bool("silentChannelNoSpeak", false)
    bool("quietEnabled", false)
    bool("dedupe", true)
    bool("skipGroupSummary", false)
    bool("duckMusic", true)
    clamp("readMode", 0..1, 0)
    // 0 means no length limit; the UI offers up to 200 otherwise.
    clamp("maxLength", 0..200, 60)
    clamp("quietStart", 0..1439, 23 * 60)
    clamp("quietEnd", 0..1439, 7 * 60)
    clamp("shakeLevel", 0..2, 1)
    clamp("shakeSensitivity", 0..100, 80)
    if (json.opt("ignoreWords") !is String) {
        json.put("ignoreWords", "")
        corrected = true
    }
    val selectedApps = json.optJSONArray("selectedApps")
    if (selectedApps == null) {
        json.put("selectedApps", org.json.JSONArray())
        corrected = true
    } else {
        // Non-string entries would be coerced into package names
        // that were never selected; drop and report them.
        val cleaned = org.json.JSONArray()
        for (i in 0 until selectedApps.length()) {
            val entry = selectedApps.opt(i)
            if (entry is String && entry.isNotBlank()) {
                cleaned.put(entry)
            } else {
                corrected = true
            }
        }
        json.put("selectedApps", cleaned)
    }
    val knownKeys = setOf(
        "version", "masterEnabled", "volumeStop", "shakeStop",
        "notificationSwitch", "selectedApps", "readMode",
        "maxLength", "ignoreWords", "screenOnSpeak",
        "silentNoSpeak", "dndNoSpeak", "silentChannelNoSpeak",
        "quietEnabled",
        "quietStart", "quietEnd", "dedupe", "skipGroupSummary",
        "duckMusic", "shakeLevel", "shakeSensitivity",
    )
    json.keys().forEach { key ->
        if (key !in knownKeys) corrected = true
    }
    return json.toString() to corrected
}

actual fun exportCallDndBackup(): String? =
    run {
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
    }

actual suspend fun importCallDndBackup(text: String): BackupSectionResult =
    runCatching {
        val json = JSONObject(text)
        var partial = false
        // Version gate, same as the other sections: newer format
        // fails loudly, missing version restores as partial.
        if (json.has("version") && !json.isNull("version")) {
            val version = (json.opt("version") as? Number)?.toInt()
            if (version == null || version < 1 || version > 1) {
                return@runCatching BackupSectionResult.Failed
            }
        } else {
            partial = true
        }
        val knownKeys = setOf(
            "version", "simSelection", "autoOff", "firstConfirmSeen",
        )
        json.keys().forEach { key ->
            if (key !in knownKeys) partial = true
        }
        val snapshot = CallDndController.snapshot.value
        // While call do-not-disturb is on (or waiting to restore), the
        // SIM selection is locked to the slots recorded at turn-on and
        // changing auto-off would restart the full duration from now.
        // Hold both back and report partial instead of silently
        // dropping the selection or extending the current session.
        val locked = snapshot.state != CallDndFeatureState.Off
        // Restore is not a merge: a missing or unrecognized value
        // goes back to the fresh-install default (both SIMs, one
        // hour), reported as partial, instead of keeping the
        // current choice behind a plain success.
        val simSelection =
            CallDndSimSelection.entries
                .firstOrNull { it.name == json.opt("simSelection") }
        if (simSelection == null) partial = true
        val restoredSimSelection = simSelection ?: CallDndSimSelection.Both
        if (restoredSimSelection != snapshot.simSelection) {
            if (locked) partial = true
            else CallDndController.setSimSelection(restoredSimSelection)
        }
        val autoOff =
            CallDndAutoOff.entries
                .firstOrNull { it.name == json.opt("autoOff") }
        if (autoOff == null) partial = true
        val restoredAutoOff = autoOff ?: CallDndAutoOff.OneHour
        if (restoredAutoOff != snapshot.autoOff) {
            if (locked) partial = true
            else CallDndController.setAutoOff(restoredAutoOff)
        }
        val firstConfirmSeen = json.opt("firstConfirmSeen") as? Boolean
        if (firstConfirmSeen == null) partial = true
        if (firstConfirmSeen == true) {
            CallDndController.markFirstConfirmSeen()
        } else if (snapshot.firstConfirmSeen) {
            // The seen flag cannot be un-seen; keeping it is a
            // partial restore, not a silent merge.
            partial = true
        }
        if (partial) BackupSectionResult.Partial else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import call dnd backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }

actual fun exportQuietBackup(): String? =
    QuietBackup.encode(CarrierQuietController.backupState())

actual suspend fun importQuietBackup(text: String): BackupSectionResult {
    val decoded = QuietBackup.decode(text) ?: run {
        LogUtils.d("carrier quiet backup section unreadable, skipped")
        return BackupSectionResult.Failed
    }
    return runCatching {
        // Wait for the restore to land before reporting: the
        // fire-and-forget form could lose the switch if the
        // process is killed right after the success message.
        val completed =
            CarrierQuietController.restoreBackupStateAndAwait(decoded.state)
        if (decoded.corrected || !completed) BackupSectionResult.Partial
        else BackupSectionResult.Restored
    }.onFailure {
        LogUtils.d("import carrier quiet backup failed, skipped", it)
    }.getOrElse { BackupSectionResult.Failed }
}

actual fun exportIslandBackup(): String? =
    run {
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
    }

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

actual suspend fun importIslandBackup(text: String): BackupSectionResult =
    runCatching {
        val json = JSONObject(text)
        val p = app.getSharedPreferences(
            "dust_island", android.content.Context.MODE_PRIVATE,
        )
        val editor = p.edit()
        var partial = false
        var restoredMascot = 0
        // 类型安全解析：只认已知键且类型必须对，写坏类型会让
        // 设置页读偏好时崩；错类型/未知键丢弃并报部分恢复。
        // 数值夹到界面能产生的范围。
        islandBooleanKeys.forEach { key ->
            if (!json.has(key) || json.isNull(key)) {
                // 缺席=源机默认值，恢复默认值不保留现状；
                // 导出恒写全键，缺键是旧备份，报部分恢复。
                partial = true
                editor.putBoolean(key, islandBooleanDefault(key))
                return@forEach
            }
            val value = json.opt(key)
            if (value is Boolean) editor.putBoolean(key, value)
            else { partial = true; editor.putBoolean(key, islandBooleanDefault(key)) }
        }
        islandIntKeys.forEach { key ->
            if (!json.has(key) || json.isNull(key)) {
                partial = true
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
            if (key == "mascot") restoredMascot = clamped
            editor.putInt(key, clamped)
        }
        if (json.has("customQuip") && !json.isNull("customQuip")) {
            val quip = json.opt("customQuip") as? String
            if (quip != null) editor.putString("customQuip", quip.take(20))
            else { partial = true; editor.putString("customQuip", "") }
        } else {
            partial = true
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
        // 先 commit 落盘再报结果：apply 异步写，报完成功就杀
        // 进程会丢恢复。commit 失败整段报失败，不动自定义图。
        if (!editor.commit()) {
            LogUtils.d("island backup restore did not persist")
            return@runCatching BackupSectionResult.Failed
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
            // 但形象选的是自定义却没图，恢复后没形象可显示，
            // 报部分恢复让用户重新选图。
            if (restoredMascot ==
                com.dustan.skipread.island.IslandLogic.MASCOT_CUSTOM
            ) {
                partial = true
            }
            val stale = java.io.File(
                app.filesDir, "island_mascot_custom.img",
            )
            if (stale.exists() && !stale.delete()) partial = true
        }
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
