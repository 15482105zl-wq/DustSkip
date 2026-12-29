package li.gkd.app

import kotlinx.serialization.Serializable
import li.gkd.app.network.AppLinks

@Serializable
data class AppMeta(
    val channel: String,
    val buildKey: String,
    val commitId: String,
    val commitTime: Long,
    val tagName: String?,
    val debuggable: Boolean,
    val versionCode: Int,
    val versionName: String,
    val appId: String,
    val appName: String,
) {
    val commitUrl = AppLinks.revision(commitId, tagName)
    val isGkdChannel
        get() = channel == "gkd"

    val updateEnabled
        get() = isGkdChannel

    val isBeta
        get() = versionName.contains("beta")

    /** 测试构建：versionName 形如 1.7.13-test1。正式版恒为 false，
     *  绝不读测试清单。versionCode 与正式版相同，靠 test 序号比新旧，
     *  这样测完能直接装回正式版，不用卸载。 */
    val isTestBuild
        get() = testCode > 0
    val testCode: Int
        get() = Regex("""-test(\d+)""").find(versionName)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 0
}

expect val META: AppMeta
