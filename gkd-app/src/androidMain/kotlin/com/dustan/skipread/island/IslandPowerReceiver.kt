package com.dustan.skipread.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Dust 岛充电唤醒：Manifest 注册电源接通/断开广播。
 * ACTION_POWER_CONNECTED / ACTION_POWER_DISCONNECTED 在系统
 * 隐式广播豁免名单里，Manifest 接收器能收到；应用进程被杀
 * （非强行停止）时插电能把进程拉起来显示充电岛。
 * 只在插电/拔电瞬间工作，不轮询、不常驻耗电。
 * 岛开关、充电一直显示开关、手动收起本轮抑制都由
 * IslandController 内部尊重，这里只转发事件。
 */
class IslandPowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED ->
                    IslandController.onPowerConnected(context)
                Intent.ACTION_POWER_DISCONNECTED ->
                    IslandController.onPowerDisconnected(context)
                // 开机/更新：只开岛不开朗读时形象与充电常驻
                // 靠这里回来，不等打开应用。
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED ->
                    IslandController.onBootOrReplaced(context)
            }
        } catch (e: Exception) {
            // 岛出错只收岛，绝不影响其他功能与启动
        }
    }
}
