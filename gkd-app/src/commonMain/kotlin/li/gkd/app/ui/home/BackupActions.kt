package li.gkd.app.ui.home

import li.gkd.app.backup.BackupManager
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.storage.StorageMaintenance
import li.gkd.app.storage.appStorage
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.ui.share.confirmPartialExport
import li.gkd.app.ui.share.importBackup
import li.gkd.app.ui.share.importPreImportBackup
import li.gkd.app.ui.share.launchFileAction
import li.gkd.app.ui.share.pickBackupFile
import li.gkd.app.ui.share.saveArchive
import li.gkd.app.ui.share.shareArchiveFile
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString

fun UiHost.importAppBackup() = launchFileAction {
    val source = pickBackupFile()
    if (source == null) ToastUtils.show(getString(Res.string.file_not_selected))
    else importBackup(source)
}

/** Rolls back to the automatic backup from before the last import. */
fun UiHost.importPreImportAppBackup() = launchFileAction {
    importPreImportBackup()
}

fun UiHost.shareAppBackup() = launchFileAction {
    val report = BackupManager.exportDataWithReport()
    // A section that failed to export is named before the file
    // leaves the app; cancelling here deletes the partial backup.
    if (!confirmPartialExport(report)) {
        StorageMaintenance.deleteSharedFile(appStorage(), report.file)
        return@launchFileAction
    }
    shareArchiveFile(getString(Res.string.backup_share), report.file)
}

fun UiHost.saveAppBackup(onSaved: () -> Unit = {}) = launchFileAction {
    val report = BackupManager.exportDataWithReport()
    if (!confirmPartialExport(report)) {
        StorageMaintenance.deleteSharedFile(appStorage(), report.file)
        return@launchFileAction
    }
    if (saveArchive { report.file } == PlatformResult.Success(true)) onSaved()
}
