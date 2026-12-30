package li.gkd.app.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SettingsStore
import li.gkd.app.storage.BackupIssue
import li.gkd.app.storage.ExportFileNames
import li.gkd.app.storage.FileSource
import li.gkd.app.storage.StorageException
import li.gkd.app.storage.StorageMaintenance
import li.gkd.app.storage.ZipArchive
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.openFileSource
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.subscription.SubscriptionJson
import li.gkd.app.subscription.SubscriptionPersistence
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.db.Db
import li.gkd.db.SubscriptionConfigSnapshot
import li.gkd.db.SubscriptionConfigStore

/**
 * Outcome of one backup import. The skip-ads part either applies or the
 * import throws; the extra sections report their own result so a failed
 * or partial section never hides behind a plain success message.
 * Null section results mean the backup had no such section (old backups).
 */
data class BackupImportResult(
    val skippedConfigs: Int,
    val speakResult: BackupSectionResult? = null,
    val callDndResult: BackupSectionResult? = null,
    val quietResult: BackupSectionResult? = null,
    val islandResult: BackupSectionResult? = null,
) {
    val hasPartialFailure: Boolean
        get() =
            speakResult != null && speakResult != BackupSectionResult.Restored ||
                callDndResult != null && callDndResult != BackupSectionResult.Restored ||
                quietResult != null && quietResult != BackupSectionResult.Restored ||
                islandResult != null && islandResult != BackupSectionResult.Restored
}

private data class PreparedBackup(
    val dbData: SubscriptionConfigSnapshot?,
    val storeEntries: Map<String, String>,
    val subscriptions: List<RawSubscription>,
    // Extra sections (reading / call do-not-disturb / carrier
    // quiet). Null in old backups: those sections are skipped,
    // never an error.
    val speakBackup: String?,
    val callDndBackup: String?,
    val quietBackup: String?,
    val islandBackup: String?,
)

object BackupManager {
    private val storage
        get() = appStorage()

    private val json
        get() = SubscriptionJson.json

    private val mutationMutex = Mutex()

    suspend fun exportData(): File = mutationMutex.withLock {
        withContext(Dispatchers.IO) {
            val tempDir = StorageMaintenance.temporaryDirectory(storage)
            try {
                val subscriptionBackup = SubscriptionRepository.captureBackup()
                tempDir.resolve("store").run {
                    mkdir()
                    stripTransientSettings(SettingsRepository.exportBackupEntries())
                        .forEach { (filename, text) ->
                            resolve(filename).writeText(text)
                        }
                }
                tempDir
                    .resolve("db.json")
                    .writeText(
                        BackupFormat.encode(
                            BackupDatabaseData.fromSnapshot(subscriptionBackup.configuration),
                        ),
                    )
                // One archive, four blocks: skip-ads above, plus
                // notification reading, call do-not-disturb and
                // carrier quiet here.
                exportSpeakBackup()?.let { text ->
                    tempDir.resolve("speak.json").writeText(text)
                }
                exportCallDndBackup()?.let { text ->
                    tempDir.resolve("calldnd.json").writeText(text)
                }
                exportQuietBackup()?.let { text ->
                    tempDir.resolve("quiet.json").writeText(text)
                }
                exportIslandBackup()?.let { text ->
                    tempDir.resolve("island.json").writeText(text)
                }
                tempDir.resolve("subscription").run {
                    mkdir()
                    subscriptionBackup.subscriptions.forEach { subs ->
                        resolve("${subs.id}.json").writeText(json.encodeToString(subs))
                    }
                }
                val file =
                    ExportFileNames.reserve(
                        storage.sharedCache,
                        "gkd-backup-${ExportFileNames.timestamp(System.currentTimeMillis())}",
                        "zip",
                    )
                try {
                    val files =
                        tempDir.listFiles() ?: throw IOException("Cannot list directory: $tempDir")
                    ZipArchive.zipFiles(files.toList(), file)
                    file
                } catch (e: Throwable) {
                    file.delete()
                    throw e
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }

    suspend fun importData(source: FileSource): BackupImportResult =
        importData { openFileSource(source) }

    suspend fun importData(open: () -> InputStream) = mutationMutex.withLock {
        withContext(Dispatchers.IO) {
            val tempDir = StorageMaintenance.temporaryDirectory(storage)
            try {
                val zipFile = tempDir.resolve("file.zip")
                val unzipDir = tempDir.resolve("unzip")
                BackupArchiveReader.extract(open, zipFile, unzipDir)
                zipFile.delete()

                val prepared = prepareBackup(unzipDir)
                applyPreparedBackup(prepared)
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }

    private suspend fun applyPreparedBackup(
        prepared: PreparedBackup,
    ): BackupImportResult {
        val skipped = applySkipAdsBackup(prepared)
        // Extra sections restore after the skip-ads part succeeds;
        // each guards itself, so a bad section cannot fail the import,
        // but its result is carried back and reported to the user.
        return BackupImportResult(
            skippedConfigs = skipped,
            speakResult = prepared.speakBackup?.let { importSpeakBackup(it) },
            callDndResult = prepared.callDndBackup?.let { importCallDndBackup(it) },
            quietResult = prepared.quietBackup?.let { importQuietBackup(it) },
            islandResult = prepared.islandBackup?.let { importIslandBackup(it) },
        )
    }

    private suspend fun applySkipAdsBackup(prepared: PreparedBackup): Int =
        SubscriptionRepository.withBackupTransaction(prepared.subscriptions) { subscriptions ->
            val previousFiles = subscriptions.associate { subscription ->
                subscription.id to SubscriptionRepository.files.readBytes(subscription.id)
            }
            SettingsRepository.withBackupRestore(prepared.storeEntries) {
                try {
                    Db.withTransaction {
                        val skipped =
                            prepared.dbData?.let { SubscriptionConfigStore.merge(it) } ?: 0
                        subscriptions.forEach { SubscriptionPersistence.save(it) }
                        skipped
                    }
                } catch (error: Throwable) {
                    previousFiles.forEach { (id, bytes) ->
                        runCatching { SubscriptionRepository.files.restore(id, bytes) }
                            .exceptionOrNull()
                            ?.let(error::addSuppressed)
                    }
                    throw error
                }
            }
        }

    private suspend fun prepareBackup(unzipDir: File): PreparedBackup =
        withContext(Dispatchers.IO) {
            val dbFile = unzipDir.resolve("db.json")
            val dbData =
                if (dbFile.exists() && dbFile.isFile) {
                    val text = dbFile.readText()
                    withContext(Dispatchers.Default) {
                        BackupFormat.decode(text).toSnapshot()
                    }
                } else {
                    null
                }
            val storeEntries =
                SettingsRepository.backupFilenames.mapNotNull { filename ->
                    val file = unzipDir.resolve("store/$filename")
                    if (!file.exists() || !file.isFile) return@mapNotNull null
                    filename to file.readText()
                }
            val subsDir = unzipDir.resolve("subscription")
            val subscriptions =
                if (!Files.notExists(subsDir.toPath())) {
                    (subsDir.listFiles { file ->
                            file.isFile && file.name.endsWith(".json")
                        } ?: throw IOException("Cannot list directory: $subsDir"))
                        .sortedBy { it.name }
                        .map { file ->
                            val fileId =
                                file.nameWithoutExtension.toLongOrNull()
                                    ?: throw StorageException(
                                        BackupIssue.SubscriptionInvalidFilename,
                                        file.name,
                                    )
                            val text = file.readText()
                            withContext(Dispatchers.Default) {
                                    json.decodeFromString<RawSubscription>(text)
                                }
                                .also { subscription ->
                                    if (subscription.id != fileId) {
                                        throw StorageException(
                                            BackupIssue.SubscriptionFileIdMismatch,
                                            fileId,
                                            subscription.id,
                                        )
                                    }
                                }
                        }
                        .also { list ->
                            if (list.map { it.id }.distinct().size != list.size) {
                                throw StorageException(BackupIssue.DuplicateSubscriptionId)
                            }
                        }
                } else {
                    emptyList()
                }
            fun extraSection(name: String): String? {
                val file = unzipDir.resolve(name)
                return if (file.exists() && file.isFile) file.readText() else null
            }
            PreparedBackup(
                dbData = dbData,
                storeEntries = preserveTransientSettings(storeEntries.toMap()),
                subscriptions = subscriptions,
                speakBackup = extraSection("speak.json"),
                callDndBackup = extraSection("calldnd.json"),
                quietBackup = extraSection("quiet.json"),
                islandBackup = extraSection("island.json"),
            )
        }
}

/**
 * Device-local runtime state that lives in the settings file but is not
 * a user setting: accessibility-killed counters/notices, the last
 * subscription-check time, and the one-time setup-guide flag. Backups
 * neither carry it nor overwrite the current device's values with it,
 * so restoring an old backup cannot resurrect a stale killed state or
 * re-arm a notice that already showed.
 */
private val transientSettingsKeys =
    setOf(
        "a11yExternalCloseCount",
        "a11yExternalCloseLastAt",
        "a11yKilledBySystem",
        "a11yKilledNoticeShown",
        "a11yKilledNoticePending",
        "a11yKilledNoticeSwitched",
        "a11yKilledBySource",
        "lastSubsUpdateSuccessAt",
        "setupGuideAutoShown",
    )

// SettingsRepository's settings file name inside the backup store folder.
private const val SETTINGS_BACKUP_FILENAME = "store.json"

private val transientJson = Json { ignoreUnknownKeys = true }

private fun stripTransientSettings(entries: Map<String, String>): Map<String, String> {
    val text = entries[SETTINGS_BACKUP_FILENAME] ?: return entries
    val cleaned =
        runCatching {
            val root = transientJson.parseToJsonElement(text).jsonObject
            JsonObject(root.filterKeys { it !in transientSettingsKeys }).toString()
        }.getOrNull() ?: return entries
    return entries + (SETTINGS_BACKUP_FILENAME to cleaned)
}

private fun preserveTransientSettings(
    entries: Map<String, String>,
): Map<String, String> {
    val text = entries[SETTINGS_BACKUP_FILENAME] ?: return entries
    val merged =
        runCatching {
            val root = transientJson.parseToJsonElement(text).jsonObject
            val current =
                transientJson
                    .encodeToJsonElement(
                        SettingsStore.serializer(),
                        SettingsRepository.settings.value,
                    )
                    .jsonObject
                    .filterKeys { it in transientSettingsKeys }
            JsonObject(
                root.filterKeys { it !in transientSettingsKeys } + current,
            ).toString()
        }.getOrNull() ?: return entries
    return entries + (SETTINGS_BACKUP_FILENAME to merged)
}
