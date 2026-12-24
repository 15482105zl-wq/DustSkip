package li.gkd.app.network

import kotlinx.serialization.Serializable

@Serializable
data class NewVersion(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    // 国内备用下载地址（jsDelivr 分发仓库里的同一安装包），旧清单没有时为空
    val mirrorDownloadUrl: String? = null,
    val fileSize: Long,
    val versionLogs: List<VersionLog> = emptyList(),
)

@Serializable data class VersionLog(val name: String, val code: Int, val desc: String)
