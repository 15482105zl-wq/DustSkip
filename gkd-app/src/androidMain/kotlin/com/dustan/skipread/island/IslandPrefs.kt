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

    /** 来电到达时的勿扰判定记录（key|postTime|blocked，
     *  多条换行）：回放按到达时判定，不按回放时刻——
     *  勿扰期间来的电关勿扰后打开不补弹，反之亦然。
     *  只留一小时内、最多 20 条。 */
    fun recordCallDndDecision(
        context: Context, key: String,
        postTime: Long, blocked: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val kept = safeString(context, "callDndDecisions")
            .lineSequence().filter { line ->
                val parts = line.split('|')
                parts.size == 3 && parts[0] != key &&
                    (parts[1].toLongOrNull() ?: 0L) > now - 3_600_000L
            }.take(19).toList()
        prefs(context).edit().putString(
            "callDndDecisions",
            (kept + "$key|$postTime|${if (blocked) 1 else 0}")
                .joinToString("\n"),
        ).apply()
    }

    fun callDndDecision(
        context: Context, key: String, postTime: Long,
    ): Boolean? = safeString(context, "callDndDecisions")
        .lineSequence().firstNotNullOfOrNull { line ->
            val parts = line.split('|')
            if (parts.size == 3 && parts[0] == key &&
                parts[1].toLongOrNull() == postTime
            ) parts[2] == "1" else null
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
