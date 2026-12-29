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

    /** 挖孔微调（dp），治个别 ROM 挖孔矩形不准。 */
    fun offsetXDp(context: Context): Int = prefs(context).getInt("offsetX", 0)
    fun offsetYDp(context: Context): Int = prefs(context).getInt("offsetY", 0)
    fun setOffset(context: Context, xDp: Int, yDp: Int) {
        prefs(context).edit().putInt("offsetX", xDp).putInt("offsetY", yDp).apply()
    }
}
