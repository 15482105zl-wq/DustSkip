package li.gkd.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemPadding
import org.jetbrains.compose.resources.stringResource

/**
 * 设置页只留五项：主题、检查更新、导出日志、官方网站、关于，外加一行“高级”。
 * 工作模式不在这里：首页的工作模式区和工作模式页本身还在，
 * 工作模式页从首页跳广告开关的授权流程里进。
 * 点击提示、通知栏文字、从最近任务隐藏、保活策略、触摸优化、部分禁用与白名单、
 * 界面设置、备份与恢复都收进“高级”。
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
                title = { Text(BottomNavItem.Settings.label) },
            )
        },
        content = { padding ->
            Column(
                modifier =
                    Modifier.fillMaxSize()
                        .then(Modifier.glassBackdrop())
                        .padding(padding)
                        .padding(horizontal = itemHorizontalPadding)
                        .verticalScroll(scroll.scrollState),
                verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    GkTextMenu(
                        title = stringResource(Res.string.theme_mode),
                        option = DarkThemeOption.objects.findOption(selectedTheme),
                        onOptionChange = { interfaceVm.setTheme(it.value) },
                    )
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    GkTextMenu(
                        title = stringResource(Res.string.settings_language),
                        option = LanguageOption.objects.findOption(selectedLanguage),
                        onOptionChange = { interfaceVm.setLanguage(it.value) },
                    )
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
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
                            Text(
                                text = stringResource(Res.string.update_check),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            GkRotatingLoadingIcon(loading = checkingUpdate)
                        }
                    }
                    GkSettingItem(
                        title = stringResource(Res.string.logs_export),
                        imageVector = GkIcons.Share,
                        onClick = {
                            mainVm.shareLog.show()
                        },
                    )
                    GkSettingItem(
                        title = stringResource(Res.string.advanced_settings),
                        onClick = {
                            mainVm.navigator.navigate(AdvancedPageRoute)
                        },
                    )
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    GkSettingItem(
                        title = stringResource(Res.string.official_website),
                        onClick = {
                            SystemActionFeedback.openExternal(AppLinks.OfficialSite)
                        },
                    )
                    GkSettingItem(
                        title = stringResource(Res.string.about_title),
                        onClick = {
                            mainVm.navigator.navigate(AboutRoute)
                        },
                    )
                }
                GkPageBottomSpace()
            }
        },
    )
}
