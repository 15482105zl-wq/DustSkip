package li.gkd.app.platform

import java.io.File

/** Requested means the system installer was opened, not that installation completed. */
expect fun requestPackageInstall(file: File): PlatformResult<Unit>

/** Success means the open request was handed to the system. */
expect fun openExternalUri(uri: String): PlatformResult<Unit>

expect fun writeClipboardText(text: String)

/** Current clipboard text, or null when empty/unreadable. */
expect fun readClipboardText(): String?

/** 校验下载包：包名对、版本号有效、签名与钉死的姐妹应用证书一致。 */
expect fun verifyDownloadedApk(file: File, expectedPackage: String): Boolean

/** 本机支持的 ABI，按系统偏好排序，供下载挑架构包。 */
expect fun supportedAbis(): List<String>

/** 拉安装前能查出的阻断原因，查不出/无阻断返回 null。 */
enum class InstallBlock {
    MissingFile,
    UnknownSources,
    Downgrade,
    SignatureConflict,
    InvalidPackage,
}

expect fun installBlockReason(file: File, expectedPackage: String): InstallBlock?

/** 打开本应用的「安装未知应用」授权页。 */
expect fun openUnknownSourcesSettings()
