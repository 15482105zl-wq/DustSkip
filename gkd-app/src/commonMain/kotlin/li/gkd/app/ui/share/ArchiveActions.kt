package li.gkd.app.ui.share

import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import li.gkd.app.app.applicationScope
import li.gkd.app.backup.BackupExportResult
import li.gkd.app.backup.BackupManager
import li.gkd.app.backup.BackupSection
import li.gkd.app.backup.BackupSectionResult
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.storage.FileExports
import li.gkd.app.storage.FileSource
import li.gkd.app.storage.StorageMaintenance
import li.gkd.app.storage.appStorage
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.ui.settings.SettingsFeedback
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString

/** Localized names for backup sections, for partial reports. */
suspend fun backupSectionNames(sections: List<BackupSection>): String =
    sections
        .map { section ->
            getString(
                when (section) {
                    BackupSection.Subscriptions ->
                        Res.string.backup_section_subscriptions
                    BackupSection.Settings ->
                        Res.string.backup_section_settings
                    BackupSection.SubscriptionFiles ->
                        Res.string.backup_section_subscription_files
                    BackupSection.Speak -> Res.string.speak_short_title
                    BackupSection.CallDnd -> Res.string.call_dnd_title
                    BackupSection.Quiet -> Res.string.carrier_quiet_title
                    BackupSection.Island -> Res.string.island_title
                },
            )
        }
        .joinToString(", ")

/**
 * Warns before a backup with failed sections leaves the app.
 * Returns true when the user still wants to share/save it.
 */
suspend fun confirmPartialExport(report: BackupExportResult): Boolean {
    if (report.failedSections.isEmpty()) return true
    val dialogRequests =
        runCatching { MainViewModel.requireCurrent().dialogRequests }
            .getOrNull() ?: return false
    return dialogRequests.confirm(
        title = getString(Res.string.notice_title),
        text =
            getString(
                Res.string.backup_export_section_failed,
                backupSectionNames(report.failedSections),
            ),
        confirmText = getString(Res.string.action_continue),
    )
}

suspend fun importBackup(source: FileSource) =
    runImport { confirm -> BackupManager.importData(source, confirm) }

suspend fun importPreImportBackup() =
    runImport { confirm -> BackupManager.importPreImportBackup(confirm) }

private suspend fun runImport(
    import: suspend (
        confirm: suspend (li.gkd.app.backup.BackupContents) -> Boolean,
    ) -> li.gkd.app.backup.BackupImportResult?,
) {
    val dialogRequests =
        runCatching { MainViewModel.requireCurrent().dialogRequests }
            .getOrNull()
    ToastUtils.show(getString(Res.string.backup_import_progress))
    // Second confirmation after the file is judged: what will be
    // overwritten, what the backup does not carry, and that the
    // current settings are backed up first for rollback. Nothing
    // changes until the user confirms here.
    val result =
        import { contents ->
            if (dialogRequests == null) {
                false
            } else {
                val text = buildString {
                    append(getString(Res.string.backup_import_confirmation))
                    val missing = contents.missingCore + contents.missingExtras
                    if (missing.isNotEmpty()) {
                        append("\n")
                        append(
                            getString(
                                Res.string.backup_import_missing_sections,
                                backupSectionNames(missing),
                            ),
                        )
                    }
                }
                dialogRequests.confirm(
                    title = getString(Res.string.backup_import_label),
                    text = text,
                )
            }
        } ?: return
    if (!result.hasPartialFailure &&
        result.preImportBackupFailedSections.isEmpty()
    ) {
        ToastUtils.show(SettingsFeedback.backupImported(result.skippedConfigs))
        return
    }
    // Anything that did not fully restore is named in a dialog;
    // it never hides behind the plain success toast.
    val lines = mutableListOf(SettingsFeedback.backupImported(result.skippedConfigs))
    if (result.missingCore.isNotEmpty()) {
        lines.add(
            getString(
                Res.string.backup_import_core_partial,
                backupSectionNames(result.missingCore),
            ),
        )
    }
    if (result.missingExtras.isNotEmpty()) {
        lines.add(
            getString(
                Res.string.backup_import_missing_sections,
                backupSectionNames(result.missingExtras),
            ),
        )
    }
    when (result.speakResult) {
        BackupSectionResult.Partial ->
            lines.add(getString(Res.string.backup_import_speak_partial))
        BackupSectionResult.Failed ->
            lines.add(getString(Res.string.backup_import_speak_failed))
        else -> Unit
    }
    when (result.callDndResult) {
        BackupSectionResult.Partial ->
            lines.add(getString(Res.string.backup_import_calldnd_partial))
        BackupSectionResult.Failed ->
            lines.add(getString(Res.string.backup_import_calldnd_failed))
        else -> Unit
    }
    when (result.quietResult) {
        BackupSectionResult.Partial ->
            lines.add(getString(Res.string.backup_import_quiet_partial))
        BackupSectionResult.Failed ->
            lines.add(getString(Res.string.backup_import_quiet_failed))
        else -> Unit
    }
    when (result.islandResult) {
        BackupSectionResult.Partial ->
            lines.add(getString(Res.string.backup_import_island_partial))
        BackupSectionResult.Failed ->
            lines.add(getString(Res.string.backup_import_island_failed))
        else -> Unit
    }
    if (result.preImportBackupFailedSections.isNotEmpty()) {
        lines.add(
            getString(
                Res.string.backup_import_pre_backup_partial,
                backupSectionNames(result.preImportBackupFailedSections),
            ),
        )
    }
    lines.add(getString(Res.string.backup_import_pre_backup_note))
    val text = lines.joinToString("\n")
    if (dialogRequests != null) {
        dialogRequests.showMessage(
            getString(Res.string.notice_title),
            text,
            compact = true,
        )
    } else {
        ToastUtils.show(text, forced = true)
    }
}

suspend fun UiHost.saveArchive(create: suspend () -> File): PlatformResult<Boolean> =
    FileExports.withTemporaryFile(
        create = create,
        delete = { StorageMaintenance.deleteSharedFile(appStorage(), it) },
        consume = { saveExportFile(it) },
    )

suspend fun UiHost.shareArchive(title: String, create: suspend () -> File) {
    shareArchiveFile(title, create())
}

/**
 * Shares a temporary archive and deletes the local copy after a
 * grace period: the receiving app may read the file after the
 * share sheet returns, so it cannot go immediately, but a backup
 * or log package must not sit in the cache indefinitely either.
 * Unsupported or failed shares delete it right away.
 */
suspend fun UiHost.shareArchiveFile(title: String, file: File) {
    val result =
        try {
            shareExportFile(title) { file }
        } catch (e: Exception) {
            StorageMaintenance.deleteSharedFile(appStorage(), file)
            throw e
        }
    if (result == PlatformResult.Unsupported) {
        StorageMaintenance.deleteSharedFile(appStorage(), file)
        ToastUtils.show(getString(Res.string.platform_action_unsupported))
    } else {
        applicationScope().launch {
            delay(SHARED_ARCHIVE_DELETE_DELAY_MILLIS)
            StorageMaintenance.deleteSharedFile(appStorage(), file)
        }
    }
}

private const val SHARED_ARCHIVE_DELETE_DELAY_MILLIS = 10 * 60 * 1000L
