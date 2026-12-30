package li.gkd.app.backup

actual fun exportSpeakBackup(): String? = null

actual fun importSpeakBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportCallDndBackup(): String? = null

actual fun importCallDndBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportQuietBackup(): String? = null

actual fun importQuietBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportIslandBackup(): String? = null

actual fun importIslandBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed
