package li.gkd.app.platform

import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI

actual fun requestPackageInstall(file: File): PlatformResult<Unit> = PlatformResult.Unsupported

actual fun openExternalUri(uri: String): PlatformResult<Unit> {
    if (!Desktop.isDesktopSupported()) return PlatformResult.Unsupported
    val desktop = Desktop.getDesktop()
    val target = URI(uri)
    if (target.scheme.equals("file", true)) {
        if (!desktop.isSupported(Desktop.Action.OPEN)) return PlatformResult.Unsupported
        desktop.open(File(target))
    } else {
        if (!desktop.isSupported(Desktop.Action.BROWSE)) return PlatformResult.Unsupported
        desktop.browse(target)
    }
    return PlatformResult.Success(Unit)
}

actual fun writeClipboardText(text: String) {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
}

actual fun readClipboardText(): String? = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard
        .getData(java.awt.datatransfer.DataFlavor.stringFlavor)
        as? String
}.getOrNull()?.takeIf { it.isNotEmpty() }

actual fun verifyDownloadedApk(file: java.io.File, expectedPackage: String): Boolean = true

actual fun supportedAbis(): List<String> {
    val arch = System.getProperty("os.arch")?.lowercase().orEmpty()
    return when {
        arch.contains("aarch64") || arch.contains("arm64") ->
            listOf("arm64-v8a", "armeabi-v7a")
        arch.contains("x86_64") || arch.contains("amd64") ->
            listOf("x86_64", "x86")
        arch.contains("x86") -> listOf("x86")
        arch.contains("arm") -> listOf("armeabi-v7a")
        else -> emptyList()
    }
}

actual fun installBlockReason(
    file: java.io.File,
    expectedPackage: String,
): InstallBlock? = null

actual fun openUnknownSourcesSettings() {}
