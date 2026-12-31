package li.gkd.app.subscription

import android.content.Context
import androidx.work.BackoffPolicy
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
            // 调用前记下是否还 Loading：这种 Busy 是什么都没查，
            // 必须退避重试，不能 success 把这一周期丢掉；前台
            // 正在更新的 Busy（非 Loading）才 success。
            val snapshotLoading =
                SubscriptionRepository.snapshotFlow.value is Loadable.Loading
            // 后台只刷启用的订阅：停用条不查、不计入重试计数。
            val result = SubscriptionRepository.refresh(enabledOnly = true)
            // 失败留痕（日志文件持久）+ 退避重试：不再一律
            // success 把失败吞掉等下一个周期（可能一天后）。
            if (subscriptionBackgroundShouldRetry(
                    result,
                    runAttemptCount,
                    snapshotLoading,
                )
            ) {
                LogUtils.w(
                    "订阅后台更新失败将重试 attempt=$runAttemptCount result=$result",
                )
                return Result.retry()
            }
            if (result is SubscriptionResult.Failure ||
                (result is SubscriptionResult.Success &&
                    result.failedCount > 0) ||
                (result is SubscriptionResult.Busy && snapshotLoading)
            ) {
                LogUtils.w(
                    "订阅后台更新部分/全部失败 attempt=$runAttemptCount result=$result",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtils.w(
                "订阅后台更新异常 attempt=$runAttemptCount: ${e.message}",
            )
            if (runAttemptCount < 3) return Result.retry()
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
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                30,
                TimeUnit.MINUTES,
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
    workManager.enqueueUniquePeriodicWork(SUBSCRIPTION_UPDATE_WORK_NAME, policy, request)
}

/**
 * 跟随更新频率设置，安排订阅后台更新。每次收集（包括启动时第一次）都用 UPDATE：
 * 之前排好的旧周期任务（比如已删掉的“每年”）必须被替换掉，KEEP 会把它原样保留，
 * 界面显示每天、后台仍按旧周期跑。distinctUntilChanged 保证频率没变时不重复排期。
 */
fun CoroutineScope.observeSubscriptionUpdateInterval(context: Context) =
    launchLogged {
        SettingsRepository.settings
            .map { it.updateSubsInterval }
            .distinctUntilChanged()
            .collect { interval ->
                scheduleSubscriptionUpdateWork(
                    context,
                    interval,
                    ExistingPeriodicWorkPolicy.UPDATE,
                )
            }
    }
