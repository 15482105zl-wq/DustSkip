package li.gkd.app.ui.page

import androidx.compose.runtime.Composable
import li.gkd.app.resources.*
import li.gkd.app.ui.component.GkTextListDialog
import org.jetbrains.compose.resources.stringResource

enum class BackupDialog {
    Main,
    Export,
}

@Composable
fun GkBackupDialogs(
    dialog: BackupDialog?,
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onShare: () -> Unit,
    onSaveDownloads: () -> Unit,
    hasPreImportBackup: Boolean = false,
    onImportPreImportBackup: () -> Unit = {},
) {
    if (dialog == null) return
    GkTextListDialog(
        onDismiss = onDismiss,
        // Sharing or saving a backup hands over every setting in it;
        // say so before the user picks where it goes.
        header =
            if (dialog == BackupDialog.Export) {
                stringResource(Res.string.backup_export_privacy_notice)
            } else {
                null
            },
        textList =
            when (dialog) {
                BackupDialog.Main ->
                    buildList {
                        add(
                            stringResource(Res.string.backup_import_label) to onImport,
                        )
                        add(
                            stringResource(Res.string.backup_export) to onExport,
                        )
                        // Rollback slot from the last import; only
                        // shown once an import has created it.
                        if (hasPreImportBackup) {
                            add(
                                stringResource(
                                    Res.string.backup_import_rollback_label,
                                ) to onImportPreImportBackup,
                            )
                        }
                    }
                BackupDialog.Export ->
                    listOf(
                        stringResource(Res.string.action_share) to onShare,
                        stringResource(Res.string.action_save_to_downloads) to onSaveDownloads,
                    )
            },
    )
}
