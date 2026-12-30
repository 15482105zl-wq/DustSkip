package li.gkd.app.platform

import android.content.ClipData
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import li.gkd.app.app

actual fun requestPackageInstall(file: File): PlatformResult<Unit> {
    val uri = FileProvider.getUriForFile(app, "${app.packageName}.provider", file)
    app.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setDataAndType(uri, "application/vnd.android.package-archive")
        },
    )
    return PlatformResult.Success(Unit)
}

actual fun openExternalUri(uri: String): PlatformResult<Unit> {
    app.startActivity(
        Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    return PlatformResult.Success(Unit)
}

actual fun writeClipboardText(text: String) {
    app.clipboardManager.setPrimaryClip(ClipData.newPlainText(app.packageName, text))
}

actual fun verifyDownloadedApk(file: File, expectedPackage: String): Boolean =
    runCatching {
        val pm = app.packageManager
        val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val info = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return@runCatching false
        if (info.packageName != expectedPackage) return@runCatching false
        @Suppress("DEPRECATION")
        if (info.versionCode <= 0) return@runCatching false
        val signers = info.signingInfo?.apkContentsSigners
        if (signers.isNullOrEmpty()) return@runCatching false
        if (expectedPackage == app.packageName) {
            val installed = pm.getPackageInfo(app.packageName, flags)
                .signingInfo?.apkContentsSigners
            if (installed.isNullOrEmpty()) return@runCatching false
            val a = signers.map { it.toByteArray().contentHashCode() }.toSet()
            val b = installed.map { it.toByteArray().contentHashCode() }.toSet()
            if (a != b) return@runCatching false
        }
        true
    }.getOrDefault(false)
