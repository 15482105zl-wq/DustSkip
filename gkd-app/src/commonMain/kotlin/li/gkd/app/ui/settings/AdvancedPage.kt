package li.gkd.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.META
import li.gkd.app.notif.formatNotificationTemplate
import li.gkd.app.resources.*
import li.gkd.app.rule.ruleGroupState
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkTextSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.dashboardSummary
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.home.importAppBackup
import li.gkd.app.ui.home.saveAppBackup
import li.gkd.app.ui.home.shareAppBackup
import li.gkd.app.ui.navigation.ActionToastRoute
import li.gkd.app.ui.navigation.TouchOptimizationRoute
import li.gkd.app.ui.navigation.BlockA11yAppListRoute
import li.gkd.app.ui.navigation.BlockA11ySetupRoute
import li.gkd.app.ui.navigation.MatchDebugRoute
import li.gkd.app.ui.navigation.NotificationTextRoute
import li.gkd.app.ui.page.BackupDialog
import li.gkd.app.ui.page.GkBackupDialogs
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.setStatusServiceEnabled
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.style.titleItemPadding
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 高级页：只留日志与诊断，
 * 再加从设置页收进来的点击提示、通知栏文字、从最近任务隐藏、备份与恢复、部分禁用与白名单。
 * 快照、调试服务、悬浮窗开关、事件日志、通知栏磁贴、外部调用、上传分享都已删除，不再出现。
 */
@Composable
fun AdvancedPage() {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { AdvancedViewModel() }
    val scope = rememberCoroutineScope()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val backupDialog by vm.backupDialog.collectAsStateWithLifecycle()
    GkBackupDialogs(
        dialog = backupDialog,
        onDismiss = { vm.setBackupDialog(null) },
        onExport = { vm.setBackupDialog(BackupDialog.Export) },
        onImport = host::importAppBackup,
        onShare = host::shareAppBackup,
        onSaveDownloads = host::saveAppBackup,
    )
    fun setExcludeFromRecents(enabled: Boolean) {
        scope.launchUi {
            if (
                !enabled ||
                    mainVm.dialogRequests.confirm(
                        title = getString(Res.string.hide_from_recents),
                        text =
                            getString(Res.string.hide_from_recents_description) +
                                "\n\n" +
                                getString(Res.string.hide_from_recents_warning),
                        confirmText = getString(Res.string.action_continue),
                    )
            )
                SettingsRepository.updateSettings { it.copy(excludeFromRecents = enabled) }
        }
    }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    GkScaffold(
        modifier = Modifier.gkTopAppBarScroll(scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = { Text(text = stringResource(Res.string.advanced_settings)) },
            )
        },
    ) { contentPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            AdvancedSectionTitle(
                stringResource(Res.string.advanced_troubleshooting),
                showTop = false,
            )
            GkSettingItem(
                title = stringResource(Res.string.advanced_logs_diagnostics),
                onClick = { mainVm.navigator.navigate(MatchDebugRoute) },
            )
            AdvancedSectionTitle(stringResource(Res.string.settings_general))
            GkSettingItem(
                title = stringResource(Res.string.action_toast),
                subtitle =
                    listOf(
                            if (!store.toastWhenClick) stringResource(Res.string.turned_off)
                            else if (store.useSystemToast)
                                stringResource(Res.string.action_toast_style_system)
                            else "",
                            store.actionToast.lineSequence().joinToString(" ").trim(),
                        )
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                subtitleMaxLines = 1,
                subtitleOverflow = TextOverflow.Ellipsis,
                onClick = { mainVm.navigator.navigate(ActionToastRoute) },
            )
            val rules by ruleGroupState.collectAsStateWithLifecycle()
            val count by SettingsRepository.actionCount.collectAsStateWithLifecycle()
            val groups = rules.value?.groups
            val summary =
                when (val state = rules) {
                    Loadable.Loading -> null
                    is Loadable.Failure -> stringResource(Res.string.data_load_failed)
                    is Loadable.Ready -> {
                        val ruleSummary =
                            dashboardSummary(state.value.groups)
                                ?: stringResource(Res.string.rules_empty)
                        if (count > 0)
                            stringResource(
                                Res.string.action_count_summary,
                                ruleSummary,
                                count.toString(),
                            )
                        else ruleSummary
                    }
                }
            fun format(text: String) =
                formatNotificationTemplate(
                    text,
                    groups?.globalGroups?.size,
                    groups?.appSize,
                    groups?.appGroupSize,
                    count,
                )
            val appName = META.appName
            val notifTitle =
                if (store.useCustomNotifText) format(store.customNotifTitle) else appName
            val notifText =
                if (store.useCustomNotifSubtitle) format(store.customNotifText) else summary
            GkSettingItem(
                stringResource(Res.string.notification_text),
                subtitle =
                    listOfNotNull(notifTitle, notifText)
                        .map {
                            it.lineSequence().joinToString(" ").trim()
                        }
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                subtitleMaxLines = 1,
                subtitleOverflow = TextOverflow.Ellipsis,
                onClick = { mainVm.navigator.navigate(NotificationTextRoute) },
            )
            GkTextSwitch(
                title = stringResource(Res.string.hide_from_recents),
                checked = store.excludeFromRecents,
                onCheckedChange = ::setExcludeFromRecents,
            )
            // 常驻通知开关（旧版高级页原位；保活页里也有同一开关）。
            GkTextSwitch(
                title = stringResource(Res.string.persistent_notification),
                subtitle = stringResource(Res.string.status_statistics_description),
                checked = store.enableStatusService,
                onCheckedChange = host::setStatusServiceEnabled,
            )
            val gestureServices by mainVm.gestureServices.collectAsStateWithLifecycle()
            val gestureServiceState = gestureServices
            if (gestureServiceState is Loadable.Ready) {
                AnimatedVisibility(
                    visible = gestureServiceState.value.isNotEmpty(),
                    enter = expandVertically(expandFrom = Alignment.Top),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    GkSettingItem(
                        title = stringResource(Res.string.touch_optimization_title),
                        onClick = { mainVm.navigator.navigate(TouchOptimizationRoute) },
                    )
                }
            }
            GkSettingItem(
                title = stringResource(Res.string.backup_restore),
                onClick = {
                    vm.setBackupDialog(BackupDialog.Main)
                },
            )
            GkTextSwitch(
                title = stringResource(Res.string.service_partial_disable),
                checked = store.enableBlockA11yAppList,
                onCheckedChange = {
                    if (it) {
                        mainVm.navigator.navigate(BlockA11ySetupRoute)
                    } else {
                        SettingsRepository.setBlockA11yAppListEnabled(false)
                    }
                },
            )
            AnimatedVisibility(visible = store.enableBlockA11yAppList) {
                GkSettingItem(
                    title = stringResource(Res.string.whitelist_title),
                    onClickLabel = stringResource(Res.string.a11y_whitelist_open),
                    onClick = {
                        mainVm.navigator.navigate(BlockA11yAppListRoute)
                    },
                )
            }
            GkPageBottomSpace()
        }
    }
}

@Composable
private fun AdvancedSectionTitle(title: String, showTop: Boolean = true) {
    Text(
        text = title,
        modifier = Modifier.titleItemPadding(showTop = showTop),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
