package li.gkd.app.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import li.gkd.app.logging.LogUtils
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
 * Null section results mean the backup had no such section (old
 * backups); those sections are listed in [missingExtras] and keep
 * their current settings. [missingCore] lists core parts the backup
 * did not carry completely, also kept as-is.
 */
data class BackupImportResult(
    val skippedConfigs: Int,
    val speakResult: BackupSectionResult? = null,
    val callDndResult: BackupSectionResult? = null,
    val quietResult: BackupSectionResult? = null,
    val islandResult: BackupSectionResult? = null,
    val missingCore: List<BackupSection> = emptyList(),
    val missingExtras: List<BackupSection> = emptyList(),
    /** Sections the automatic pre-import backup could not capture. */
    val preImportBackupFailedSections: List<BackupSection> = emptyList(),
) {
    val hasPartialFailure: Boolean
        get() =
            missingCore.isNotEmpty() ||
                missingExtras.isNotEmpty() ||
                preImportBackupFailedSections.isNotEmpty() ||
                skippedConfigs > 0 ||
                speakResult != null && speakResult != BackupSectionResult.Restored ||
                callDndResult != null && callDndResult != BackupSectionResult.Restored ||
                quietResult != null && quietResult != BackupSectionResult.Restored ||
                islandResult != null && islandResult != BackupSectionResult.Restored
}

/**
 * Outcome of one backup export. [failedSections] names sections
 * that exist on this platform but could not be exported; the
 * archive simply does not contain them, so the user must be told
 * instead of hearing a plain success.
 */
data class BackupExportResult(
    val file: File,
    val failedSections: List<BackupSection> = emptyList(),
)

