package li.gkd.app.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import li.gkd.app.resources.*
import li.gkd.app.storage.createLogArchive
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.share.saveArchive
import li.gkd.app.ui.share.shareArchive
import li.gkd.db.MatchDiagnosticRecord
import org.jetbrains.compose.resources.getString

class ShareLogState(
    private val scope: CoroutineScope,
) {
    private val diagnostics = MutableStateFlow<List<MatchDiagnosticRecord>?>(null)

    /** 导出前先过隐私确认，确认后才出分享/保存选择。所有导出入口都走这里。 */
    private var confirmed by mutableStateOf(false)

    fun show(diagnostics: List<MatchDiagnosticRecord> = emptyList()) {
        confirmed = false
        this.diagnostics.value = diagnostics.toList()
    }

    private fun dismiss() {
        confirmed = false
        diagnostics.value = null
    }

    @Composable
    fun Render(host: UiHost) {
        val requestedDiagnostics by diagnostics.collectAsStateWithLifecycle()
        requestedDiagnostics?.let { targets ->
            if (!confirmed) {
                GkExportLogConfirmDialog(
                    onDismiss = ::dismiss,
                    onConfirm = { confirmed = true },
                )
                return@let
            }
            GkShareLogDialog(
                onDismiss = ::dismiss,
                onShare = {
                    dismiss()
                    scope.launchUi {
                        host.shareArchive(getString(Res.string.logs_share_file)) {
                            createLogArchive(targets)
                        }
                    }
                },
                onSave = {
                    dismiss()
                    scope.launchUi { host.saveArchive { createLogArchive(targets) } }
                },
            )
        }
    }
}
