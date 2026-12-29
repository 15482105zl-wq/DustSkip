package li.gkd.app.ui.home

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import li.gkd.app.META
import li.gkd.app.ui.component.glassDividerColor
import li.gkd.app.ui.component.glassSurface
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.model.findOption
import li.gkd.app.network.AppLinks
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkRotatingLoadingIcon
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.platform.islandOverlayGranted
import li.gkd.app.ui.platform.observeIslandEnabled
import li.gkd.app.ui.platform.openIslandOverlaySettings
import li.gkd.app.ui.platform.setIslandEnabled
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
import org.jetbrains.compose.resources.stringResource

/**
 * 设置页一张卡四项：主题、语言、检查更新、关于；官方网站在最下方银色胶囊。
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
                        GkTextMenu(
                            title = stringResource(Res.string.theme_mode),
                            subtitle = stringResource(Res.string.theme_mode_subtitle),
                            option = DarkThemeOption.objects.findOption(selectedTheme),
                            onOptionChange = { interfaceVm.setTheme(it.value) },
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = glassDividerColor)
                        GkTextMenu(
                            title = stringResource(Res.string.settings_language),
                            subtitle = stringResource(Res.string.settings_language_subtitle),
                            option = LanguageOption.objects.findOption(selectedLanguage),
                            onOptionChange = { interfaceVm.setLanguage(it.value) },
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = glassDividerColor)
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
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = glassDividerColor)
                        run {
                            val islandEnabled by observeIslandEnabled()
                                .collectAsStateWithLifecycle()
                            val overlayGranted = islandOverlayGranted()
                            Row(
                                modifier = Modifier.fillMaxWidth().itemPadding(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(Res.string.island_title),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = if (islandEnabled && !overlayGranted) {
                                            stringResource(Res.string.island_need_overlay)
                                        } else {
                                            stringResource(Res.string.island_subtitle)
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = if (islandEnabled && !overlayGranted) {
                                            Modifier.clickable { openIslandOverlaySettings() }
                                        } else Modifier,
                                    )
                                }
                                GkSwitch(
                                    checked = islandEnabled,
                                    onCheckedChange = { setIslandEnabled(it) },
                                )
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = glassDividerColor)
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
        },
    )
}
