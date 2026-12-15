package li.gkd.app.priv

import android.content.pm.PackageManager
import java.security.MessageDigest
import li.gkd.app.META
import li.gkd.app.app
import li.gkd.app.logging.LogUtils
import li.gkd.app.permission.PermissionStates
import li.gkd.app.service.A11yService
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.AndroidTarget
import priv.kit.ui.PrivilegeUi
import rikka.shizuku.Shizuku

private val signatureDigest: String by lazy {
    runCatching {
            val packageManager = app.packageManager
            val signatures =
                if (AndroidTarget.P) {
                    packageManager
                        .getPackageInfo(
                            META.appId,
                            PackageManager.GET_SIGNING_CERTIFICATES,
                        )
                        .signingInfo
                        ?.apkContentsSigners
                } else {
                    @Suppress("DEPRECATION")
                    packageManager
                        .getPackageInfo(META.appId, PackageManager.GET_SIGNATURES)
                        .signatures
                }
            val bytes = signatures?.firstOrNull()?.toByteArray()
            if (bytes == null) {
                "unavailable"
            } else {
                MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                    "%02x".format(it)
                }
            }
        }
        .getOrDefault("unavailable")
}

private fun <T> diagnosticField(block: () -> T): String =
    runCatching { block().toString() }.getOrDefault("unavailable")

/** One-line privilege diagnostic snapshot; logging only, never throws. */
fun logPrivilegeDiagnostic(event: String) {
    runCatching {
        LogUtils.i(
            "privilegeDiagnostic event=$event" +
                " useA11y=${diagnosticField { SettingsRepository.settings.value.useA11y }}" +
                " privilegeContext=${diagnosticField { privilegeContextFlow.value != null }}" +
                " writeSecureSettings=" +
                diagnosticField { PermissionStates.writeSecureSettings.value } +
                " inputInjection=${diagnosticField { hasInputInjectionPermission() }}" +
                " preferredComponent=" +
                diagnosticField { A11yService.preferredComponent.flattenToShortString() } +
                " lastStartMethod=${diagnosticField { PrivilegeUi.getLastStartMethod() }}" +
                " shizuku=" +
                diagnosticField {
                    app.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
                    Shizuku.pingBinder()
                } +
                " signatureSha256=$signatureDigest",
        )
    }
}
