package li.gkd.app.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import li.gkd.app.META
import li.gkd.app.backup.BackupManager
import li.gkd.app.error.displayMessage
import li.gkd.app.network.AppLinks
import li.gkd.app.network.NewVersion
import li.gkd.app.network.UpdateClient
import li.gkd.app.network.isNetworkRequestAllowed
import li.gkd.app.network.logNetworkFailure
import li.gkd.app.platform.PackageInstallCapability
import li.gkd.app.platform.PlatformResult
import li.gkd.app.platform.installPackagePrivileged
import li.gkd.app.platform.privilegedPackageInstallCapability
import li.gkd.app.platform.requestPackageInstall
import li.gkd.app.resources.*
import li.gkd.app.settings.FileSettingsStorage
import li.gkd.app.storage.FileExports
import li.gkd.app.storage.StorageMaintenance
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.canSaveToDownloadsWithoutPermissionRequest
import li.gkd.app.storage.saveToDownloads
import li.gkd.app.ui.component.GkAlertDialog
import li.gkd.app.ui.component.GkUpgradeDialogs
import li.gkd.app.ui.component.UpdateDownloadState
import li.gkd.app.ui.component.UpdateInstallState
import li.gkd.app.ui.home.importAppBackup
import li.gkd.app.ui.home.saveAppBackup
import li.gkd.app.ui.home.shareAppBackup
import li.gkd.app.ui.page.BackupDialog
import li.gkd.app.ui.page.GkBackupDialogs
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** App-owned update workflow; only package installation belongs to the platform. */
class UpdateStatus(
    private val scope: CoroutineScope,
) {
    private val storage by lazy { FileSettingsStorage(appStorage().store) }
    private val directory
        get() = appStorage().sharedCache

    val checkUpdatingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)
    private val newVersion = MutableStateFlow<NewVersion?>(null)
    // 手动检查无新版时要弹的当前版本说明：null 不弹，空字符串只显示版本号
    private val currentVersionDesc = MutableStateFlow<String?>(null)
    private val downloadStatus = MutableStateFlow<UpdateDownloadState?>(null)
    private var downloadJob: Job? = null
    private var downloaded: File? = null
    private var downloadedVersion: NewVersion? = null
    private var manualBackupSaved = false
    private val installState = MutableStateFlow<UpdateInstallState>(UpdateInstallState.Idle)
    private val installCapability = privilegedPackageInstallCapability()

    private var versionUrl = ""

    /**
     * 上次自动/手动检查的时间，落盘保存：只放内存里进程一重启就归零，
     * 每次冷启动都会判定可查、每次都联网查一次。
     */
    private var lastCheckTime: Long = readLastCheckTime()

    private fun readLastCheckTime(): Long =
        runCatching { storage.read("last_update_check_time.txt")?.trim()?.toLong() }
            .getOrNull()
            ?: 0L

    private suspend fun persistLastCheckTime(value: Long) {
        withContext(Dispatchers.IO) {
            runCatching {
                storage.writeAtomically("last_update_check_time.txt", value.toString())
            }
        }
    }

    private val ignoreMutex = Mutex()

    private fun readIgnored(): Set<Int> =
        storage
            .read("ignore_version_list.json")
            ?.let { Json.decodeFromString<Set<Int>>(it) }
            .orEmpty()

    // 稍后提示：versionCode -> 到期时间（毫秒），到期前自动检查不弹这个版本
    private fun readSnoozed(): Map<Int, Long> =
        runCatching {
            storage
                .read("update_snooze.json")
                ?.let { Json.decodeFromString<Map<Int, Long>>(it) }
        }
            .getOrNull()
            .orEmpty()

    val canRecheck
        get() = System.currentTimeMillis() - lastCheckTime > 86_400_000L

    fun checkUpdate(manual: Boolean = false) {
        if (checkUpdatingFlow.value) return
        checkUpdatingFlow.value = true
        scope.launch {
            try {
                lastCheckTime = System.currentTimeMillis()
                persistLastCheckTime(lastCheckTime)
                val (ignored, snoozed) =
                    if (manual) emptySet<Int>() to emptyMap<Int, Long>()
                    else
                        ignoreMutex.withLock {
                            withContext(Dispatchers.IO) { readIgnored() to readSnoozed() }
                        }
                if (!isNetworkRequestAllowed()) {
                    if (manual) ToastUtils.show(getString(Res.string.network_unavailable))
                    return@launch
                }
                val url = AppLinks.StableUpdate
                val result = withContext(Dispatchers.IO) { UpdateClient.fetch(url) }
                if (result.versionCode <= META.versionCode) {
                    if (manual) {
                        // 显示当前这版的更新内容：优先清单里当前版条目，
                        // 没有就退回清单最新一条，再没有只显示版本号
                        currentVersionDesc.value =
                            result.versionLogs.firstOrNull { it.code == META.versionCode }?.desc
                                ?: result.versionLogs.maxByOrNull { it.code }?.desc
                                ?: ""
                    }
                } else if (manual || result.versionCode !in ignored) {
                    val snoozeUntil = snoozed[result.versionCode] ?: 0L
                    if (!manual && System.currentTimeMillis() < snoozeUntil) {
                        // 稍后未到期不弹；把下次可查时间对齐到到期时刻，
                        // 免得 24 小时节流把提醒再推迟一整天
                        lastCheckTime = snoozeUntil - 86_400_000L
                        persistLastCheckTime(lastCheckTime)
                    } else {
                        versionUrl = url
                        manualBackupSaved = false
                        newVersion.value = result
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logNetworkFailure("Update check failed", e)
                if (manual) ToastUtils.show(e.displayMessage())
            } finally {
                checkUpdatingFlow.value = false
            }
        }
    }

    private fun startDownload(version: NewVersion) {
        if (installState.value is UpdateInstallState.Active) return
        if (downloadJob?.isActive == true) return
        newVersion.value = null
        downloadStatus.value = UpdateDownloadState.Loading(0f)
        downloaded = null
        downloadedVersion = null
        installState.value = UpdateInstallState.Idle
        val file = directory.resolve("gkd-v${version.versionCode}.apk")
        downloadJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    directory.mkdirs()
                    val transfer = currentCoroutineContext()
                    UpdateClient.download(
                        URI(versionUrl).resolve(version.downloadUrl).toString(),
                        file,
                        version.fileSize,
                    ) {
                        if (transfer.isActive)
                            downloadStatus.value = UpdateDownloadState.Loading(it.coerceIn(0f, 1f))
                    }
                }
                ensureActive()
                downloaded = file
                downloadedVersion = version
                downloadStatus.value = UpdateDownloadState.Success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                downloadStatus.value = UpdateDownloadState.Failure(e)
            } finally {
                if (downloaded == null)
                    withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            }
        }
    }

    private fun ignoreVersion() {
        val version = newVersion.value ?: return
        scope.launch {
            try {
                ignoreMutex.withLock {
                    withContext(Dispatchers.IO) {
                        val next = readIgnored() + version.versionCode
                        storage.writeAtomically(
                            "ignore_version_list.json",
                            Json.encodeToString(next),
                        )
                    }
                    if (newVersion.value == version) newVersion.value = null
                    ToastUtils.show(getString(Res.string.update_version_ignored))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToastUtils.show(e.displayMessage())
            }
        }
    }

    private fun snoozeVersion() {
        val version = newVersion.value ?: return
        // 先关框再落盘，落盘失败也不卡住界面
        newVersion.value = null
        scope.launch {
            try {
                ignoreMutex.withLock {
                    withContext(Dispatchers.IO) {
                        val next =
                            readSnoozed().filterKeys { it > META.versionCode } +
                                (version.versionCode to
                                    System.currentTimeMillis() + 86_400_000L)
                        storage.writeAtomically(
                            "update_snooze.json",
                            Json.encodeToString(next),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logNetworkFailure("Update snooze save failed", e)
            }
        }
    }

    private fun install(host: UiHost, privileged: Boolean) {
        if (installState.value is UpdateInstallState.Active) return
        val file = downloaded ?: return
        val version = downloadedVersion ?: return
        installState.value = UpdateInstallState.Active
        scope.launch {
            try {
                if (!manualBackupSaved && canSaveToDownloadsWithoutPermissionRequest()) {
                    try {
                        FileExports.withTemporaryFile(
                            create = BackupManager::exportData,
                            delete = { StorageMaintenance.deleteSharedFile(appStorage(), it) },
                            consume = { backup ->
                                when (val saved = saveToDownloads(backup)) {
                                    is PlatformResult.Success -> {
                                        ToastUtils.show(
                                            getString(
                                                Res.string.file_saved_to_downloads,
                                                saved.value,
                                            ),
                                        )
                                    }
                                    PlatformResult.Unsupported -> Unit
                                }
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Backup failure must not prevent installing the update.
                    }
                }
                val result =
                    if (privileged) {
                        installPackagePrivileged(file, version.versionCode, host)
                    } else {
                        requestPackageInstall(file)
                    }
                when (result) {
                    is PlatformResult.Success ->
                        installState.value =
                            if (privileged) UpdateInstallState.Success else UpdateInstallState.Idle
                    PlatformResult.Unsupported -> {
                        installState.value = UpdateInstallState.Idle
                        ToastUtils.show(getString(Res.string.platform_action_unsupported))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                installState.value = UpdateInstallState.Failure(e)
            }
        }
    }

    @Composable
    fun UpgradeDialog() {
        val host = LocalUiHost.current
        val version by newVersion.collectAsStateWithLifecycle()
        var backupDialog by remember(version) { mutableStateOf<BackupDialog?>(null) }
        val status by downloadStatus.collectAsStateWithLifecycle()
        val installation by installState.collectAsStateWithLifecycle()
        val capability by
            installCapability.collectAsStateWithLifecycle(PackageInstallCapability.Checking)
        val versionDesc = version?.let { value ->
            val logs = value.versionLogs.takeWhile { it.code > META.versionCode }
            when {
                logs.size > 1 -> logs.joinToString("\n\n") { "v${it.name}\n${it.desc}" }
                logs.isNotEmpty() -> logs.first().desc
                else -> ""
            }
                .trimEnd()
        }
        val currentDesc by currentVersionDesc.collectAsStateWithLifecycle()
        currentDesc?.let { desc ->
            GkAlertDialog(
                onDismissRequest = { currentVersionDesc.value = null },
                title = { Text(stringResource(Res.string.update_latest_title)) },
                text = {
                    Column(
                        modifier =
                            Modifier.fillMaxWidth()
                                .heightIn(max = 400.dp)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    Res.string.update_current_version,
                                    META.versionName,
                                ),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (desc.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(desc)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { currentVersionDesc.value = null }) {
                        Text(stringResource(Res.string.action_got_it))
                    }
                },
            )
        }
        GkUpgradeDialogs(
            versionName = version?.versionName,
            versionDesc = versionDesc,
            downloadStatus = status,
            onDownload = { version?.let(::startDownload) },
            onIgnore = ::ignoreVersion,
            onSnooze = ::snoozeVersion,
            onCancelDownload = {
                downloadJob?.cancel()
                downloadStatus.value =
                    UpdateDownloadState.Failure(Exception(Res.string.download_abort.getSync()))
            },
            onDismissDownload = { downloadStatus.value = null },
            installCapability = capability,
            installState = installation,
            downloadedVersion = downloadedVersion?.versionName,
            onInternalInstall = { install(host, privileged = true) },
            onInstall = { install(host, privileged = false) },
        )
        GkBackupDialogs(
            dialog = backupDialog,
            onDismiss = { backupDialog = null },
            onExport = { backupDialog = BackupDialog.Export },
            onImport = host::importAppBackup,
            onShare = host::shareAppBackup,
            onSaveDownloads = {
                host.saveAppBackup {
                    manualBackupSaved = true
                }
            },
        )
    }
}
