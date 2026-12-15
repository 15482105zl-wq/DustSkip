package li.gkd.app.priv

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import li.gkd.app.app
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import li.gkd.app.priv.shizuku.GkdShizukuExternalStartProvider
import li.gkd.app.util.launchLogged
import priv.kit.core.Privilege
import priv.kit.core.PrivilegeServerInfo
import priv.kit.ui.PrivilegeUi
import priv.kit.ui.PrivilegeUiStartMethod

private const val RECOVERY_COOLDOWN_MILLIS = 3_000L
private val recoveryMutex = Mutex()
private var recoveryAllowedAt = 0L

fun requestPrivilegeRecovery() {
    appScope.launchLogged(Dispatchers.IO) { recoverPrivilege() }
}

suspend fun recoverPrivilege(ignoreCooldown: Boolean = false) = recoveryMutex.withLock {
    Privilege.serverState.value?.let {
        return@withLock it
    }
    if (
        !PrivilegeUi.desiredEnabled.value ||
            (!ignoreCooldown && SystemClock.elapsedRealtime() < recoveryAllowedAt)
    ) {
        return@withLock null
    }
    PrivilegeUi.startSilently(gkdPrivilegeUiConfig).also { serverInfo ->
        if (serverInfo == null && PrivilegeUi.desiredEnabled.value) {
            recoveryAllowedAt = SystemClock.elapsedRealtime() + RECOVERY_COOLDOWN_MILLIS
        }
    }
}

/**
 * Shizuku 已授权（snapshot.canStart）但特权服务没启动、desiredEnabled 也没开时，
 * 用 Shizuku 把特权服务拉起来。
 *
 * 公开 API 的边界（priv-ui 0.20.0 源码核对）：
 * - PrivilegeUi.setDesiredEnabled 是 internal，应用侧设不了 desiredEnabled；
 * - startSilently 只能重放上次前台成功启动的方式，所以这里先核对
 *   getLastStartMethod 是 External(shizuku)，不是就不冒充 Shizuku 启动
 *   （比如上次是 ADB，重放会走 ADB，与本次意图不符）；
 * - ignoreAutomaticRecoverySetting=true 绕过 desiredEnabled 门直接重放，
 *   静默启动成功也不会回写 desiredEnabled，之后每次自动恢复仍走本函数。
 * 从没在特权服务页用 Shizuku 成功启动过（lastMethod 为空）时本函数返回 null，
 * 调用方走原有无障碍重挂/引导，不静默停摆。
 */
suspend fun startPrivilegeViaShizukuIfAuthorized(): PrivilegeServerInfo? =
    recoveryMutex.withLock {
        Privilege.serverState.value?.let {
            return@withLock it
        }
        val snapshot = GkdShizukuExternalStartProvider.snapshot(app)
        if (!snapshot.canStart) {
            LogUtils.i(
                "startPrivilegeViaShizuku skip, snapshot canStart=false" +
                    " available=${snapshot.available} authorized=${snapshot.authorized}" +
                    " message=${snapshot.message}"
            )
            return@withLock null
        }
        val lastMethod = PrivilegeUi.getLastStartMethod()
        val shizukuMethod = PrivilegeUiStartMethod.External(GkdShizukuExternalStartProvider.id)
        if (lastMethod != shizukuMethod) {
            LogUtils.i(
                "startPrivilegeViaShizuku skip, lastStartMethod=$lastMethod is not shizuku" +
                    " desiredEnabled=${PrivilegeUi.desiredEnabled.value}"
            )
            return@withLock null
        }
        LogUtils.i(
            "startPrivilegeViaShizuku starting desiredEnabled=${PrivilegeUi.desiredEnabled.value}"
        )
        PrivilegeUi.startSilently(
            gkdPrivilegeUiConfig,
            ignoreAutomaticRecoverySetting = true,
        ).also { serverInfo ->
            LogUtils.i(
                "startPrivilegeViaShizuku result connected=${serverInfo != null}" +
                    " desiredEnabled=${PrivilegeUi.desiredEnabled.value}"
            )
        }
    }

suspend fun clearPrivilegeRecoveryCooldown() {
    recoveryMutex.withLock { recoveryAllowedAt = 0L }
}
