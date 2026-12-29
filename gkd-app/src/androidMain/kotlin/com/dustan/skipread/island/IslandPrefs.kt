package com.dustan.skipread.island

import android.content.Context

/** Dust 岛独立存储，与朗读/跳广告/免打扰/静默互不影响。默认关。 */
object IslandPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("dust_island", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean("enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
    }

    /** 充电时一直显示（默认关=插电弹一下收回）。 */
    fun chargingResident(context: Context): Boolean =
        prefs(context).getBoolean("chargingResident", false)

    fun setChargingResident(context: Context, resident: Boolean) {
        prefs(context).edit().putBoolean("chargingResident", resident).apply()
    }

    /**
     * 挖孔微调（dp），治个别 ROM 挖孔矩形不准。
     * 上下默认 +24：boss 真机实测岛贴状态栏会盖住状态栏内容，
     * 手动调到 +24 才正常。旧默认 0 的用户一次性迁移到 +24，
     * 自己调过其他值的不动；迁移后用户再调回 0 不再强改。
     */
    const val DEFAULT_OFFSET_Y_DP = 24

    fun offsetXDp(context: Context): Int = prefs(context).getInt("offsetX", 0)

    fun offsetYDp(context: Context): Int {
        val p = prefs(context)
        if (!p.getBoolean("offsetYDefaultMigrated", false)) {
            val stored = p.getInt("offsetY", 0)
            val migrated = if (stored == 0) DEFAULT_OFFSET_Y_DP else stored
            p.edit()
                .putInt("offsetY", migrated)
                .putBoolean("offsetYDefaultMigrated", true)
                .apply()
            return migrated
        }
        return p.getInt("offsetY", DEFAULT_OFFSET_Y_DP)
    }

    fun setOffset(context: Context, xDp: Int, yDp: Int) {
        prefs(context).edit()
            .putInt("offsetX", xDp)
            .putInt("offsetY", yDp)
            .putBoolean("offsetYDefaultMigrated", true)
            .apply()
    }

    /** 岛大小档位：0 默认（原大小）/ 1 大 / 2 超大。 */
    fun sizeLevel(context: Context): Int =
        prefs(context).getInt("sizeLevel", 0).coerceIn(0, 2)

    fun setSizeLevel(context: Context, level: Int) {
        prefs(context).edit().putInt("sizeLevel", level.coerceIn(0, 2)).apply()
    }
}
