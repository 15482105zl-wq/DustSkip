package li.gkd.app.backup

/**
 * Extra backup sections beside the skip-ads settings/subscriptions:
 * notification reading (checked apps and settings, through its own
 * storage interface) and call do-not-disturb settings. Each section
 * is one JSON file in the backup archive (speak.json / calldnd.json).
 * Old backups without these files simply skip both sections.
 */
expect fun exportSpeakBackup(): String?

expect fun importSpeakBackup(text: String)

expect fun exportCallDndBackup(): String?

expect fun importCallDndBackup(text: String)
