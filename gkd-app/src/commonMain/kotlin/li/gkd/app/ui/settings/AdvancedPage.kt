package li.gkd.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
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
import li.gkd.app.META
import li.gkd.app.notif.formatNotificationTemplate
import li.gkd.app.resources.*
import li.gkd.app.platform.requestAutomatorRestart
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
import li.gkd.app.ui.navigation.ActionToastRoute
import li.gkd.app.ui.navigation.BlockA11yAppListRoute
import li.gkd.app.ui.navigation.BlockA11ySetupRoute
import li.gkd.app.ui.navigation.MatchDebugRoute
import li.gkd.app.ui.navigation.NotificationTextRoute
import li.gkd.app.ui.navigation.SnapshotPageRoute
import li.gkd.app.ui.navigation.SnapshotSettingsRoute
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.ToastUtils
import li.gkd.app.ui.style.titleItemPadding
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 高级页：只留日志与诊断，
 * 再加从设置页收进来的点击提示、通知栏文字、从最近任务隐藏、部分禁用与白名单。
 * 备份与恢复入口在关于页，本页不再挂备份弹窗（此前挂了弹窗却没有入口，点不到）。
 * 快照采集入口在本页；调试服务、事件日志、外部调用、上传分享已删除，不再出现。
 */
@Composable
fun AdvancedPage() {
    val mainVm = MainViewModel.requireCurrent()
    val scope = rememberCoroutineScope()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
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
                title = { Text(text = stringResource(Res.string.skip_advanced_title)) },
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
            AdvancedSectionTitle(stringResource(Res.string.settings_general), showTop = false)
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
                    // This text only shows on the persistent notification;
                    // without it enabled, editing here changes nothing
                    // visible, so say that up front.
                    listOfNotNull(
                            notifTitle,
                            notifText,
                            if (!store.enableStatusService) {
                                stringResource(
                                    Res.string.log_notification_text_needs_persistent,
                                )
                            } else {
                                null
                            },
                        )
                        .map {
                            it.lineSequence().joinToString(" ").trim()
                        }
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                subtitleMaxLines = 1,
                subtitleOverflow = TextOverflow.Ellipsis,
                onClick = { mainVm.navigator.navigate(NotificationTextRoute) },
            )
            GkSettingItem(
                title = stringResource(Res.string.snapshot_records),
                subtitle = stringResource(Res.string.snapshot_button_description),
                onClick = { mainVm.navigator.navigate(SnapshotPageRoute) },
            )
            GkSettingItem(
                title = stringResource(Res.string.snapshot_settings),
                onClick = { mainVm.navigator.navigate(SnapshotSettingsRoute) },
            )
            GkSettingItem(
                title = stringResource(Res.string.match_debug_collect),
                subtitle = stringResource(Res.string.match_debug_intro),
                onClick = { mainVm.navigator.navigate(MatchDebugRoute) },
            )
            GkSettingItem(
                title = stringResource(Res.string.a11y_killed_reset),
                subtitle = stringResource(Res.string.a11y_killed_reset_desc),
                onClick = {
                    // Resetting only the notice left a11yKilledBySystem
                    // set, so automatic reopening stayed off forever.
                    // Clear the whole killed state and ask for a restart
                    // so an accessibility-mode user gets the service back.
                    // 被清后 enableAutomator 已被关掉，只请求重启是空转：
                    // 无障碍模式下重置即恢复意图，先把开关打开再重启。
                    SettingsRepository.updateSettings {
                        it.copy(
                            a11yExternalCloseCount = 0,
                            a11yExternalCloseLastAt = 0L,
                            a11yKilledBySystem = false,
                            a11yKilledNoticeShown = false,
                            a11yKilledNoticePending = false,
                            a11yKilledNoticeSwitched = false,
                            a11yKilledBySource = null,
                            enableAutomator =
                                if (it.useA11y) true else it.enableAutomator,
                        )
                    }
                    // 回读实际状态再报结果，不无条件弹已重置。
                    val after = SettingsRepository.settings.value
                    val cleared =
                        after.a11yExternalCloseCount == 0 &&
                            after.a11yExternalCloseLastAt == 0L &&
                            !after.a11yKilledBySystem &&
                            !after.a11yKilledNoticeShown &&
                            !after.a11yKilledNoticePending
                    when {
                        !cleared ->
                            ToastUtils.show(
                                Res.string.a11y_killed_reset_failed.getSync(),
                            )
                        after.useA11y && after.enableAutomator -> {
                            requestAutomatorRestart()
                            ToastUtils.show(
                                Res.string.a11y_killed_reset_restarting.getSync(),
                            )
                        }
                        else ->
                            ToastUtils.show(
                                Res.string.a11y_killed_reset_done.getSync(),
                            )
                    }
                },
            )
            GkTextSwitch(
                title = stringResource(Res.string.service_partial_disable),
                subtitle = stringResource(Res.string.log_partial_disable_desc),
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
