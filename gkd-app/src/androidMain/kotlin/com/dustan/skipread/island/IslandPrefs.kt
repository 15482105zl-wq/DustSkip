package com.dustan.skipread.island

import android.content.Context

/** Dust 岛独立存储，与朗读/跳广告/免打扰/静默互不影响。默认关。 */
object IslandPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("dust_island", Context.MODE_PRIVATE)

    // 旧毒数据自愈：类型写坏的键读时删掉回默认值，不崩页。
    private fun safeBoolean(context: Context, key: String, def: Boolean): Boolean =
        try { prefs(context).getBoolean(key, def) } catch (e: ClassCastException) {
            prefs(context).edit().remove(key).apply(); def
        }
    private fun safeInt(context: Context, key: String, def: Int): Int =
        try { prefs(context).getInt(key, def) } catch (e: ClassCastException) {
            prefs(context).edit().remove(key).apply(); def
        }
    private fun safeString(context: Context, key: String): String =
        try { prefs(context).getString(key, "").orEmpty() } catch (e: ClassCastException) {
            prefs(context).edit().remove(key).apply(); ""
        }

    /** 来电到达时的勿扰判定记录（blocked|lastSeen|key，
     *  多条换行）：回放按到达时判定，不按回放时刻——
     *  勿扰期间来的电关勿扰后打开不补弹，反之亦然。
     *  sbn.key 本身带竖线（0|包名|1|null|10123），所以
     *  key 放行尾、只解析前两段；按 key 认首见，判定
     *  不随通话更新翻案，时刻随每次更新续期（长通话
     *  超一小时不失效），挂断移除时清理。记录时刻是
     *  首见/续期的真实时刻，不是 sbn.postTime（迟到
     *  首见一写就过期）。最多 20 条。 */
    fun recordCallDndDecision(
        context: Context, key: String,
        postTime: Long, blocked: Boolean,
    ) {
        prefs(context).edit().putString(
            "callDndDecisions",
            mergeCallDndDecisions(
                safeString(context, "callDndDecisions"),
                key, postTime, blocked,
                System.currentTimeMillis(),
            ),
        ).apply()
    }

    fun callDndDecision(
        context: Context, key: String,
    ): Boolean? = findCallDndDecision(
        safeString(context, "callDndDecisions"), key,
        System.currentTimeMillis(),
    )

    /** 挂断/移除后清掉首见记录，下一通同 key 重新判定。 */
    fun clearCallDndDecision(context: Context, key: String) {
        val stored = safeString(context, "callDndDecisions")
        val kept = removeCallDndDecision(stored, key)
        if (kept != stored) {
            prefs(context).edit()
                .putString("callDndDecisions", kept).apply()
        }
    }

    fun enabled(context: Context): Boolean =
        safeBoolean(context, "enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
    }

    /** 充电时一直显示（默认关=插电弹一下收回）。 */
    fun chargingResident(context: Context): Boolean =
        safeBoolean(context, "chargingResident", false)

    fun setChargingResident(context: Context, resident: Boolean) {
        prefs(context).edit().putBoolean("chargingResident", resident).apply()
    }

    /** 勿扰时不弹：默认开，保持原行为。 */
    fun dndNoPop(context: Context): Boolean =
        safeBoolean(context, "dndNoPop", true)

    fun setDndNoPop(context: Context, noPop: Boolean) {
        prefs(context).edit().putBoolean("dndNoPop", noPop).apply()
    }

    /**
     * 挖孔微调（dp），治个别 ROM 挖孔矩形不准。
     * 上下内部基准下移 24dp：boss 真机实测岛贴状态栏会盖住
     * 状态栏内容，手动调 +24 才正常。设置页上下以新基准为 0
     * 显示，用户在此基础上加减，显示 0 就是 boss 调好的位置。
     * 迁移：旧存储 +24（boss 手调）→ 显示 0 位置不变；旧默认 0
     * → 显示 0 位置下移到新基准；其他自调值 → 显示=旧值-24
     * 位置不变。迁移后用户再调任意值不再强改。
     */
    const val BASE_OFFSET_Y_DP = 24

    fun offsetXDp(context: Context): Int =
        IslandLogic.clampOffsetX(safeInt(context, "offsetX", 0))

    /** 设置页显示的上下微调值（相对新基准，0=默认位置）。 */
    fun offsetYDp(context: Context): Int {
        val p = prefs(context)
        if (!safeBoolean(context, "offsetYBaseMigrated", false)) {
            val stored = safeInt(context, "offsetY", 0)
            val display = when {
                // 中间版已自动迁移过：存储是绝对值，换算显示保持位置
                safeBoolean(context, "offsetYDefaultMigrated", false) ->
                    stored - BASE_OFFSET_Y_DP
                stored == 0 || stored == BASE_OFFSET_Y_DP -> 0
                else -> stored - BASE_OFFSET_Y_DP
            }
            // 迁移返回前与写入同范围夹紧，旧存储超范围不带出去。
            val clamped = IslandLogic.clampOffsetY(display)
            p.edit()
                .putInt("offsetY", clamped)
                .putBoolean("offsetYBaseMigrated", true)
                .apply()
            return clamped
        }
        return IslandLogic.clampOffsetY(safeInt(context, "offsetY", 0))
    }

    fun setOffset(context: Context, xDp: Int, yDp: Int) {
        prefs(context).edit()
            .putInt("offsetX", IslandLogic.clampOffsetX(xDp))
            .putInt("offsetY", IslandLogic.clampOffsetY(yDp))
            .putBoolean("offsetYBaseMigrated", true)
            .apply()
    }

    /** 岛大小档位：0 默认 / 1 大 / 2 超大。 */
    fun sizeLevel(context: Context): Int =
        safeInt(context, "sizeLevel", 0).coerceIn(0, 2)

    fun setSizeLevel(context: Context, level: Int) {
        prefs(context).edit().putInt("sizeLevel", level.coerceIn(0, 2)).apply()
    }

    /** 左右加宽微调（dp，默认 0）：正数两边放长、负数两边放窄。 */
    fun widthAdjustDp(context: Context): Int =
        IslandLogic.clampWidthAdjust(safeInt(context, "widthAdjust", 0))

    /** 无障碍悬浮窗（默认关）：开了岛走无障碍层，能盖住微信等横幅。 */
    fun a11yOverlay(context: Context): Boolean =
        safeBoolean(context, "a11yOverlay", false)

    fun setA11yOverlay(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("a11yOverlay", enabled).apply()
    }

    /** 常驻形象：0 关（默认）/ 1 小男孩 / 2 Waller B / 3 小猫 / 4 桃子。 */
    fun mascot(context: Context): Int =
        IslandLogic.clampMascot(
            safeInt(context, "mascot", IslandLogic.MASCOT_DEFAULT),
        )

    fun setMascot(context: Context, mascot: Int) {
        prefs(context).edit()
            .putInt("mascot", IslandLogic.clampMascot(mascot))
            .apply()
    }

    /** 形象动画（默认开）：轻微呼吸缩放加上下浮动，关了静止。 */
    fun mascotAnimation(context: Context): Boolean =
