package li.gkd.app.platform

import java.io.File

/** Requested means the system installer was opened, not that installation completed. */
expect fun requestPackageInstall(file: File): PlatformResult<Unit>

/** Success means the open request was handed to the system. */
expect fun openExternalUri(uri: String): PlatformResult<Unit>

expect fun writeClipboardText(text: String)

/** 校验下载包：包名对、版本号有效、有签名；本应用还要与已装签名一致。 */
expect fun verifyDownloadedApk(file: File, expectedPackage: String): Boolean
