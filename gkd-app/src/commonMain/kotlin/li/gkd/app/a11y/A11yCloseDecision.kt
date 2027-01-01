package li.gkd.app.a11y

/** 无障碍被外部关闭时，按最后写入者判断是谁关的。不依赖 Android，可单测。 */
enum class A11yCloseDecision {
    /** 用户自己关的（系统设置或我们自己写的名单），按原逻辑处理。 */
    UserClosed,

    /** 其他程序改动了无障碍设置，按被系统清空处理。 */
    KilledBySystem,

    /**
     * 读不到写入者且不是短时间内第二次：没有 DUMP 权限的用户都会读不到，
     * 不能直接当被清。只记一次外部关闭，按用户自己关处理。
     */
    UnknownFirst,
}

// 放宽到 10 分钟：系统清无障碍常在重开后几分钟再清，
// 60 秒窗口太窄认不出来；用户自己连关两次间隔通常更短，
// 且写入者读得到时根本不走这条未知分支。
const val A11Y_UNKNOWN_REPEAT_WINDOW = 600_000L

fun decideA11yClose(
    sourcePackage: String?,
    ownPackage: String,
    now: Long,
    lastExternalCloseAt: Long,
): A11yCloseDecision =
    when {
        sourcePackage == "com.android.settings" || sourcePackage == ownPackage ->
            A11yCloseDecision.UserClosed
        sourcePackage != null -> A11yCloseDecision.KilledBySystem
        lastExternalCloseAt > 0 &&
            now - lastExternalCloseAt in 0 until A11Y_UNKNOWN_REPEAT_WINDOW ->
            A11yCloseDecision.KilledBySystem
        else -> A11yCloseDecision.UnknownFirst
    }

/**
 * 哨兵计数怎么变：用户自己关的清零（不留着把下一次正常开关误判成
 * 被清）；读不到写入者的首次只记 1；被系统清且还没稳定/重置过
 * （alreadyKilledBySystem）是同一轮，不重复涨数。
 */
fun a11ySentinelCountAfter(
    decision: A11yCloseDecision,
    currentCount: Int,
    alreadyKilledBySystem: Boolean,
): Int =
    when (decision) {
        A11yCloseDecision.UserClosed -> 0
        A11yCloseDecision.UnknownFirst -> 1
        A11yCloseDecision.KilledBySystem ->
            if (alreadyKilledBySystem) maxOf(currentCount, 1)
            else currentCount + 1
    }

/** 哨兵最近一次外部关闭时间：用户自己关的清零，其余记本次。 */
fun a11ySentinelLastAtAfter(
    decision: A11yCloseDecision,
    now: Long,
): Long =
    if (decision == A11yCloseDecision.UserClosed) 0L else now