safeBoolean(context, "mascotAnimation", IslandLogic.MASCOT_ANIMATION_DEFAULT)

    fun setMascotAnimation(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("mascotAnimation", enabled).apply()
    }

    /** 自定义形象调侃词，空=默认。 */
    fun customQuip(context: Context): String =
        safeString(context, "customQuip")

    fun setCustomQuip(context: Context, quip: String) {
        prefs(context).edit().putString("customQuip", quip.take(20)).apply()
    }

    fun setWidthAdjustDp(context: Context, adjustDp: Int) {
        prefs(context).edit()
            .putInt("widthAdjust", IslandLogic.clampWidthAdjust(adjustDp))
            .apply()
    }
}

/** 一条来电首见勿扰判定记录。 */
data class CallDndRecord(
    val key: String,
    val postTime: Long,
    val blocked: Boolean,
)

fun encodeCallDndRecord(record: CallDndRecord): String =
    "${if (record.blocked) 1 else 0}|${record.postTime}|${record.key}"

/** 只解析前两段，其余整段是 key（真实 sbn.key 带竖线）。 */
fun decodeCallDndRecord(line: String): CallDndRecord? {
    val first = line.indexOf('|')
    if (first <= 0) return null
    val second = line.indexOf('|', first + 1)
    if (second < 0 || second == line.lastIndex) return null
    val blocked = when (line.substring(0, first)) {
        "1" -> true
        "0" -> false
        else -> return null
    }
    val postTime = line.substring(first + 1, second)
        .toLongOrNull() ?: return null
    return CallDndRecord(line.substring(second + 1), postTime, blocked)
}

private fun callDndRecords(stored: String): List<CallDndRecord> =
    stored.lineSequence().mapNotNull(::decodeCallDndRecord).toList()

/** 按 key 认首见，不看 postTime（跨更新不保证稳定）。 */
fun findCallDndDecision(
    stored: String, key: String, now: Long,
): Boolean? = callDndRecords(stored)
    .firstOrNull {
        it.key == key && it.postTime > now - 3_600_000L
    }?.blocked

/**
 * 记首见/续期：同 key 已有未过期记录时判定不覆盖
 * （通话更新不翻案），只把时刻续到 now（长通话不
 * 因一小时过期翻案）；新记录时刻用 now 不用
 * sbn.postTime（迟到首见不一写就过期）。过期与坏行
 * 清掉；超限留最新 19 条加新条。postTime 参数保留
 * 兼容调用方，不再作过期基准。
 */
fun mergeCallDndDecisions(
    stored: String, key: String,
    postTime: Long, blocked: Boolean, now: Long,
): String {
    val kept = callDndRecords(stored)
        .filter { it.postTime > now - 3_600_000L }
    val existing = kept.firstOrNull { it.key == key }
    if (existing != null) {
        val renewed = kept.filter { it.key != key } +
            existing.copy(postTime = now)
        return renewed.takeLast(20)
            .joinToString("\n", transform = ::encodeCallDndRecord)
    }
    return (kept.takeLast(19) + CallDndRecord(key, now, blocked))
        .joinToString("\n", transform = ::encodeCallDndRecord)
}

fun removeCallDndDecision(stored: String, key: String): String =
    callDndRecords(stored).filter { it.key != key }
        .joinToString("\n", transform = ::encodeCallDndRecord)
