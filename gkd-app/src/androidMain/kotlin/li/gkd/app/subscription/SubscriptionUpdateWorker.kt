package li.gkd.app.subscription

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import li.gkd.app.logging.LogUtils
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SubscriptionUpdateInterval
import li.gkd.app.state.Loadable
import li.gkd.app.util.launchLogged

private const val SUBSCRIPTION_UPDATE_WORK_NAME = "subscription-update"

/**
 * 订阅后台更新：按设置的频率自动同步订阅，不用打开应用。
 * 复用 SubscriptionRepository.refresh（667 后备链也在里面），不另写刷新路径。
 * 打开应用时的检查还在，当兜底。
 */
class SubscriptionUpdateWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            // 应用进程启动时仓库在异步初始化，等它就绪（最多 60 秒），
            // 没等到也不卡住，直接走 refresh（未就绪时它返回 Busy）。
            withTimeoutOrNull(60_000L) {
                SubscriptionRepository.snapshotFlow.first { it !is Loadable.Loading }
            }
            SubscriptionRepository.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtils.w("订阅后台更新失败: ${e.message}")
        }
        return Result.success()
    }
}

/** 按频率安排或取消订阅后台更新。暂停（<= 0）时取消已有任务。 */
fun scheduleSubscriptionUpdateWork(
    context: Context,
    intervalMillis: Long,
    policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE,
) {
    val workManager = WorkManager.getInstance(context)
    val interval = SubscriptionUpdateInterval.normalize(intervalMillis)
    if (interval <= 0L) {
        workManager.cancelUniqueWork(SUBSCRIPTION_UPDATE_WORK_NAME)
        return
    }
    val request =
        PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(interval, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
    workManager.enqueueUniquePeriodicWork(SUBSCRIPTION_UPDATE_WORK_NAME, policy, request)
}

/**
 * 跟随更新频率设置，安排订阅后台更新。启动时用 KEEP（不重置已有任务的计时），
 * 频率真的变了才用 UPDATE 替换。后台更新靠引导页已让用户开的电池不限制，不新加权限。
 */
fun CoroutineScope.observeSubscriptionUpdateInterval(context: Context) =
    launchLogged {
        var first = true
        SettingsRepository.settings
            .map { it.updateSubsInterval }
            .distinctUntilChanged()
            .collect { interval ->
                scheduleSubscriptionUpdateWork(
                    context,
                    interval,
                    if (first) ExistingPeriodicWorkPolicy.KEEP
                    else ExistingPeriodicWorkPolicy.UPDATE,
                )
                first = false
            }
    }