private data class PreparedBackup(
    val contents: BackupContents,
    val dbData: SubscriptionConfigSnapshot?,
    val storeEntries: Map<String, String>,
    val subscriptions: List<RawSubscription>,
    val skippedConfigs: Int,
    // Extra sections (reading / call do-not-disturb / carrier
    // quiet / island). Null in old backups: those sections keep
    // their current settings and are reported as not restored.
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

    suspend fun exportData(): File = exportDataWithReport().file

    suspend fun exportDataWithReport(): BackupExportResult =
        mutationMutex.withLock {
            withContext(Dispatchers.IO) { exportLocked() }
        }

    /** Caller must hold [mutationMutex] and run on an IO dispatcher. */
    private suspend fun exportLocked(): BackupExportResult {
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
            // One archive, five blocks: skip-ads above, plus
            // notification reading, call do-not-disturb, carrier
            // quiet and Dust Island here. A section that fails to
            // export is named in the result, never silently
            // omitted behind a plain success.
            val failedSections = mutableListOf<BackupSection>()
            fun extraSection(
                section: BackupSection,
                filename: String,
                export: () -> String?,
            ) {
                val text =
                    try {
                        export()
                    } catch (e: Exception) {
                        LogUtils.d("export $filename backup failed", e)
                        failedSections += section
                        null
                    }
                if (text == null) {
                    if (backupExtrasExistOnPlatform() &&
                        section !in failedSections
                    ) {
                        failedSections += section
                    }
                } else {
                    tempDir.resolve(filename).writeText(text)
                }
            }
            extraSection(BackupSection.Speak, "speak.json", ::exportSpeakBackup)
            extraSection(BackupSection.CallDnd, "calldnd.json", ::exportCallDndBackup)
            extraSection(BackupSection.Quiet, "quiet.json", ::exportQuietBackup)
            extraSection(BackupSection.Island, "island.json", ::exportIslandBackup)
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
                return BackupExportResult(file, failedSections)
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Imports after [confirm] approves the judged contents; the
     * callback runs before anything changes, so cancelling there
     * leaves every setting untouched. Returns null when cancelled.
     * Before applying, the current settings are backed up to a
     * single private slot (overwritten each import, never piling
     * up) so the import can be rolled back from the backup dialog.
     */
    suspend fun importData(
        source: FileSource,
        confirm: suspend (BackupContents) -> Boolean = { true },
    ): BackupImportResult? = importData({ openFileSource(source) }, confirm)

    suspend fun importData(
        open: () -> InputStream,
        confirm: suspend (BackupContents) -> Boolean = { true },
    ): BackupImportResult? = mutationMutex.withLock {
        withContext(Dispatchers.IO) {
            val tempDir = StorageMaintenance.temporaryDirectory(storage)
            try {
                val zipFile = tempDir.resolve("file.zip")
                val unzipDir = tempDir.resolve("unzip")
                BackupArchiveReader.extract(open, zipFile, unzipDir)
                zipFile.delete()

                val prepared = prepareBackup(resolveBackupRoot(unzipDir))
                if (!prepared.contents.isRecognizable) {
                    // An empty zip or some other app's zip must
                    // never report as a successful import.
                    throw StorageException(BackupIssue.NotABackup)
                }
                if (!confirm(prepared.contents)) return@withContext null
                val preImportFailed = savePreImportBackup()
                applyPreparedBackup(prepared)
                    .copy(preImportBackupFailedSections = preImportFailed)
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }

    fun hasPreImportBackup(): Boolean = preImportBackupFile().isFile

    /** Rolls back to the automatic backup taken before the last import. */
    suspend fun importPreImportBackup(
        confirm: suspend (BackupContents) -> Boolean = { true },
    ): BackupImportResult? {
        val file = preImportBackupFile()
        if (!file.isFile) throw StorageException(BackupIssue.NotABackup)
        // Importing the rollback slot first re-backs-up the current
        // state into the same slot, so rollback itself is undoable.
        // Read the bytes first: the slot is overwritten mid-import.
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        return importData({ bytes.inputStream() }, confirm)
    }

    private fun preImportBackupFile(): File =
        storage.privateStore.resolve("pre-import-backup.zip")

    /**
     * Exports the current state into the single rollback slot.
     * Caller must hold [mutationMutex]. A total failure aborts the
     * import: applying without a way back is worse than not
     * importing. Section failures are reported in the result.
     */
    private suspend fun savePreImportBackup(): List<BackupSection> {
        val exported = exportLocked()
        try {
            val target = preImportBackupFile()
            val staged =
                Files.createTempFile(
                    target.parentFile.toPath(),
                    "pre-import-",
                    ".tmp",
                ).toFile()
            try {
                exported.file.inputStream().use { input ->
                    staged.outputStream().use { output -> input.copyTo(output) }
                }
                Files.move(
                    staged.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                staged.delete()
            }
            return exported.failedSections
        } finally {
            exported.file.delete()
        }
    }

    private suspend fun applyPreparedBackup(
        prepared: PreparedBackup,
    ): BackupImportResult {
        val skipped = applySkipAdsBackup(prepared)
        // Extra sections restore after the skip-ads part succeeds;
        // each guards itself, so a bad section cannot fail the import,
        // but its result is carried back and reported to the user.
        // Each import suspends until its values are persisted.
        return BackupImportResult(
            skippedConfigs = skipped,
            speakResult = prepared.speakBackup?.let { importSpeakBackup(it) },
            callDndResult = prepared.callDndBackup?.let { importCallDndBackup(it) },
            quietResult = prepared.quietBackup?.let { importQuietBackup(it) },
            islandResult = prepared.islandBackup?.let { importIslandBackup(it) },
            missingCore = prepared.contents.missingCore,
            missingExtras = prepared.contents.missingExtras,
        )
    }

    private suspend fun applySkipAdsBackup(prepared: PreparedBackup): Int {
        if (prepared.dbData == null && prepared.storeEntries.isEmpty()) {
            return prepared.skippedConfigs
        }
        return SubscriptionRepository.withBackupTransaction(
            prepared.subscriptions,
        ) { subscriptions ->
            // Every file this restore may touch, including orphan
            // subscription files left by older restores, so a
            // failure can put all of them back.
            val onDiskIds =
                if (prepared.dbData != null) {
                    storage.subscription
                        .listFiles()
                        .orEmpty()
                        .mapNotNull { file ->
                            file.name
                                .removeSuffix(".json")
                                .toLongOrNull()
                                ?.takeIf { file.name.endsWith(".json") }
                        }
                } else {
                    emptyList()
                }
            val previousIds = Db.subsItemDao.queryAll().map { it.id }
            val touchedIds =
                (previousIds + onDiskIds + subscriptions.map { it.id }).distinct()
            val previousFiles = touchedIds.associateWith { id ->
                SubscriptionRepository.files.readBytes(id)
            }
            SettingsRepository.withBackupRestore(prepared.storeEntries) {
                try {
                    Db.withTransaction {
                        // Restore, not merge: rows and files the
                        // backup does not carry are removed, so
                        // switches deleted since the backup was
                        // made do not come back. A missing db.json
                        // keeps the current subscriptions instead
                        // and is reported as a partial import.
                        prepared.dbData?.let { SubscriptionConfigStore.restore(it) }
                        subscriptions.forEach { SubscriptionPersistence.save(it) }
                        if (prepared.dbData != null) {
                            val keptIds = subscriptions.mapTo(mutableSetOf()) { it.id }
                            touchedIds
                                .filter { it !in keptIds }
                                .forEach { SubscriptionRepository.files.delete(it) }
                        }
                        prepared.skippedConfigs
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
    }

    /**
     * A backup re-zipped inside a folder (the whole folder zipped
     * instead of its contents) still imports: when the root has
     * nothing recognizable and exactly one top-level folder does,
     * that folder is the backup root.
     */
    private fun resolveBackupRoot(unzipDir: File): File {
        fun recognizable(dir: File): Boolean =
            dir.resolve("db.json").isFile ||
                dir.resolve("store").isDirectory ||
                dir.resolve("subscription").exists() ||
                dir.resolve("speak.json").isFile ||
                dir.resolve("calldnd.json").isFile ||
                dir.resolve("quiet.json").isFile ||
                dir.resolve("island.json").isFile
        if (recognizable(unzipDir)) return unzipDir
        val candidates =
            unzipDir
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory && recognizable(it) }
        return candidates.singleOrNull() ?: unzipDir
    }

    private suspend fun prepareBackup(unzipDir: File): PreparedBackup =
        withContext(Dispatchers.IO) {
            val dbFile = unzipDir.resolve("db.json")
            val dbText =
                if (dbFile.exists() && dbFile.isFile) {
                    dbFile.readText().takeIf { it.isNotBlank() }
                } else {
                    null
                }
            // A db.json with none of the known keys (an empty
            // object, another app's file) is not a statement that
            // there are no subscriptions; treat the section as
            // missing instead of wiping the current ones.
            val dbData =
                if (dbText != null && hasKnownDatabaseKeys(dbText)) {
                    withContext(Dispatchers.Default) {
                        BackupFormat.decode(dbText).toSnapshot()
                    }
                } else {
                    null
                }
            val storeEntries =
                SettingsRepository.backupFilenames.mapNotNull { filename ->
                    val file = unzipDir.resolve("store/$filename")
                    if (!file.exists() || !file.isFile) return@mapNotNull null
                    // 空名单/空对象是自家导出的合法编码（名单为空、
                    // 悬浮位置为空），算 present 并照常还原清零，
                    // 不能判不完整更不能保留现状合并。
                    filename to file.readText()
                }
            SettingsRepository.validateBackupEntries(storeEntries.toMap())
            val subsDir = unzipDir.resolve("subscription")
            val hasSubscriptionDir = subsDir.isDirectory
            val subscriptions =
                if (!Files.notExists(subsDir.toPath())) {
                    (subsDir.listFiles { file ->
                            file.isFile && file.name.endsWith(".json")
                        } ?: throw IOException("Cannot list directory: $subsDir"))
                        .sortedBy { it.name }
                        // A blank subscription file pairs with
                        // nothing; reconciliation drops its item
                        // and counts it instead of failing the
                        // whole import on a decode error.
                        .filter { it.readText().isNotBlank() }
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
            val speakBackup = extraSection("speak.json")
            val callDndBackup = extraSection("calldnd.json")
            val quietBackup = extraSection("quiet.json")
            val islandBackup = extraSection("island.json")
            val effectiveDbData = if (hasSubscriptionDir) dbData else null
            val contents =
                BackupContents(
                    hasDatabase = effectiveDbData != null,
                    storeFilesPresent = storeEntries.size,
                    storeFilesExpected = SettingsRepository.backupFilenames.size,
                    hasSubscriptionDir = hasSubscriptionDir,
                    subscriptionFileCount = subscriptions.size,
                    hasSpeak = speakBackup != null,
                    hasCallDnd = callDndBackup != null,
                    hasQuiet = quietBackup != null,
                    hasIsland = islandBackup != null,
                )
            // Subscription items and files must agree; whatever
            // does not pair up is dropped and counted, and configs
            // pointing at dropped subscriptions go with them.
            var skippedConfigs = 0
            var keptSubscriptions = subscriptions
            var keptDbData = effectiveDbData
            if (effectiveDbData != null) {
                val dbData = effectiveDbData
                val reconciliation =
                    reconcileBackupSubscriptions(
                        dbData.subsItems.map { it.id },
                        subscriptions.map { it.id },
                    )
                skippedConfigs +=
                    reconciliation.droppedItemIds.size +
                        reconciliation.orphanFileIds.size
                keptSubscriptions =
                    subscriptions.filter { it.id in reconciliation.keptIds }
                fun <T> keptConfigs(
                    configs: List<T>,
                    subsId: (T) -> Long,
                ): List<T> {
                    val kept = configs.filter { subsId(it) in reconciliation.keptIds }
                    skippedConfigs += configs.size - kept.size
                    return kept
                }
                keptDbData =
                    dbData.copy(
                        subsItems =
                            dbData.subsItems.filter {
                                it.id in reconciliation.keptIds
                            },
                        appConfigs = keptConfigs(dbData.appConfigs) { it.subsId },
                        categoryConfigs =
                            keptConfigs(dbData.categoryConfigs) { it.subsId },
                        appGroupConfigs =
                            keptConfigs(dbData.appGroupConfigs) { it.subsId },
                        globalGroupConfigs =
                            keptConfigs(dbData.globalGroupConfigs) { it.subsId },
                    )
            } else {
                // Files without db.json have nothing to attach to.
                keptSubscriptions = emptyList()
            }
            PreparedBackup(
                contents = contents,
                dbData = keptDbData,
                storeEntries = preserveTransientSettings(storeEntries.toMap()),
                subscriptions = keptSubscriptions,
                skippedConfigs = skippedConfigs,
                speakBackup = speakBackup,
                callDndBackup = callDndBackup,
                quietBackup = quietBackup,
                islandBackup = islandBackup,
            )
        }

    private fun hasKnownDatabaseKeys(text: String): Boolean {
        val root =
            runCatching { transientJson.parseToJsonElement(text).jsonObject }
                .getOrNull() ?: return true
        val knownKeys =
            setOf(
                "formatVersion",
                "subsItems",
                "subsConfigs",
                "appConfigs",
                "categoryConfigs",
                "appGroupConfigs",
                "globalGroupConfigs",
            )
        return root.keys.any { it in knownKeys }
    }

    private fun isEmptyJsonObject(text: String): Boolean =
        runCatching {
            transientJson.parseToJsonElement(text).jsonObject.isEmpty()
        }.getOrDefault(false)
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
