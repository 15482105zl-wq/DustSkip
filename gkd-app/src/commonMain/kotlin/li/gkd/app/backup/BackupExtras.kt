package li.gkd.app.backup

/**
 * Extra backup sections beside the skip-ads settings/subscriptions:
 * notification reading (checked apps and settings, through its own
 * storage interface), call do-not-disturb settings, and the
 * carrier-quiet switch (permission records are never backed up). Each
 * section is one JSON file in the backup archive (speak.json /
 * calldnd.json / quiet.json). Old backups without these files
 * simply skip those sections.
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

expect fun exportSpeakBackup(): String?

expect fun importSpeakBackup(text: String): BackupSectionResult

expect fun exportCallDndBackup(): String?

expect fun importCallDndBackup(text: String): BackupSectionResult

expect fun exportQuietBackup(): String?

expect fun exportIslandBackup(): String?

expect fun importIslandBackup(text: String): BackupSectionResult

expect fun importQuietBackup(text: String): BackupSectionResult
