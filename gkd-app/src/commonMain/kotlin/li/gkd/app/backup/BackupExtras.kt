package li.gkd.app.backup

/**
 * Extra backup sections beside the skip-ads settings/subscriptions:
 * notification reading (checked apps and settings, through its own
 * storage interface), call do-not-disturb settings, and the
 * carrier-quiet switch (permission records are never backed up),
 * and Dust Island. Each section is one JSON file in the backup
 * archive (speak.json / calldnd.json / quiet.json / island.json).
 * Old backups without these files keep the current settings for
 * those sections and report them as not restored.
 */
/**
 * How one extra section restored. Anything but [Restored] must reach the
 * user: a section that failed or only partly applied never reports as a
 * plain success.
 */
enum class BackupSectionResult {
    Restored,

    /** Applied, but some values were corrected, skipped, or held back. */
    Partial,

    Failed,
}

/**
 * Export returns null only where the section does not exist on
 * this platform. A section that exists but fails to export throws,
 * so the caller can name it instead of silently omitting it from
 * an otherwise "successful" backup.
 */
/** 本平台是否存在这些额外段（安卓有、桌面开发宿主没有）。 */
expect fun backupExtrasExistOnPlatform(): Boolean

expect fun exportSpeakBackup(): String?

/**
 * Import suspends until the restored values are actually
 * persisted; reporting success before the write lands would lose
 * the restore if the process is killed right after.
 */
expect suspend fun importSpeakBackup(text: String): BackupSectionResult

expect fun exportCallDndBackup(): String?

expect suspend fun importCallDndBackup(text: String): BackupSectionResult

expect fun exportQuietBackup(): String?

expect fun exportIslandBackup(): String?

expect suspend fun importIslandBackup(text: String): BackupSectionResult

expect suspend fun importQuietBackup(text: String): BackupSectionResult
