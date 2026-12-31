package li.gkd.app.backup

actual fun backupExtrasExistOnPlatform(): Boolean = false

actual fun exportSpeakBackup(): String? = null

actual suspend fun importSpeakBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportCallDndBackup(): String? = null

actual suspend fun importCallDndBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportQuietBackup(): String? = null

actual suspend fun importQuietBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed

actual fun exportIslandBackup(): String? = null

actual suspend fun importIslandBackup(text: String): BackupSectionResult =
    BackupSectionResult.Failed
