package li.gkd.app.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import li.gkd.app.META
import li.gkd.app.ui.component.glassDividerColor
import li.gkd.app.ui.component.glassSurface
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.model.findOption
import li.gkd.app.network.AppLinks
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkAlertDialog
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkRotatingLoadingIcon
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTextMenu
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.navigation.AboutRoute
import li.gkd.app.ui.navigation.AdvancedPageRoute
import li.gkd.app.ui.option.DarkThemeOption
import li.gkd.app.ui.option.LanguageOption
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.settings.InterfaceSettingsViewModel
import li.gkd.app.ui.update.UpdateCheckState
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemPadding
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * 设置页一张卡五项：问题反馈（最上面）、主题、语言、检查更新、关于；最下方银色胶囊
 * 依次是我们的开源应用（弹窗只列另外三款）、官方网站。
 * 工作模式不在这里，从首页胶囊进；跳广告高级从跳广告页右上角进，
 * 备份恢复和导出日志在关于页。
 */
@Composable
fun settingsPage(
    vm: HomeViewModel,
): ScaffoldExt {
    val mainVm = MainViewModel.requireCurrent()
    val interfaceVm = viewModel { InterfaceSettingsViewModel() }
    val selectedTheme by interfaceVm.selectedTheme.collectAsStateWithLifecycle()
    val selectedLanguage by interfaceVm.selectedLanguage.collectAsStateWithLifecycle()
    val checkingUpdate =
        mainVm.updateStatus?.checkUpdatingFlow?.collectAsStateWithLifecycle()?.value ?: false
    val updateCheckState =
        mainVm.updateStatus?.checkStateFlow?.collectAsStateWithLifecycle()?.value
            ?: UpdateCheckState.Unknown
    val scroll = rememberColumnScrollState()
    var showOpenSourceApps by remember { mutableStateOf(false) }
    ResetPageScrollOnRequest(vm.homeState, BottomNavItem.Settings, scroll::resetScrollAndAwait)
    return ScaffoldExt(
        BottomNavItem.Settings,
        modifier = Modifier.gkTopAppBarScroll(scroll.scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scroll.scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                title = {
                        Text(
                            BottomNavItem.Settings.label,
                            fontFamily = FontFamily.Serif,
                            fontSize = 28.sp,
                            lineHeight = 34.sp,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    },
            )
        },
        content = { padding ->
            // 版本块贴底：内容区至少一屏高，中间用弹性空隙撑开；
            // 内容比一屏高时照常滚动，版本块跟在卡片下面。
            BoxWithConstraints(
                Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(padding)
            ) {
                Column(
                    modifier =
                        Modifier.fillMaxWidth()
                            .verticalScroll(scroll.scrollState)
                            .heightIn(min = maxHeight)
                            .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                        colors = homeCardColors,
                        border = homeCardBorder,
                    ) {
                        GkSettingItem(
                            title = stringResource(Res.string.settings_feedback_title),
                            subtitle = stringResource(Res.string.settings_feedback_subtitle),
                            onClick = {
                                SystemActionFeedback.openExternal(AppLinks.Feedback)
                            },
                        )
                        GkUnifiedDivider()
                        GkTextMenu(
                            title = stringResource(Res.string.theme_mode),
                            subtitle = stringResource(Res.string.theme_mode_subtitle),
                            option = DarkThemeOption.objects.findOption(selectedTheme),
                            onOptionChange = { interfaceVm.setTheme(it.value) },
                        )
                        GkUnifiedDivider()
                        GkTextMenu(
                            title = stringResource(Res.string.settings_language),
                            subtitle = stringResource(Res.string.settings_language_subtitle),
                            option = LanguageOption.objects.findOption(selectedLanguage),
                            onOptionChange = { interfaceVm.setLanguage(it.value) },
                        )
                        GkUnifiedDivider()
                        if (mainVm.updateStatus != null) {
                            Row(
                                modifier =
                                    Modifier.clickable(
                                            onClick = { mainVm.updateStatus.checkUpdate(true) },
                                        )
                                        .fillMaxWidth()
                                        .itemPadding(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    Text(
                                        text = stringResource(Res.string.update_check),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = (if (META.isTestBuild) {
                                            stringResource(Res.string.update_test_build) + " · "
                                        } else "") +
                                            when (val state = updateCheckState) {
                                                UpdateCheckState.Checking ->
                                                    stringResource(Res.string.update_status_checking)
                                                UpdateCheckState.Latest ->
                                                    stringResource(Res.string.update_status_latest)
                                                is UpdateCheckState.Available ->
                                                    stringResource(
                                                        Res.string.update_status_available,
                                                        state.versionName,
                                                    )
                                                UpdateCheckState.Failed ->
                                                    stringResource(Res.string.update_status_failed)
                                                UpdateCheckState.Unknown ->
                                                    stringResource(
                                                        Res.string.update_status_unknown,
                                                        META.versionName,
                                                    )
                                            },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                GkRotatingLoadingIcon(loading = checkingUpdate)
                            }
                        }
                        GkUnifiedDivider()
                        GkSettingItem(
                            title = stringResource(Res.string.about_title),
                            subtitle = stringResource(Res.string.about_subtitle),
                            onClick = {
                                mainVm.navigator.navigate(AboutRoute)
                            },
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.weight(1f))
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "DustSkip " + META.versionName,
                            fontFamily = FontFamily.Serif,
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(Res.string.settings_based_on),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(28.dp))
                        Box(
                            modifier =
                                Modifier.glassSurface(
                                        androidx.compose.foundation.shape.RoundedCornerShape(999.dp),
                                    )
                                    .clickable { showOpenSourceApps = true }
                                    .padding(horizontal = 22.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.open_source_apps),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(Res.string.open_source_apps_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(18.dp))
                        Box(
                            modifier =
                                Modifier.glassSurface(
                                        androidx.compose.foundation.shape.RoundedCornerShape(999.dp),
                                    )
                                    .clickable {
                                        SystemActionFeedback.openExternal(AppLinks.OfficialSite)
                                    }
                                    .padding(horizontal = 22.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.official_website_pill),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(Res.string.official_website_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GkPageBottomSpace()
                }
            }
            if (showOpenSourceApps) {
                OpenSourceAppsDialog(onDismiss = { showOpenSourceApps = false })
            }
        },
    )
}

private data class OpenSourceApp(
    val name: String,
    val icon: DrawableResource,
    val description: StringResource,
    val repository: String,
    val packageName: String,
    val downloadLabel: StringResource = Res.string.open_source_apps_download,
    // 内置退回正式版：查不到最新版时用，并明说未能确认最新版，
    // 不拿旧版冒充最新版（照输入法弹窗的做法）。
    val fallbackVersion: String,
    val fallbackUrl: String,
    val fallbackSize: Long,
    val fallbackSha256: String,
) {
    val fallbackAsset
        get() = AppLinks.ApkAsset(
            fallbackUrl, fallbackSize, fallbackSha256, fallbackVersion,
        )
}

/** 弹窗里实际要下的那一版：查到的最新正式版，或内置退回版。 */
private data class ResolvedOpenSourceApp(
    val asset: AppLinks.ApkAsset,
    val fromLatest: Boolean,
)

@Composable
private fun OpenSourceAppsDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var loadingApp by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var downloadedApp by remember { mutableStateOf<String?>(null) }
    var downloadedFile by remember {
        mutableStateOf<java.io.File?>(null)
    }
    var failedApp by remember { mutableStateOf<String?>(null) }
    var installBlock by remember {
        mutableStateOf<Pair<String, li.gkd.app.platform.InstallBlock>?>(null)
    }
    var downloadJob by remember {
        mutableStateOf<kotlinx.coroutines.Job?>(null)
    }
    // 关弹窗取消查找/下载，迟到结果不再跳浏览器/拉安装。
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { downloadJob?.cancel() }
    }
    // 上次下载装完留在缓存的安装包，下次打开弹窗时清掉，
    // 不在缓存里一直堆着。
    // 只清打开弹窗之前留下的包：清理异步执行，用户可能已经
    // 点了下载，新文件不能被这次清理删掉。
    val dialogOpenedAt = remember { System.currentTimeMillis() }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            AppLinks.cleanupOpenSourceApkCache(
                li.gkd.app.storage.appStorage().sharedCache,
                beforeMillis = dialogOpenedAt,
            )
        }
    }
    // 打开弹窗先查各应用最新正式版定版本号；查不到退回内置
    // 正式版并明说。没查完点下载的，下载流程里再查一次兜底。
    val resolvedApps = remember {
        androidx.compose.runtime.mutableStateMapOf<
            String, ResolvedOpenSourceApp>()
    }
    val apps = listOf(
        OpenSourceApp(
            name = "DustOra",
            icon = Res.drawable.dustora_icon,
            description = Res.string.open_source_app_dustora_desc,
            repository = AppLinks.DustOraRepository,
            packageName = "com.dustan.dustora",
            fallbackVersion = "2.0.73",
            fallbackUrl = "https://github.com/15482105zl-wq/DustOra" +
                "/releases/download/2.0.73/DustOra-2.0.73-arm64-v8a.apk",
            fallbackSize = 87_561_712,
            fallbackSha256 =
                "ee49d4fcd6fb81fef995033c04a2e69ad48999b29168bdb72368ccee30afcc15",
        ),
        OpenSourceApp(
            name = "DustGo",
            icon = Res.drawable.dustgo_icon,
            description = Res.string.open_source_app_dustgo_desc,
            repository = AppLinks.DustGoRepository,
            packageName = "com.dustan.go",
            fallbackVersion = "1.0.33",
            fallbackUrl = "https://github.com/15482105zl-wq/DustGo" +
                "/releases/download/v1.0.33/DustGo-v1.0.33.apk",
            fallbackSize = 1_751_304,
            fallbackSha256 =
                "5ea2f834003f7ff514912f6dd3f6857747218bdbf70aefa12cb90617d1da94e4",
        ),
        OpenSourceApp(
            name = "DustSpeak",
            icon = Res.drawable.dustspeak_icon,
            description = Res.string.open_source_app_dustspeak_desc,
            repository = AppLinks.DustSpeakRepository,
            packageName = "com.dustan.speak",
            fallbackVersion = "1.0.24",
            fallbackUrl = "https://github.com/15482105zl-wq/DustSpeak" +
                "/releases/download/v1.0.24/DustSpeak-1.0.24.apk",
            fallbackSize = 6_759_941,
            fallbackSha256 =
                "647be6d7f8ab7e12346616b9990490ba59ccd6c40293cdb50beed4a11b27a4a7",
        ),
    )
    androidx.compose.runtime.LaunchedEffect(Unit) {
        apps.forEach { app ->
            launch {
                val latest = AppLinks.latestApkAsset(
                    app.repository,
                    li.gkd.app.platform.supportedAbis(),
                )
                resolvedApps[app.name] = if (latest != null) {
                    ResolvedOpenSourceApp(latest, fromLatest = true)
                } else {
                    ResolvedOpenSourceApp(
                        app.fallbackAsset, fromLatest = false,
                    )
                }
            }
        }
    }
    fun install(app: OpenSourceApp, file: java.io.File) {
        // 安装结果不静默：未知来源未授权、降级、签名冲突、
        // 缓存被清都在拉安装器前查出来明说，不点完没反应。
        val block = runCatching {
            li.gkd.app.platform.installBlockReason(file, app.packageName)
        }.getOrNull()
        if (block != null) {
            installBlock = app.name to block
            when (block) {
                li.gkd.app.platform.InstallBlock.UnknownSources ->
                    li.gkd.app.platform.openUnknownSourcesSettings()
                li.gkd.app.platform.InstallBlock.MissingFile -> {
                    // 文件没了清掉已下载状态，按钮变回下载可重下。
                    downloadedApp = null
                    downloadedFile = null
                }
                else -> Unit
            }
            return
        }
        installBlock = null
        val result = runCatching {
            li.gkd.app.platform.requestPackageInstall(file)
        }.getOrNull()
        if (result !is li.gkd.app.platform.PlatformResult.Success) {
            // 安装拉起失败不静默：提示并回退发布页。
            failedApp = app.name
            SystemActionFeedback.openExternal(
                app.repository + "/releases/latest",
            )
        }
    }
    GkAlertDialog(
        onDismissRequest = {
            downloadJob?.cancel()
            onDismiss()
        },
        title = { Text(stringResource(Res.string.open_source_apps)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 统一样式卡片：图标、名字、一句介绍；底行左
                // 版本大小、右下载按钮。查不到最新版时底行
                // 照样写内置正式版的版本大小，并红字明说。
                apps.forEach { app ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = androidx.compose.foundation.shape
                            .RoundedCornerShape(18.dp),
                        colors = homeCardColors,
                        border = homeCardBorder,
                    ) {
                    Column(Modifier.padding(14.dp)) {
                        val resolved = resolvedApps[app.name]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(app.icon),
                                contentDescription = app.name,
                                modifier = Modifier.size(44.dp).clip(
                                    androidx.compose.foundation.shape
                                        .RoundedCornerShape(12.dp),
                                ),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = app.name,
                                    style = MaterialTheme.typography
                                        .titleMedium,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = stringResource(app.description),
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        resolved == null ->
                                            stringResource(
                                                Res.string
                                                    .open_source_apps_checking_version,
                                            )
                                        resolved.asset.size > 0 ->
                                            resolved.asset.version +
                                                " · " + formatApkSize(
                                                    resolved.asset.size,
                                                )
                                        // 网页兜底查到的最新版
                                        // 大小未知，明说，不
                                        // 只剩一个版本号。
                                        else -> resolved.asset.version +
                                            " · " + stringResource(
                                                Res.string
                                                    .open_source_apps_size_unknown,
                                            )
                                    },
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                                if (resolved != null &&
                                    !resolved.fromLatest
                                ) {
                                    Text(
                                        text = stringResource(
                                            Res.string
                                                .open_source_apps_fallback_note,
                                        ),
                                        style = MaterialTheme.typography
                                            .bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .error,
                                    )
                                }
                            }
                            // 源码与取消同位：下载中取消占
                            // 源码的位置，底行不挤、不跳。
                            if (loadingApp != app.name) {
                                TextButton(
                                    onClick = {
                                        SystemActionFeedback
                                            .openExternal(app.repository)
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            Res.string
                                                .open_source_apps_source,
                                        ),
                                    )
                                }
                            }
                            if (loadingApp == app.name) {
                                TextButton(
                                    onClick = { downloadJob?.cancel() },
                                ) {
                                    Text(stringResource(Res.string.action_cancel))
                                }
                            }
                            Button(
                                enabled = loadingApp == null ||
                                    loadingApp == app.name,
                                onClick = {
                                    if (loadingApp != null) {
                                        return@Button
                                    }
                                    if (downloadedApp == app.name) {
                                        downloadedFile?.let { install(app, it) }
                                        return@Button
                                    }
                                    loadingApp = app.name
                                    downloadProgress = 0f
                                    failedApp = null
                                    downloadJob = scope.launch {
                                        var success = false
                                        // 每次下载独立文件，重开弹窗
                                        // 旧任务删不到新文件。
                                        val dir = li.gkd.app.storage
                                            .appStorage().sharedCache
                                        dir.mkdirs()
                                        val file = java.io.File.createTempFile(
                                            "opensource-" + app.name + "-",
                                            ".apk", dir,
                                        )
                                        try {
                                            // 先用打开弹窗时查定的版本；
                                            // 还没查完就现查，查不到退
                                            // 内置正式版，不跳发布页。
                                            val resolved =
                                                resolvedApps[app.name]
                                                    ?: AppLinks
                                                        .latestApkAsset(
                                                            app.repository,
                                                            li.gkd.app
                                                                .platform
                                                                .supportedAbis(),
                                                        )?.let {
                                                            ResolvedOpenSourceApp(
                                                                it,
                                                                fromLatest =
                                                                    true,
                                                            )
                                                        } ?: ResolvedOpenSourceApp(
                                                        app.fallbackAsset,
                                                        fromLatest = false,
                                                    )
                                            resolvedApps[app.name] = resolved
                                            val asset = resolved.asset
                                            ensureActive()
                                            run {
                                                kotlinx.coroutines.withContext(
                                                    kotlinx.coroutines.Dispatchers.IO,
                                                ) {
                                                    li.gkd.app.network.UpdateClient
                                                        .downloadAny(
                                                            // 国内镜像优先，
                                                            // GitHub 直链兜底；
                                                            // 镜像落后大小/哈希
                                                            // 对不上自动换。
                                                            AppLinks
                                                                .openSourceDownloadUrls(
                                                                    app.repository,
                                                                    asset,
                                                                ),
                                                            file,
                                                            asset.size,
                                                            asset.sha256,
                                                        ) { value ->
                                                            downloadProgress =
                                                                value.coerceIn(0f, 1f)
                                                        }
                                                    if (!li.gkd.app.platform
                                                            .verifyDownloadedApk(
                                                                file,
                                                                app.packageName,
                                                            )
                                                    ) {
                                                        throw IllegalStateException(
                                                            "apk verify failed",
                                                        )
                                                    }
                                                }
                                                ensureActive()
                                                success = true
                                                downloadedApp = app.name
                                                downloadedFile = file
                                                install(app, file)
                                            }
                                        } catch (
                                            e: kotlinx.coroutines
                                                .CancellationException
                                        ) {
                                            // 取消/关弹窗：不跳浏览器。
                                            throw e
                                        } catch (e: Exception) {
                                            if (isActive) {
                                                failedApp = app.name
                                                SystemActionFeedback.openExternal(
                                                    app.repository +
                                                        "/releases/latest",
                                                )
                                            }
                                        } finally {
                                            if (!success) {
                                                runCatching { file.delete() }
                                            }
                                            if (loadingApp == app.name) {
                                                loadingApp = null
                                            }
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    when {
                                        loadingApp == app.name &&
                                            downloadProgress > 0f ->
                                            stringResource(
                                                Res.string
                                                    .open_source_apps_downloading,
                                                (downloadProgress * 100)
                                                    .toInt().toString(),
                                            ) + "%"
                                        loadingApp == app.name ->
                                            stringResource(
                                                Res.string
                                                    .open_source_apps_download_loading,
                                            )
                                        downloadedApp == app.name ->
                                            stringResource(
                                                Res.string
                                                    .open_source_apps_install,
                                            )
                                        else -> stringResource(
                                            app.downloadLabel,
                                        )
                                    },
                                )
                            }
                        }
                        if (loadingApp == app.name) {
                            Spacer(Modifier.height(10.dp))
                            androidx.compose.material3
                                .LinearProgressIndicator(
                                    progress = { downloadProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                        }
                        if (downloadedApp == app.name &&
                            loadingApp == null
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string
                                        .open_source_apps_downloaded,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        if (failedApp == app.name) {
                            Text(
                                text = stringResource(
                                    Res.string
                                        .open_source_apps_download_failed,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        installBlock?.takeIf { it.first == app.name }
                            ?.let { (_, block) ->
                                Text(
                                    text = stringResource(
                                        when (block) {
                                            li.gkd.app.platform
                                                .InstallBlock.UnknownSources ->
                                                Res.string
                                                    .open_source_apps_install_unknown_sources
                                            li.gkd.app.platform
                                                .InstallBlock.Downgrade ->
                                                Res.string
                                                    .open_source_apps_install_downgrade
                                            li.gkd.app.platform
                                                .InstallBlock.SignatureConflict ->
                                                Res.string
                                                    .open_source_apps_install_conflict
                                            li.gkd.app.platform
                                                .InstallBlock.MissingFile ->
                                                Res.string
                                                    .open_source_apps_install_missing
                                            li.gkd.app.platform
                                                .InstallBlock.InvalidPackage ->
                                                Res.string
                                                    .open_source_apps_install_invalid
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                    }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    downloadJob?.cancel()
                    onDismiss()
                },
            ) {
                Text(stringResource(Res.string.action_close))
            }
        },
    )
}

/** 安装包大小：一位小数 MB，不满 1 MB 显示 KB。 */
private fun formatApkSize(bytes: Long): String {
    if (bytes < 1024L * 1024L) {
        return ((bytes + 1023L) / 1024L).toString() + " KB"
    }
    val tenths = (bytes * 10L + 512L * 1024L) / (1024L * 1024L)
    return (tenths / 10L).toString() + "." +
        (tenths % 10L).toString() + " MB"
}
