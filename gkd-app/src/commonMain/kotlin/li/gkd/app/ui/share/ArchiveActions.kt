package li.gkd.app.ui.share

import java.io.File
import li.gkd.app.backup.BackupManager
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

suspend fun importBackup(source: FileSource) {
    ToastUtils.show(getString(Res.string.backup_import_progress))
    val result = BackupManager.importData(source)
    if (!result.hasPartialFailure) {
        ToastUtils.show(SettingsFeedback.backupImported(result.skippedConfigs))
        return
    }
    // A section that failed or only partly restored is named in a
    // dialog; it never hides behind the plain success toast.
    val lines = mutableListOf(SettingsFeedback.backupImported(result.skippedConfigs))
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
    val text = lines.joinToString("\n")
    val dialogRequests = runCatching { MainViewModel.requireCurrent().dialogRequests }
        .getOrNull()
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
    if (shareExportFile(title, create) == PlatformResult.Unsupported) {
        ToastUtils.show(getString(Res.string.platform_action_unsupported))
    }
}
