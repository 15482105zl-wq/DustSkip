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
        prefs(context).getBoolean("shake_stop", false)

    fun setShakeStop(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("shake_stop", value).apply()

    /** 通知栏开关：下拉通知栏里常驻一条，可暂停/继续，默认关。 */
    fun notificationSwitch(context: Context): Boolean =
        prefs(context).getBoolean("notification_switch", false)

    fun setNotificationSwitch(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("notification_switch", value).apply()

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
        synchronized(lock) {
            prefs(context).edit().putStringSet("selected_apps", packages).apply()
        }
    }

    /**
     * Union into the ticked set, never replace it: the legacy
     * import must not overwrite apps the user ticked while the
     * import was still reading the old database.
     */
    fun mergeSelectedApps(context: Context, packages: Set<String>) {
        synchronized(lock) {
            val merged = selectedApps(context) + packages
            prefs(context).edit().putStringSet("selected_apps", merged).apply()
        }
    }

    /**
     * Drop ticked packages that are no longer installed (ghost
     * ticks from an uninstall or a legacy import). Returns how
     * many were removed; writes only when something changed.
     */
    fun pruneGhostSelectedApps(
        context: Context,
        isInstalled: (String) -> Boolean
    ): Int {
        synchronized(lock) {
            val current = selectedApps(context)
            val kept = current.filter(isInstalled).toSet()
            if (kept.size == current.size) return 0
            prefs(context).edit().putStringSet("selected_apps", kept).apply()
            return current.size - kept.size
        }
    }

    // Last moment the notification listener was known alive
    // (connected, or a notification arrived). On reconnect,
    // active notifications posted after this were missed while
    // disconnected and are caught up. Survives process death and
    // app updates, which is exactly when the binding dies.
    fun lastListenerAliveAt(context: Context): Long =
        prefs(context).getLong("last_listener_alive_at", 0L)

    fun setLastListenerAliveAt(context: Context, value: Long) =
        prefs(context).edit().putLong("last_listener_alive_at", value).apply()

    // Package-mismatch diagnostics are throttled per package.
    fun lastPackageDiagnosticAt(context: Context, packageName: String): Long =
        prefs(context).getLong("pkg_diag_$packageName", 0L)

    fun setLastPackageDiagnosticAt(
        context: Context,
        packageName: String,
        value: Long
    ) = prefs(context).edit().putLong("pkg_diag_$packageName", value).apply()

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
        prefs(context).edit()
            .putString("ignore_words", value.take(2000)).apply()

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

    /** 静音通知不念, off by default. On: a notification on a
     *  silent channel is not read (SMS exempt). */
    fun silentChannelNoSpeak(context: Context): Boolean =
        prefs(context).getBoolean("silent_channel_no_speak", false)

    fun setSilentChannelNoSpeak(context: Context, value: Boolean) =
        prefs(context).edit()
            .putBoolean("silent_channel_no_speak", value).apply()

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
            .put("silentChannelNoSpeak", silentChannelNoSpeak(context))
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
        bool("silentChannelNoSpeak", ::setSilentChannelNoSpeak)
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

    // Persistent SMS identity registry (see Logic): identity
    // hash + spoken/island flags + commit time, so a late
    // dual-package copy or an unchanged repost is recognised
    // as the same text long after the repeat window, across
    // process restarts. Speaking and island commit separately.
    // Identity records live in their own preferences file
    // so marking one can commit() synchronously — a process
    // kill right after speaking/showing must not lose the
    // record and re-read/re-pop the same text — without
    // flushing the whole settings file on that path.
    private fun smsIdentityPrefs(
        context: Context,
    ): SharedPreferences = context.applicationContext
        .getSharedPreferences(
            "dustskip_sms_identity", Context.MODE_PRIVATE,
        )

    /**
     * Identity records whose commit() failed, kept in
     * memory for this process: dedupe keeps working for
     * the session instead of the failed write being
     * silently dropped and the same text re-read/re-popped
     * minutes later. A restart may still lose them; the
     * next successful mark rewrites the whole table.
     */
    @Volatile
    private var smsIdentityMemoryFallback:
        List<Triple<Int, Int, Long>> = emptyList()

    fun smsIdentityRecords(
        context: Context,
    ): List<Triple<Int, Int, Long>> {
        val stored = smsIdentityStoredRecords(context)
        val fallback = smsIdentityMemoryFallback
        if (fallback.isEmpty()) return stored
        var merged = stored
        for ((hash, flags, at) in fallback) {
            merged = Logic.mergeSmsIdentity(
                merged, hash, flags, at,
            )
        }
        return merged
    }

    private fun smsIdentityStoredRecords(
        context: Context,
    ): List<Triple<Int, Int, Long>> {
        // Records written before the isolated file existed
        // still count until the first new mark migrates them.
        val raw = smsIdentityPrefs(context)
            .getString("sms_identity_records", "")
            ?.takeIf { it.isNotEmpty() }
            ?: prefs(context)
                .getString("sms_identity_records", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split(',').mapNotNull { part ->
            val bits = part.split(':')
            if (bits.size != 3) {
                null
            } else {
                val hash = bits[0].toIntOrNull()
                val flags = bits[1].toIntOrNull()
                val at = bits[2].toLongOrNull()
                if (hash == null || flags == null || at == null) {
                    null
                } else {
                    Triple(hash, flags, at)
                }
            }
        }
    }

    fun markSmsIdentity(
        context: Context, identityHash: Int, flag: Int,
        atMillis: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        val records = Logic.mergeSmsIdentity(
            smsIdentityRecords(context), identityHash, flag,
            atMillis,
        )
        val committed = smsIdentityPrefs(context).edit()
            .putString(
                "sms_identity_records",
                records.joinToString(",") {
                    "${it.first}:${it.second}:${it.third}"
                },
            )
            .commit()
        if (committed) {
            smsIdentityMemoryFallback = emptyList()
            // Migrated: the legacy copy in the settings file
            // must not resurrect if the isolated file clears.
            prefs(context).edit()
                .remove("sms_identity_records").apply()
        } else {
            // Commit failed: keep the merged table in
            // memory so this process still dedupes.
            smsIdentityMemoryFallback = records
        }
        committed
    }

    fun smsIdentityHas(
        context: Context, identityHash: Int, flag: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = Logic.smsIdentityHas(
        smsIdentityRecords(context), identityHash, flag, nowMs,
    )

    // Recent notifications history (local only, newest first, capped).
    data class HistoryEntry(
        val atMillis: Long,
        val appLabel: String,
        val title: String,
        val body: String,
        val result: String,
        val id: String = "",
        /** 发通知的包名（诊断条目用它一键勾选）；旧记录为空。 */
        val packageName: String = ""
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
                entry.id,
                clean(entry.packageName)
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

    /**
     * Clear every history record from storage (the 清空 button),
     * and the repeat-tracking records with it: after clearing, an
     * identical notification must not still be swallowed as a
     * "repeat" of something the user just erased.
     */
    fun clearHistory(context: Context) {
        synchronized(lock) {
            prefs(context).edit()
                .remove(HISTORY_KEY)
                .remove("spoken_records")
                // 短信身份登记也清：清了历史还被同一条短信
                // 身份吞掉，用户无从理解。已处理登记不清，
                // 免得旧通知被对账当漏收重念。
                .remove("sms_identity_records")
                .apply()
            smsIdentityPrefs(context).edit()
                .remove("sms_identity_records")
                .apply()
            smsIdentityMemoryFallback = emptyList()
        }
    }

    /**
     * Delete exactly one history record, matched by id (older
     * records by time/label/title). Two entries in the same
     * millisecond are distinct records; deleting one must not
     * take the other with it.
     */
    fun deleteHistoryEntry(context: Context, entry: HistoryEntry) {
        synchronized(lock) {
            val entries = history(context).toMutableList()
            val index = entries.indexOfFirst {
                if (entry.id.isNotEmpty()) it.id == entry.id
                else it.atMillis == entry.atMillis &&
                    it.appLabel == entry.appLabel && it.title == entry.title
            }
            if (index >= 0) entries.removeAt(index)
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(entries))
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
            // Retention/cap judged against now, not the entry's
            // own time: a catch-up entry stamped with its old post
            // time must not keep >24h records alive, sort itself
            // to the front, or evict newer records at the cap
            // (pruneRecentRecords sorts newest first).
            val entries = Logic.pruneRecentRecords(
                listOf(entry.copy(id = id)) + history(context),
                maxOf(System.currentTimeMillis(), entry.atMillis),
                Logic.HISTORY_MAX_ENTRIES
            ) { it.atMillis }
            prefs(context).edit()
                .putString(HISTORY_KEY, encodeHistory(entries))
                .apply()
        }
        return id
    }

    /** 原地更新一条历史结果；返回是否真找到那条。
     *  长抑制条目的历史可能已被 24 小时修剪清掉，
     *  找不到时调用方补一条新历史，不让真念成的
     *  条目在历史里消失。 */
    fun updateHistoryResult(
        context: Context, id: String, result: String,
    ): Boolean {
        if (id.isEmpty()) return false
        synchronized(lock) {
            var found = false
            val entries = history(context).map {
                if (it.id == id) {
                    found = true
                    it.copy(result = result)
                } else {
                    it
                }
            }
            if (found) {
                prefs(context).edit()
                    .putString(HISTORY_KEY, encodeHistory(entries))
                    .apply()
            }
            return found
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
                id = parts.getOrElse(5) { "" },
                packageName = parts.getOrElse(6) { "" }
            )
        }
    }

    // 发过通知的包（只记包名和时刻，不存未勾选应用的内容）：
    // 系统组件无桌面入口也要能在“念哪些应用”里勾到。
    fun recordSeenNotificationPackage(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val kept = seenNotificationPackages(context)
                .filter { it != packageName }
                .takeLast(99)
            prefs(context).edit().putString(
                "seen_notification_packages",
                (kept + packageName).joinToString(","),
            ).putLong("seen_notification_packages_at", now).apply()
        }
    }

    fun seenNotificationPackages(context: Context): List<String> =
        (prefs(context).getString("seen_notification_packages", "") ?: "")
            .split(',').filter { it.isNotBlank() }

    // InboxStyle 已念行哈希（按通知 key，只存哈希不存原文）：
    // 多行通知更新时旧行不重复念。key 与每 key 行数都封顶。
    fun inboxSeenLineCounts(
        context: Context,
        notificationKey: String,
        postTimeMs: Long = 0L,
    ): Map<Int, Int> {
        val raw = prefs(context).getString("inbox_seen_lines", "") ?: ""
        for (line in raw.split(RECORD)) {
            val parts = line.split(FIELD)
            // 新格式 key/发布时间/哈希:次数；旧格式 key/哈希。
            val countsPart = when {
                parts.size == 3 && parts[0] == notificationKey -> {
                    val storedPost = parts[1].toLongOrNull() ?: 0L
                    // 断开期间移除又同 key 新帖（发布时间更新）：
                    // 已念行作废，相同内容照常念。
                    if (postTimeMs > storedPost && storedPost > 0L) {
                        return emptyMap()
                    }
                    parts[2]
                }
                // 旧格式无发布时间：连接时已迁移活跃条目，
                // 还剩的旧格式年龄不明，不认它，免得同 key
                // 新帖相同内容被旧记录吞掉一帖。
                parts.size == 2 && parts[0] == notificationKey -> null
                else -> null
            }
            if (countsPart != null) {
                return countsPart.split(',').mapNotNull { item ->
                    val kv = item.split(':')
                    val hash = kv.getOrNull(0)?.toIntOrNull()
                        ?: return@mapNotNull null
                    hash to (kv.getOrNull(1)?.toIntOrNull() ?: 1)
                }.toMap()
            }
        }
        return emptyMap()
    }

    fun commitInboxSeenLines(
        context: Context,
        notificationKey: String,
        counts: Map<Int, Int>,
        postTimeMs: Long = 0L,
    ) {
        synchronized(lock) {
            val raw = prefs(context).getString("inbox_seen_lines", "") ?: ""
            val entries = raw.split(RECORD).filter { line ->
                val parts = line.split(FIELD)
                parts.size in 2..3 && parts[0].isNotEmpty() &&
                    parts[0] != notificationKey
            }.takeLast(49)
            val mine = notificationKey + FIELD + postTimeMs + FIELD +
                counts.entries.toList().takeLast(50)
                    .joinToString(",") { it.key.toString() + ":" + it.value }
            prefs(context).edit().putString(
                "inbox_seen_lines",
                (entries + mine).joinToString(RECORD),
            ).apply()
        }
    }

    /** 旧格式已念行迁移：活跃 key 补上发布时间续用，
     *  不活跃的丢弃（随后修剪也会清）。 */
    fun migrateInboxSeenLines(
        context: Context, activeKeyPostTimes: Map<String, Long>,
    ) {
        synchronized(lock) {
            val raw = prefs(context).getString("inbox_seen_lines", "") ?: ""
            if (raw.isEmpty()) return
            var changed = false
            val kept = raw.split(RECORD).mapNotNull { line ->
                val parts = line.split(FIELD)
                when {
                    parts.size == 3 -> line
                    parts.size == 2 -> {
                        changed = true
                        val post = activeKeyPostTimes[parts[0]]
                            ?: return@mapNotNull null
                        parts[0] + FIELD + post + FIELD + parts[1]
                    }
                    else -> {
                        changed = true
                        null
                    }
                }
            }
            if (changed) {
                prefs(context).edit().putString(
                    "inbox_seen_lines", kept.joinToString(RECORD),
                ).apply()
            }
        }
    }

    /** 重连修剪：活跃名单里已不在的 key 的已念行清掉
     *  （断开期间划掉无回调），同 key 新帖相同内容照常念。 */
    fun pruneInboxSeenLines(context: Context, activeKeys: Set<String>) {
        synchronized(lock) {
            val raw = prefs(context).getString("inbox_seen_lines", "") ?: ""
            if (raw.isEmpty()) return
            val kept = raw.split(RECORD).filter { line ->
                val parts = line.split(FIELD)
                parts.size in 2..3 && parts[0] in activeKeys
            }
            if (kept.size != raw.split(RECORD).size) {
                prefs(context).edit().putString(
                    "inbox_seen_lines", kept.joinToString(RECORD),
                ).apply()
            }
        }
    }

    /** 通知移除时清已念行：下一条同 key 新通知相同内容照常念。 */
    fun clearInboxSeenLines(context: Context, notificationKey: String) {
        synchronized(lock) {
            val raw = prefs(context).getString("inbox_seen_lines", "") ?: ""
            if (raw.isEmpty()) return
            val kept = raw.split(RECORD).filter { line ->
                val parts = line.split(FIELD)
                !(parts.size in 2..3 && parts[0] == notificationKey)
            }
            prefs(context).edit().putString(
                "inbox_seen_lines", kept.joinToString(RECORD),
            ).apply()
        }
    }

    // 已处理登记（与历史记录分开存）：正常送达处理过的通知
    // 登记身份，对账补漏只认登记。清空/删除历史不影响登记，
    // 旧通知不会被当漏收重念，也不产生多余没有新消息。
    fun processedNotificationIds(context: Context): Set<String> =
        (prefs(context).getString("processed_notifications", "") ?: "")
            .split(RECORD).filter { it.isNotEmpty() }.toSet()

    fun markProcessedNotifications(context: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val existing = processedNotificationIds(context).toList()
            // 先合并再比：续期登记也要刷新 LRU 位置，
            // 没到封顶时不刷新，长活通知会在表填满后
            // 被挤出重念。合并结果与现表一模一样（已
            // 在队尾）才不写盘，避免高频重复写全表。
            val merged = Logic.mergeProcessedIds(existing, ids)
            if (merged == existing) return
            prefs(context).edit().putString(
                "processed_notifications", merged.joinToString(RECORD),
            ).apply()
        }
    }

    /** 监听上次观察到的勾选集合：断开期间新勾选的
     *  应用，重连补记时认得出、旧通知只登记不补念。
     *  从没存过返回 null（升级首连按当前勾选初始化，
     *  不把已勾选全判新勾选）。 */
    fun knownSelectedApps(context: Context): Set<String>? =
        if (prefs(context).contains("known_selected_apps")) {
            prefs(context).getStringSet("known_selected_apps", emptySet())
                ?: emptySet()
        } else {
            null
        }

    /**
     * 落观察值用 commit 并回报成败：apply 异步写进程
     * 被杀就丢，重启会把已勾选应用判成新勾选、旧通知
     * 只种子不补念。写失败调用方保留旧观察值，下一轮
     * 对账重试。不做“值相同就跳过”：commit 失败后
     * 内存值已是新值，跳过会让重试永远不真写盘；
     * 调用频率由调用方按变化/待重试控制。
     */
    fun setKnownSelectedApps(
        context: Context, packages: Set<String>,
    ): Boolean {
        synchronized(lock) {
            return prefs(context).edit()
                .putStringSet("known_selected_apps", packages)
                .commit()
        }
    }

    /** 已处理登记指纹迁移版本：0 未迁移，1 已做
     *  1.7.41 同 key 同发布时间旧登记续期新指纹。
     *  只跑一次，之后指纹变是真更新照常补。 */
    fun processedFingerprintVersion(context: Context): Int =
        prefs(context).getInt("processed_fingerprint_version", 0)

    fun setProcessedFingerprintVersion(context: Context, value: Int) =
        prefs(context).edit()
            .putInt("processed_fingerprint_version", value).apply()

    /** 子通知真念记录（限量持久化）：进程被杀后汇总
     *  还挂着，重启靠它跳过汇总、不把子内容重念第二
     *  遍。读、修剪、回写全程持锁：锁外读到旧表再
     *  回写修剪结果，会把并发刚记的子记录覆盖掉。 */
    fun spokenChildRecords(
        context: Context,
        nowMs: Long,
    ): List<Pair<String, Logic.SpokenChildRecord>> {
        synchronized(lock) {
            val decoded = decodeSpokenChildRecords(context)
            val pruned = Logic.pruneSpokenChildRecords(decoded, nowMs)
            if (pruned.size != decoded.size) {
                // 修剪回写失败不挡读取：下次读还会再修剪，
                // 返回的已修剪结果照常可用。
                writeSpokenChildRecords(context, pruned)
            }
            return pruned
        }
    }

    private fun decodeSpokenChildRecords(
        context: Context,
    ): List<Pair<String, Logic.SpokenChildRecord>> {
        val raw = prefs(context)
            .getString("spoken_child_records", "") ?: ""
        return raw.split(RECORD).filter { it.isNotEmpty() }
            .mapNotNull { Logic.decodeSpokenChildRecord(it) }
    }

    /** 同步落盘并回报成败，调用方须持 lock。 */
    private fun writeSpokenChildRecords(
        context: Context,
        records: List<Pair<String, Logic.SpokenChildRecord>>,
    ): Boolean = prefs(context).edit().putString(
        "spoken_child_records",
        records.joinToString(RECORD) { (groupId, record) ->
            Logic.encodeSpokenChildRecord(groupId, record)
        },
    ).commit()

    /**
     * 记一条子真念：commit 同步落盘并回报成败。apply
     * 异步写时刚念完进程被杀记录就丢，重启汇总把子
     * 内容重念第二遍。读-合并-写全程持同一把锁，
     * 并发记录不互相覆盖。
     */
    fun recordSpokenChild(
        context: Context,
        groupId: String,
        record: Logic.SpokenChildRecord,
        nowMs: Long,
    ): Boolean {
        synchronized(lock) {
            val existing = Logic.pruneSpokenChildRecords(
                decodeSpokenChildRecords(context), nowMs,
            )
            val merged = Logic.pruneSpokenChildRecords(
                existing + (groupId to record), nowMs,
            )
            return writeSpokenChildRecords(context, merged)
        }
    }

    /** 临时拦截/失败抑制登记（限量持久化）：勿扰拦
     *  一夜进程被杀，重启恢复后对账超 2 小时仍补念。
     *  读时修剪一 key 一条/超封顶并回写，全程持锁。 */
    fun suppressedAttempts(
        context: Context,
    ): List<Logic.SuppressedAttemptRecord> {
        synchronized(lock) {
            val raw = prefs(context)
                .getString("suppressed_attempts", "") ?: ""
            val decoded = raw.split(RECORD)
                .filter { it.isNotEmpty() }
                .mapNotNull { Logic.decodeSuppressedAttempt(it) }
            val pruned = Logic.pruneSuppressedAttempts(decoded)
            if (pruned.size != decoded.size) {
                writeSuppressedAttempts(context, pruned)
            }
            return pruned
        }
    }

    /** 同步落盘并回报成败，调用方须持 lock。 */
    private fun writeSuppressedAttempts(
        context: Context,
        records: List<Logic.SuppressedAttemptRecord>,
    ): Boolean = prefs(context).edit().putString(
        "suppressed_attempts",
        Logic.pruneSuppressedAttempts(records)
            .joinToString(RECORD) { Logic.encodeSuppressedAttempt(it) },
    ).commit()

    /**
     * 整表保存抑制登记：新增抑制、真念成删除都走
     * commit 同步落盘并回报成败，刚拦截/刚念完进程
     * 被杀都不丢、不复活。写失败时内存表仍是准的，
     * 下一次增删整表重写自动重试。
     */
    fun saveSuppressedAttempts(
        context: Context,
        records: List<Logic.SuppressedAttemptRecord>,
    ): Boolean {
        synchronized(lock) {
            return writeSuppressedAttempts(context, records)
        }
    }
}
