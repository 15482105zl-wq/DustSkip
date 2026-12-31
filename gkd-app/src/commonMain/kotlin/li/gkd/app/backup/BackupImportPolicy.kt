package li.gkd.app.backup

/** One restorable part of a backup archive. */
enum class BackupSection {
    /** db.json: subscription items and rule switches. */
    Subscriptions,

    /** store/: skip-ads settings files. */
    Settings,

    /** subscription/: the subscription rule files themselves. */
    SubscriptionFiles,
    Speak,
    CallDnd,
    Quiet,
    Island,
}

/**
 * What an archive actually contains, judged before anything is
 * applied. Import is a restore, not a merge: a section that is
 * present replaces the current state exactly (an empty section
 * clears it), while a section that is missing keeps the current
 * state and must be reported, never counted as restored.
 */
data class BackupContents(
    val hasDatabase: Boolean,
    val storeFilesPresent: Int,
    val storeFilesExpected: Int,
    val hasSubscriptionDir: Boolean,
    val subscriptionFileCount: Int,
    val hasSpeak: Boolean,
    val hasCallDnd: Boolean,
    val hasQuiet: Boolean,
    val hasIsland: Boolean,
) {
    /** Nothing recognizable at all: not one of our backups. */
    val isRecognizable: Boolean
        get() =
            hasDatabase ||
                storeFilesPresent > 0 ||
                subscriptionFileCount > 0 ||
                hasSpeak ||
                hasCallDnd ||
                hasQuiet ||
                hasIsland

    /** Core parts that are absent or incomplete; kept as-is. */
    val missingCore: List<BackupSection>
        get() =
            buildList {
                if (!hasDatabase) add(BackupSection.Subscriptions)
                if (storeFilesPresent < storeFilesExpected) {
                    add(BackupSection.Settings)
                }
                if (!hasSubscriptionDir) {
                    add(BackupSection.SubscriptionFiles)
                }
            }

    /** Extra sections an older backup does not carry; kept as-is. */
    val missingExtras: List<BackupSection>
        get() =
            buildList {
                if (!hasSpeak) add(BackupSection.Speak)
                if (!hasCallDnd) add(BackupSection.CallDnd)
                if (!hasQuiet) add(BackupSection.Quiet)
                if (!hasIsland) add(BackupSection.Island)
            }

    val isComplete: Boolean
        get() = missingCore.isEmpty() && missingExtras.isEmpty()
}

/**
 * Reconciles db.json subscription items with the subscription
 * files in the archive. An item without its file cannot be
 * restored (the app would point at a missing rule file) and a
 * file without its item has nothing to attach to; both are
 * dropped and counted instead of silently kept or merged.
 */
data class BackupSubscriptionReconciliation(
    val keptIds: Set<Long>,
    val droppedItemIds: Set<Long>,
    val orphanFileIds: Set<Long>,
)

fun reconcileBackupSubscriptions(
    databaseIds: Collection<Long>,
    fileIds: Collection<Long>,
): BackupSubscriptionReconciliation {
    val database = databaseIds.toSet()
    val files = fileIds.toSet()
    return BackupSubscriptionReconciliation(
        keptIds = database intersect files,
        droppedItemIds = database - files,
        orphanFileIds = files - database,
    )
}
