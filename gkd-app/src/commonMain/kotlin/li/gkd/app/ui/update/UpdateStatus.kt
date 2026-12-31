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
import java.util.Calendar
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
import li.gkd.app.network.UpdateCheckPolicy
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
    // 设置页副标题用的真实检查状态：没查过不冒充已是最新
    val checkStateFlow: StateFlow<UpdateCheckState>
        field = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Unknown)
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

    private val ignoreMutex = Mutex()

    /**
     * A corrupt ignore list heals itself: it is rewritten empty
     * (the ignored version may prompt once more) instead of
     * failing every check and every ignore action forever.
     * Entries that can never prompt again are pruned on read.
     */
    private fun readIgnored(): Set<Int> {
        val text = storage.read("ignore_version_list.json")
        val parsed =
            UpdateCheckPolicy.parseIgnoredVersions(text, currentEffectiveCode)
        if (parsed == null) {
            runCatching {
                storage.writeAtomically("ignore_version_list.json", "[]")
            }
            return emptySet()
        }
        if (text != null && parsed !=
            runCatching { Json.decodeFromString<Set<Int>>(text) }.getOrNull()
        ) {
            runCatching {
                storage.writeAtomically(
                    "ignore_version_list.json",
                    Json.encodeToString(parsed),
                )
            }
        }
        return parsed
    }

    // 测试清单比 test 序号、正式清单比 versionCode，分开比不混：
    // 忽略/稍后键测试版用 900000+testCode，正式版用 versionCode，
    // 两套键不撞。测试构建同时查两份清单，正式构建绝不读测试清单。
    private val currentEffectiveCode: Int
        get() = if (META.isTestBuild) 900_000 + META.testCode else META.versionCode

    private fun effectiveCode(version: li.gkd.app.network.NewVersion): Int =
        if (version.testCode > 0) 900_000 + version.testCode else version.versionCode

    /** 这份清单是不是比当前装的更新：按清单种类分开比。 */
    private fun isNewer(version: li.gkd.app.network.NewVersion): Boolean =
        if (version.testCode > 0) {
            META.isTestBuild && version.testCode > META.testCode
        } else {
            version.versionCode > META.versionCode
        }

    // 稍后提示：versionCode -> 到期时间（毫秒），到期前自动检查不弹这个版本
    private fun readSnoozed(): Map<Int, Long> {
        val text = storage.read("update_snooze.json") ?: return emptyMap()
        val parsed =
            runCatching { Json.decodeFromString<Map<Int, Long>>(text) }
                .getOrNull()
        if (parsed == null) {
            // Same self-heal as the ignore list: a corrupt file
            // must not poison every later check.
            runCatching {
                storage.writeAtomically("update_snooze.json", "{}")
            }
            return emptyMap()
        }
        return parsed
    }

    // 自动检查每天中午 12 点后查一次：上次成功检查时间落盘，进程被杀重启也认
    private fun readLastCheckTime(): Long =
        storage.read("last_update_check_time.txt")?.trim()?.toLongOrNull() ?: 0L

    private fun writeLastCheckTime(time: Long) {
        storage.writeAtomically("last_update_check_time.txt", time.toString())
    }

    // 是否到了自动检查的点（设备本地时区）：
    // 从没查过（新装）第一次打开就查；之后每天 12:00 后、且今天还没成功查过才查；
    // 稍后提示刚到期、且到期点在上次检查之后时补查一次，免得被中午定点推迟到明天
    private fun autoCheckDue(now: Long, lastCheckTime: Long, snoozed: Map<Int, Long>): Boolean {
        if (lastCheckTime <= 0L) return true
        val snoozeExpiredAfterLastCheck =
            snoozed.any { (code, until) ->
                val newerKey = if (code > 900_000) {
                    code > currentEffectiveCode
                } else {
                    code > META.versionCode
                }
                newerKey && until in (lastCheckTime + 1)..now
            }
        if (snoozeExpiredAfterLastCheck) return true
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        if (cal.get(Calendar.HOUR_OF_DAY) < 12) return false
        val today = cal.get(Calendar.YEAR) to cal.get(Calendar.DAY_OF_YEAR)
        cal.timeInMillis = lastCheckTime
        val lastDay = cal.get(Calendar.YEAR) to cal.get(Calendar.DAY_OF_YEAR)
        return lastDay != today
    }

    fun checkUpdate(manual: Boolean = false) {
        if (checkUpdatingFlow.value) return
        checkUpdatingFlow.value = true
        val previousState = checkStateFlow.value
        checkStateFlow.value = UpdateCheckState.Checking
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val (ignored, snoozed) =
                    if (manual) emptySet<Int>() to emptyMap<Int, Long>()
                    else
                        ignoreMutex.withLock {
                            withContext(Dispatchers.IO) { readIgnored() to readSnoozed() }
                        }
                if (!manual) {
                    val lastCheckTime = withContext(Dispatchers.IO) { readLastCheckTime() }
                    if (!autoCheckDue(now, lastCheckTime, snoozed)) {
                        // 每天中午 12 点后查一次，手动检查不受限制；没真查不改状态
                        checkStateFlow.value = previousState
                        return@launch
                    }
                }
                if (!isNetworkRequestAllowed()) {
                    if (manual) {
                        checkStateFlow.value = UpdateCheckState.Failed
                        ToastUtils.show(getString(Res.string.network_unavailable))
                    } else {
                        checkStateFlow.value = previousState
                    }
                    return@launch
                }
                // 测试构建同时查测试清单和正式清单：正式版 versionCode
                // 超过当前就提示装正式版（下载正式包），否则才看测试版。
                // 正式构建只查正式清单，绝不读测试清单。
                // 一路查失败不拖垮另一路：另一路有新版照常提示；
                // 另一路说没新版不能证明已是最新，按失败/未知处理。
                val fetched = withContext(Dispatchers.IO) {
                    if (META.isTestBuild) {
                        suspend fun fetchOrNull(
                            urls: List<String>,
                        ): Result<UpdateClient.FetchLatestResult> = try {
                            Result.success(UpdateClient.fetchLatestDetailed(urls))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        val test = fetchOrNull(AppLinks.TestUpdateUrls)
                        val stable = fetchOrNull(AppLinks.StableUpdateUrls)
                        if (test.isFailure && stable.isFailure) {
                            throw test.exceptionOrNull()
                                ?: stable.exceptionOrNull()
                                ?: IllegalStateException("update check failed")
                        }
                        val partialError = when {
                            test.isFailure -> test.exceptionOrNull()
                            stable.isFailure -> stable.exceptionOrNull()
                            test.getOrNull()?.partialFailure == true ||
                                stable.getOrNull()?.partialFailure == true ->
                                IllegalStateException(
                                    "update check partially failed",
                                )
                            else -> null
                        }
                        Triple(
                            test.getOrNull()?.let { it.url to it.version },
                            stable.getOrNull()?.let { it.url to it.version },
                            partialError,
                        )
                    } else {
                        val stable =
                            UpdateClient.fetchLatestDetailed(
                                AppLinks.StableUpdateUrls,
                            )
                        Triple(
                            null,
                            stable.url to stable.version,
                            if (stable.partialFailure) {
                                IllegalStateException(
                                    "update check partially failed",
                                )
                            } else {
                                null
                            },
                        )
                    }
                }
                val (testFetched, stableFetched, partialError) = fetched
                // 正式版优先，但正式版被忽略/稍后时不连带挡测试版提示：
                // 先挑能弹的新版，都不能弹才退回第一个新版只报状态。
                fun promptable(version: NewVersion): Boolean =
                    manual || (effectiveCode(version) !in ignored &&
                        System.currentTimeMillis() >=
                        (snoozed[effectiveCode(version)] ?: 0L))
                val newerCandidates =
                    listOfNotNull(stableFetched, testFetched)
                        .filter { isNewer(it.second) }
                val chosen = newerCandidates.firstOrNull { promptable(it.second) }
                    ?: newerCandidates.firstOrNull()
                    ?: testFetched ?: stableFetched
                    ?: throw IllegalStateException("update check failed")
                val (url, result) = chosen
                if (!isNewer(result) && partialError != null) {
                    // 有一路失败或宽限内没等齐、已回来的没新版：
                    // 不能报已是最新，也不记检查时间锁一天，
                    // 下次切回前台重试；状态回到未知，不冒充
                    // 检查失败（毕竟有地址查成功了）。
                    logNetworkFailure(
                        "Update check partially failed",
                        partialError as? Exception
                            ?: IllegalStateException(partialError),
                    )
                    checkStateFlow.value = UpdateCheckState.Unknown
                    if (manual) {
                        ToastUtils.show(
                            getString(Res.string.update_check_incomplete),
                        )
                    }
                    return@launch
                }
                if (!manual && partialError == null) {
                    // 查完整才记时间；partial 不锁一天，断网没查成不记，下次切回前台重试。
                    // 稍后未到期也不回拨：到期后靠 autoCheckDue 的补查在当天弹出
                    withContext(Dispatchers.IO) { writeLastCheckTime(now) }
                }
                checkStateFlow.value =
                    if (!isNewer(result)) UpdateCheckState.Latest
                    else UpdateCheckState.Available(result.versionName)
                if (!isNewer(result)) {
                    if (manual) {
                        // 只显示清单里与当前版本对齐的那条说明：测试版按
                        // currentEffectiveCode（900000+test 序号）对，
                        // 正式版按 versionCode 对；没有对齐条目就只显示
                        // 版本号，不拿别的版本说明串版。
                        currentVersionDesc.value =
                            result.versionLogs
                                .firstOrNull { it.code == currentEffectiveCode }
                                ?.desc ?: ""
                    }
                } else if (promptable(result)) {
                    versionUrl = url
                    manualBackupSaved = false
                    newVersion.value = result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logNetworkFailure("Update check failed", e)
                checkStateFlow.value = UpdateCheckState.Failed
                if (manual) ToastUtils.show(e.displayMessage())
            } finally {
                checkUpdatingFlow.value = false
            }
        }
    }

    private var lastDownloadVersion: NewVersion? = null

    private fun startDownload(version: NewVersion) {
        if (installState.value is UpdateInstallState.Active) return
        if (downloadJob?.isActive == true) return
        lastDownloadVersion = version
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
                    // 国内备用地址优先（jsDelivr 三个镜像域名同路径依次换），
                    // GitHub 直连兜底；任一失败自动换下一个
                    val urls =
                        version.mirrorDownloadUrl
                            ?.let { AppLinks.jsDelivrVariants(it) }
                            .orEmpty() +
                            URI(versionUrl).resolve(version.downloadUrl).toString()
                    UpdateClient.downloadAny(urls, file, version.fileSize, version.sha256) {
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
                        val next = readIgnored() + effectiveCode(version)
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
                            readSnoozed().filterKeys { code ->
                                if (code > 900_000) code > currentEffectiveCode
                                else code > META.versionCode
                            } +
                                (effectiveCode(version) to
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
                        var failedSections =
                            emptyList<li.gkd.app.backup.BackupSection>()
                        FileExports.withTemporaryFile(
                            create = {
                                BackupManager.exportDataWithReport().also {
                                    failedSections = it.failedSections
                                }.file
                            },
                            delete = { StorageMaintenance.deleteSharedFile(appStorage(), it) },
                            consume = { backup ->
                                when (val saved = saveToDownloads(backup)) {
                                    is PlatformResult.Success -> {
                                        // One pre-update backup per
                                        // version: retrying the
                                        // install must not pile up
                                        // another copy each time.
                                        manualBackupSaved = true
                                        ToastUtils.show(
                                            getString(
                                                Res.string.file_saved_to_downloads,
                                                saved.value,
                                            ),
                                        )
                                        if (failedSections.isNotEmpty()) {
                                            ToastUtils.show(
                                                getString(
                                                    Res.string
                                                        .backup_export_section_failed,
                                                    li.gkd.app.ui.share
                                                        .backupSectionNames(
                                                            failedSections,
                                                        ),
                                                ),
                                                forced = true,
                                            )
                                        }
                                    }
                                    PlatformResult.Unsupported -> Unit
                                }
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Backup failure must not prevent installing the update,
                        // but tell the user it did not happen.
                        ToastUtils.show(
                            getString(Res.string.update_backup_failed),
                        )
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
        val status by downloadStatus.collectAsStateWithLifecycle()
        val installation by installState.collectAsStateWithLifecycle()
        val capability by
            installCapability.collectAsStateWithLifecycle(PackageInstallCapability.Checking)
        val versionDesc = version?.let { value ->
            // 说明条目按清单种类过滤：测试清单 code 是 900000+序号，
            // 正式清单 code 是 versionCode，分开比不混。
            val logThreshold =
                if (value.testCode > 0) currentEffectiveCode else META.versionCode
            val logs =
                value.versionLogs
                    .filter { it.code > logThreshold }
                    .sortedByDescending { it.code }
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
            onRetryDownload = { lastDownloadVersion?.let(::startDownload) },
            installCapability = capability,
            installState = installation,
            downloadedVersion = downloadedVersion?.versionName,
            onInternalInstall = { install(host, privileged = true) },
            onInstall = { install(host, privileged = false) },
        )
    }
}

/** 更新检查真实状态，设置页副标题按它显示。 */
sealed interface UpdateCheckState {
    data object Unknown : UpdateCheckState
    data object Checking : UpdateCheckState
    data object Latest : UpdateCheckState
    data class Available(val versionName: String) : UpdateCheckState
    data object Failed : UpdateCheckState
}
