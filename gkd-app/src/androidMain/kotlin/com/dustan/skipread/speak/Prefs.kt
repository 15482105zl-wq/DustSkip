package com.dustan.skipread.speak

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * All DustSkip settings, stored in SharedPreferences so the notification
 * listener service can read them synchronously the moment a notification
 * arrives, including right after a reboot.
 */
object Prefs {
    private const val NAME = "dustskip_speak"

    // Guards read-modify-write of history and dedupe records, which
    // can be touched from the listener thread and the TTS callbacks.
    private val lock = Any()

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // Home
    fun masterEnabled(context: Context): Boolean =
        prefs(context).getBoolean("master_enabled", true)

    fun setMasterEnabled(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("master_enabled", value).apply()

    fun volumeStop(context: Context): Boolean =
        prefs(context).getBoolean("volume_stop", true)

    fun setVolumeStop(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("volume_stop", value).apply()

    fun shakeStop(context: Context): Boolean =
        prefs(context).getBoolean("shake_stop", true)

    fun setShakeStop(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("shake_stop", value).apply()

    /** 后台隐藏：多任务列表里不显示，默认关。 */
    fun hideFromRecents(context: Context): Boolean =
        prefs(context).getBoolean("hide_from_recents", false)

    fun setHideFromRecents(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("hide_from_recents", value).apply()

    /** 通知栏开关：下拉通知栏里常驻一条，可暂停/继续，默认关。 */
    fun notificationSwitch(context: Context): Boolean =
        prefs(context).getBoolean("notification_switch", false)

    fun setNotificationSwitch(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("notification_switch", value).apply()

    /** Appearance: 0 = follow system (default), 1 = light, 2 = dark.
     *  Existing installs have no key, so they follow the system. */
    fun themeMode(context: Context): Int =
        prefs(context).getInt("theme_mode", 0).coerceIn(0, 2)

    fun setThemeMode(context: Context, value: Int) =
        prefs(context).edit().putInt("theme_mode", value.coerceIn(0, 2)).apply()

    // Selected apps (default: none selected)
    fun selectedApps(context: Context): Set<String> =
        prefs(context).getStringSet("selected_apps", emptySet()) ?: emptySet()

    fun setAppSelected(context: Context, packageName: String, selected: Boolean) {
        // Read-modify-write under the same lock as history/dedupe,
        // so quick successive toggles cannot lose each other.
        synchronized(lock) {
            val current = selectedApps(context).toMutableSet()
            if (selected) current += packageName else current -= packageName
            prefs(context).edit().putStringSet("selected_apps", current).apply()
        }
    }

    fun setSelectedApps(context: Context, packages: Set<String>) {
        prefs(context).edit().putStringSet("selected_apps", packages).apply()
    }

    // Step-1 guide flow persisted, so returning from the app-info
    // page still earns its tick even if the process was killed
    // while the user was in system settings.
    fun awaitingStep1Since(context: Context): Long =
        prefs(context).getLong("awaiting_step1_since", 0L)

    fun setAwaitingStep1Since(context: Context, value: Long) =
        prefs(context).edit().putLong("awaiting_step1_since", value).apply()

    // Permission celebration: last known notification-access state, so
    // an off -> on flip is noticed even if the process was killed
    // while the user was in system settings. Null until first run.
    fun lastKnownPermission(context: Context): Boolean? =
        if (prefs(context).contains("last_known_permission"))
            prefs(context).getBoolean("last_known_permission", false)
        else null

    fun setLastKnownPermission(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("last_known_permission", value).apply()

    // The "全部完成" card is shown once ever, not on every selection.
    fun allDoneCelebrated(context: Context): Boolean =
        prefs(context).getBoolean("all_done_celebrated", false)

    fun setAllDoneCelebrated(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("all_done_celebrated", value).apply()

    // Keep-alive guide auto-pop: queued when the permission guide is
    // first completed, shown once when the all-done card closes, then
    // marked shown forever. Existing users who finished setup before
    // this existed have neither flag, so nothing auto-pops for them.
    fun keepAliveAutoShown(context: Context): Boolean =
        prefs(context).getBoolean("keepalive_auto_shown", false)

    fun setKeepAliveAutoShown(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("keepalive_auto_shown", value).apply()

    fun keepAliveAutoPending(context: Context): Boolean =
        prefs(context).getBoolean("keepalive_auto_pending", false)

    fun setKeepAliveAutoPending(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("keepalive_auto_pending", value).apply()

    // In-app update: automatic check at most once a day, "稍后提示"
    // snoozes the prompt for a day, "不再提示" skips that one version
    // only (the next newer version prompts again).
    fun lastUpdateCheckAt(context: Context): Long =
        prefs(context).getLong("last_update_check_at", 0L)

    fun setLastUpdateCheckAt(context: Context, value: Long) =
        prefs(context).edit().putLong("last_update_check_at", value).apply()

    fun updateSnoozeUntil(context: Context): Long =
        prefs(context).getLong("update_snooze_until", 0L)

    fun setUpdateSnoozeUntil(context: Context, value: Long) =
        prefs(context).edit().putLong("update_snooze_until", value).apply()

    fun updateSkipVersion(context: Context): String =
        prefs(context).getString("update_skip_version", "") ?: ""

    fun setUpdateSkipVersion(context: Context, value: String) =
        prefs(context).edit().putString("update_skip_version", value).apply()

    // What to speak
    /** 0 = full content, 1 = only who sent it */
    fun readMode(context: Context): Int = prefs(context).getInt("read_mode", 0)
    fun setReadMode(context: Context, value: Int) =
        prefs(context).edit().putInt("read_mode", value).apply()

    /** 0 = no limit */
    fun maxLength(context: Context): Int = prefs(context).getInt("max_length", 60)
    fun setMaxLength(context: Context, value: Int) =
        prefs(context).edit().putInt("max_length", value).apply()

    fun ignoreWords(context: Context): String =
        prefs(context).getString("ignore_words", "") ?: ""

    fun setIgnoreWords(context: Context, value: String) =
        prefs(context).edit().putString("ignore_words", value).apply()

    // When to speak
    fun screenOnSpeak(context: Context): Boolean =
        prefs(context).getBoolean("screen_on_speak", true)

    fun setScreenOnSpeak(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("screen_on_speak", value).apply()

    fun silentNoSpeak(context: Context): Boolean =
        prefs(context).getBoolean("silent_no_speak", true)

    fun setSilentNoSpeak(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("silent_no_speak", value).apply()

    /** 勿扰时不念, on by default. Off: DND no longer blocks speech. */
    fun dndNoSpeak(context: Context): Boolean =
        prefs(context).getBoolean("dnd_no_speak", true)

    fun setDndNoSpeak(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("dnd_no_speak", value).apply()

    fun quietEnabled(context: Context): Boolean =
        prefs(context).getBoolean("quiet_enabled", false)

    fun setQuietEnabled(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("quiet_enabled", value).apply()

    /** Minutes from midnight. Default 23:00 to 07:00, feature off by default. */
    fun quietStart(context: Context): Int = prefs(context).getInt("quiet_start", 23 * 60)
    fun setQuietStart(context: Context, value: Int) =
        prefs(context).edit().putInt("quiet_start", value).apply()

    fun quietEnd(context: Context): Int = prefs(context).getInt("quiet_end", 7 * 60)
    fun setQuietEnd(context: Context, value: Int) =
        prefs(context).edit().putInt("quiet_end", value).apply()

    // Less disturbance
    fun dedupe(context: Context): Boolean =
        prefs(context).getBoolean("dedupe", true)

    fun setDedupe(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("dedupe", value).apply()

    fun skipGroupSummary(context: Context): Boolean =
        prefs(context).getBoolean("skip_group_summary", false)

    fun setSkipGroupSummary(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("skip_group_summary", value).apply()

    // Sound
    fun duckMusic(context: Context): Boolean =
        prefs(context).getBoolean("duck_music", true)

    fun setDuckMusic(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("duck_music", value).apply()

    /** 0 = low, 1 = medium, 2 = high */
    fun shakeLevel(context: Context): Int = prefs(context).getInt("shake_level", 1)
    fun setShakeLevel(context: Context, value: Int) =
        prefs(context).edit().putInt("shake_level", value).apply()

    /** Shake sensitivity 0..100, default 80 (threshold 20). */
    fun shakeSensitivity(context: Context): Int =
        prefs(context).getInt("shake_sensitivity", 80).coerceIn(0, 100)

    fun setShakeSensitivity(context: Context, value: Int) =
        prefs(context).edit().putInt("shake_sensitivity", value.coerceIn(0, 100)).apply()

    /**
     * Backup export: reading settings and checked apps only.
     * History, spoken records and guide/update flags are not backed up.
     */
    fun exportBackupJson(context: Context): String =
        JSONObject()
            .put("version", 1)
            .put("masterEnabled", masterEnabled(context))
            .put("volumeStop", volumeStop(context))
            .put("shakeStop", shakeStop(context))
            .put("notificationSwitch", notificationSwitch(context))
            .put("selectedApps", JSONArray(selectedApps(context).sorted()))
            .put("readMode", readMode(context))
            .put("maxLength", maxLength(context))
            .put("ignoreWords", ignoreWords(context))
            .put("screenOnSpeak", screenOnSpeak(context))
            .put("silentNoSpeak", silentNoSpeak(context))
            .put("dndNoSpeak", dndNoSpeak(context))
            .put("quietEnabled", quietEnabled(context))
            .put("quietStart", quietStart(context))
            .put("quietEnd", quietEnd(context))
            .put("dedupe", dedupe(context))
            .put("skipGroupSummary", skipGroupSummary(context))
            .put("duckMusic", duckMusic(context))
            .put("shakeLevel", shakeLevel(context))
            .put("shakeSensitivity", shakeSensitivity(context))
            .toString()

    /**
     * Backup import through this storage interface only. Missing keys
     * keep their current values; unknown keys are ignored. Returns
     * false when the text is not a readable backup object.
     */
    fun importBackupJson(context: Context, text: String): Boolean {
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            return false
        }
        fun bool(key: String, setter: (Context, Boolean) -> Unit) {
            if (json.has(key) && !json.isNull(key)) {
                runCatching { setter(context, json.getBoolean(key)) }
            }
        }
        fun int(key: String, setter: (Context, Int) -> Unit) {
            if (json.has(key) && !json.isNull(key)) {
                runCatching { setter(context, json.getInt(key)) }
            }
        }
        bool("masterEnabled", ::setMasterEnabled)
        bool("volumeStop", ::setVolumeStop)
        bool("shakeStop", ::setShakeStop)
        bool("notificationSwitch", ::setNotificationSwitch)
        json.optJSONArray("selectedApps")?.let { array ->
            val packages = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                val pkg = array.optString(i)
                if (pkg.isNotBlank()) packages += pkg
            }
            setSelectedApps(context, packages)
        }
        int("readMode", ::setReadMode)
        int("maxLength", ::setMaxLength)
        if (json.has("ignoreWords") && !json.isNull("ignoreWords")) {
            runCatching { setIgnoreWords(context, json.getString("ignoreWords")) }
        }
        bool("screenOnSpeak", ::setScreenOnSpeak)
        bool("silentNoSpeak", ::setSilentNoSpeak)
        bool("dndNoSpeak", ::setDndNoSpeak)
        bool("quietEnabled", ::setQuietEnabled)
        int("quietStart", ::setQuietStart)
        int("quietEnd", ::setQuietEnd)
        bool("dedupe", ::setDedupe)
        bool("skipGroupSummary", ::setSkipGroupSummary)
        bool("duckMusic", ::setDuckMusic)
        int("shakeLevel", ::setShakeLevel)
        int("shakeSensitivity", ::setShakeSensitivity)
        return true
    }

    // Repeat tracking: the most recent spoken notifications (hash +
    // when), newest first, so A-B-A inside the window is still a
    // repeat. Only notifications that really finished speaking are
    // recorded; stopped or failed ones never block a retry.
    private const val SPOKEN_MAX = 20

    fun spokenRecords(context: Context): List<Pair<Int, Long>> {
        val raw = prefs(context).getString("spoken_records", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split(',').mapNotNull { part ->
            val bits = part.split(':')
            if (bits.size != 2) null
            else {
                val hash = bits[0].toIntOrNull()
                val at = bits[1].toLongOrNull()
                if (hash == null || at == null) null else hash to at
            }
        }
    }

    fun recordSpoken(context: Context, hash: Int, atMillis: Long) {
        synchronized(lock) {
            // Same 24-hour retention as the history: repeat-tracking
            // records older than that are deleted from storage too.
            val records = Logic.pruneRecentRecords(
                listOf(hash to atMillis) + spokenRecords(context),
                atMillis, SPOKEN_MAX
            ) { it.second }
            prefs(context).edit()
                .putString(
                    "spoken_records",
                    records.joinToString(",") { "${it.first}:${it.second}" }
                )
                .apply()
        }
    }

    // Recent notifications history (local only, newest first, capped).
    data class HistoryEntry(
        val atMillis: Long,
        val appLabel: String,
        val title: String,
        val body: String,
        val result: String,
        val id: String = ""
    )

    private const val HISTORY_KEY = "history"
    private const val FIELD = "\u0001"
    private const val RECORD = "\u0002"

    private fun clean(value: String): String =
        value.replace(FIELD, " ").replace(RECORD, " ").replace("\n", " ").trim()

    private fun encodeHistory(entries: List<HistoryEntry>): String =
        entries.joinToString(RECORD) { entry ->
            listOf(
                entry.atMillis.toString(),
                clean(entry.appLabel),
                clean(entry.title).take(80),
                clean(entry.body).take(120),
                clean(entry.result),
                entry.id
            ).joinToString(FIELD)
        }

    /**
     * Really delete records older than 24 hours from storage: the
     * recent-notifications history and the repeat-tracking records.
     * Called when the app opens, when the history page opens and
     * when a new notification arrives. Writes only when something
     * actually expired.
     */
    fun pruneOldRecords(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val entries = history(context)
            val keptEntries = Logic.pruneRecentRecords(
                entries, nowMillis, Logic.HISTORY_MAX_ENTRIES
            ) { it.atMillis }
            val spoken = spokenRecords(context)
            val keptSpoken = Logic.pruneRecentRecords(
                spoken, nowMillis, SPOKEN_MAX
            ) { it.second }
            if (keptEntries.size == entries.size &&
                keptSpoken.size == spoken.size
            ) {
                return
            }
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(keptEntries))
                .putString(
                    "spoken_records",
                    keptSpoken.joinToString(",") { "${it.first}:${it.second}" }
                )
                .apply()
        }
    }

    /** Clear every history record from storage (the 清空 button). */
    fun clearHistory(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove(HISTORY_KEY).apply()
        }
    }

    /** Delete one history record, matched by id (older records by time). */
    fun deleteHistoryEntry(context: Context, entry: HistoryEntry) {
        synchronized(lock) {
            val kept = history(context).filterNot {
                if (entry.id.isNotEmpty()) it.id == entry.id
                else it.atMillis == entry.atMillis &&
                    it.appLabel == entry.appLabel && it.title == entry.title
            }
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(kept))
                .apply()
        }
    }

    /** Adds an entry and returns its id, so the real outcome can be
     *  written back once speaking finishes, stops or fails. Entries
     *  older than 24 hours are deleted at the same time. */
    fun addHistory(context: Context, entry: HistoryEntry): String {
        val id = entry.id.ifEmpty {
            "${entry.atMillis}-${System.nanoTime()}"
        }
        synchronized(lock) {
            val entries = Logic.pruneRecentRecords(
                listOf(entry.copy(id = id)) + history(context),
                entry.atMillis, Logic.HISTORY_MAX_ENTRIES
            ) { it.atMillis }
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(entries))
                .apply()
        }
        return id
    }

    fun updateHistoryResult(context: Context, id: String, result: String) {
        if (id.isEmpty()) return
        synchronized(lock) {
            val entries = history(context).map {
                if (it.id == id) it.copy(result = result) else it
            }
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(entries)).apply()
        }
    }

    fun history(context: Context): List<HistoryEntry> {
        val raw = prefs(context).getString(HISTORY_KEY, "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split(RECORD).mapNotNull { line ->
            val parts = line.split(FIELD)
            if (parts.size < 5) null else HistoryEntry(
                atMillis = parts[0].toLongOrNull() ?: 0L,
                appLabel = parts[1],
                title = parts[2],
                body = parts[3],
                result = parts[4],
                id = parts.getOrElse(5) { "" }
            )
        }
    }
}
