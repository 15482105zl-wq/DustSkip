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

actual fun readClipboardText(): String? = runCatching {
    app.clipboardManager.primaryClip
        ?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)
        ?.coerceToText(app)
        ?.toString()
        ?.takeIf { it.isNotEmpty() }
}.getOrNull()

// 姐妹应用签名证书 SHA-256 钉死（2026-12-30 逐个下载正式包实测）：
// 只认包名不认签名，任意人签的同包名包都能过；比对用完整
// SHA-256，不用 32 位 hashCode。换签名密钥必须同步改这里。
private val pinnedSignerSha256 = mapOf(
    "com.dustan.dustora" to
        "c95a5636c8092fc4e51130e6d6cf9e907e08e85590026ced3e5f5aac691bb563",
    "com.dustan.go" to
        "d869fc8a31bb996645310fe93855f2cb8a802254fcdf8f7b1d43ee0d44c06d49",
    "com.dustan.skipread" to
        "a33024ce21dbac49fc7c23da9f1c7d1fbde188770b3bf24be6311c056fc6770e",
    "com.dustan.speak" to
        "8526a9d3ef728d0952caf56f946a420be48e082cca55025f712a418f47c6af71",
)

private fun signerSha256Set(
    info: android.content.pm.PackageInfo,
): Set<String> {
    // signingInfo 是安卓 9 才有的：minSdk 26 的安卓 8 上
    // 它恒为空，只用它校验会必定失败。低版本走旧的
    // signatures，同样算完整 SHA-256 比对钉死指纹。
    val signers: List<ByteArray> =
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners.orEmpty()
                .map { it.toByteArray() }
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty().map { it.toByteArray() }
        }
    return signers.map { bytes ->
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }.toSet()
}

/** 按系统版本选签名查询标志，安卓 8 用旧标志才拿得到签名。 */
private fun signingFlags(): Int =
    if (android.os.Build.VERSION.SDK_INT >= 28) {
        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        android.content.pm.PackageManager.GET_SIGNATURES
    }

actual fun verifyDownloadedApk(file: File, expectedPackage: String): Boolean =
    runCatching {
        // 未知包名不放行：弹窗只下这四款，没有钉死证书的
        // 一律当校验失败，不退回「包名对就过」。
        val pinned = pinnedSignerSha256[expectedPackage]
            ?: return@runCatching false
        val pm = app.packageManager
        val flags = signingFlags()
        val info = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return@runCatching false
        if (info.packageName != expectedPackage) return@runCatching false
        @Suppress("DEPRECATION")
        if (info.versionCode <= 0) return@runCatching false
        signerSha256Set(info) == setOf(pinned)
    }.getOrDefault(false)

actual fun supportedAbis(): List<String> =
    android.os.Build.SUPPORTED_ABIS?.toList().orEmpty()

actual fun installBlockReason(
    file: File,
    expectedPackage: String,
): InstallBlock? = runCatching {
    // 缓存被清/文件没了：明说，别点安装没反应。
    if (!file.exists() || file.length() <= 0L) {
        return@runCatching InstallBlock.MissingFile
    }
    // 未知来源未授权：系统安装器会直接拦，先引导授权。
    if (android.os.Build.VERSION.SDK_INT >= 26 &&
        !app.packageManager.canRequestPackageInstalls()
    ) {
        return@runCatching InstallBlock.UnknownSources
    }
    val pm = app.packageManager
    val flags = signingFlags()
    val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
        ?: return@runCatching InstallBlock.InvalidPackage
    if (archive.packageName != expectedPackage) {
        return@runCatching InstallBlock.InvalidPackage
    }
    val installed = runCatching {
        pm.getPackageInfo(expectedPackage, flags)
    }.getOrNull() ?: return@runCatching null
    // 已装版本更高：降级装不上，明说不静默失败。
    val archiveCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
        archive.longVersionCode
    } else {
        @Suppress("DEPRECATION") archive.versionCode.toLong()
    }
    val installedCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
        installed.longVersionCode
    } else {
        @Suppress("DEPRECATION") installed.versionCode.toLong()
    }
    if (installedCode > archiveCode) {
        return@runCatching InstallBlock.Downgrade
    }
    // 已装的是别的签名（旧版/第三方同包名）：覆盖装不上。
    if (signerSha256Set(installed) != signerSha256Set(archive)) {
        return@runCatching InstallBlock.SignatureConflict
    }
    null
}.getOrNull()

actual fun openUnknownSourcesSettings() {
    runCatching {
        app.startActivity(
            Intent(
                android.provider.Settings
                    .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:" + app.packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
