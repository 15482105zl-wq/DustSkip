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

const val A11Y_UNKNOWN_REPEAT_WINDOW = 60_000L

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
