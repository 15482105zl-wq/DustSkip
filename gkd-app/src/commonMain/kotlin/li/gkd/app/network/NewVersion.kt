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
    // 安装包 SHA-256（十六进制）；现行清单还没带这个字段，为空时不验哈希，
    // 只验大小和安装包结构。publish-update 写上后自动生效。
    val sha256: String? = null,
    val versionLogs: List<VersionLog> = emptyList(),
    // 测试清单专用序号（test1=1、test2=2…），正式清单没有此字段为 0
    val testCode: Int = 0,
)

@Serializable data class VersionLog(val name: String, val code: Int, val desc: String)
