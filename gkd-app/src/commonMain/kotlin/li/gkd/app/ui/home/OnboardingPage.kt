package li.gkd.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.notifreader.NotifReaderPlatform
import li.gkd.app.notifreader.enableNotifReaderWithSeed
import li.gkd.app.permission.AppPermission
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkGlassBackground
import li.gkd.app.ui.component.GkGlassButton
import li.gkd.app.ui.component.GkGlassCard
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.openA11ySettings
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import org.jetbrains.compose.resources.stringResource

/**
 * 一站式权限引导（v2）：首次打开先走这里，每步一个按钮直达系统设置页，
 * 开完显示已完成，最后当场试一句（直接念测试语 + 再发一条微信听整条链路）。
 */
@Composable
fun OnboardingPage() {
    val mainVm = MainViewModel.requireCurrent()
    val platform = dashboardPlatformState()
    val accessGranted by NotifReaderPlatform.listenerAccessGranted.collectAsStateWithLifecycle()
    val ttsFailed by NotifReaderPlatform.ttsInitFailed.collectAsStateWithLifecycle()
    val batteryDone = ignoresBatteryOptimizations() == true
    val testPhrase = stringResource(Res.string.onboarding_test_phrase)
    RefreshPermissions()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(lifecycleState) {
        if (lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            NotifReaderPlatform.refreshAccess()
        }
    }
    // 通知访问一开就把朗读总开关也打开并种子化（已开过的不动），引导走完即能读。
    LaunchedEffect(accessGranted) {
        if (accessGranted) enableNotifReaderWithSeed()
    }
    val a11yDone = platform.a11yEnabled
    val allDone = a11yDone && accessGranted && batteryDone
    val scroll = rememberScrollState()

    fun finish() {
        SettingsRepository.updateSettings { it.copy(onboardingCompleted = true) }
        mainVm.navigator.pop()
    }

    GkScaffold(
        topBar = {
            GkTopAppBar(
                title = { Text(stringResource(Res.string.onboarding_title)) },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            GkGlassBackground(Modifier.fillMaxSize())
            Column(
                Modifier.verticalScroll(scroll)
                    .padding(horizontal = itemHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            ) {
                Text(
                    text = stringResource(Res.string.onboarding_intro),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 16.dp),
                )
                OnboardingStepCard(
                    title = stringResource(Res.string.onboarding_step_a11y),
                    desc = stringResource(Res.string.onboarding_step_a11y_desc),
                    done = a11yDone,
                    onGo = { openA11ySettings() },
                )
                OnboardingStepCard(
                    title = stringResource(Res.string.onboarding_step_notif),
                    desc = stringResource(Res.string.onboarding_step_notif_desc),
                    done = accessGranted,
                    onGo = { NotifReaderPlatform.openListenerSettings() },
                )
                OnboardingStepCard(
                    title = stringResource(Res.string.onboarding_step_battery),
                    desc = stringResource(Res.string.onboarding_step_battery_desc),
                    done = batteryDone,
                    onGo = {
                        mainVm.scope.launchUiAction {
                            mainVm.permissions.ensurePermissions(
                                AppPermission.IgnoreBatteryOptimizations,
                            )
                        }
                    },
                )
                GkGlassCard {
                    Text(
                        text = stringResource(Res.string.onboarding_test_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(Res.string.onboarding_test_wechat),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (ttsFailed) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(Res.string.notif_reader_tts_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        GkGlassButton(
                            text = stringResource(Res.string.notif_reader_install_tts),
                            onClick = { NotifReaderPlatform.openTtsDataInstall() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    GkGlassButton(
                        text = stringResource(Res.string.onboarding_test_speak),
                        onClick = { NotifReaderPlatform.testSpeak(testPhrase) },
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GkGlassButton(
                        text = stringResource(Res.string.onboarding_skip),
                        onClick = { finish() },
                        modifier = Modifier.weight(1f),
                    )
                    GkGlassButton(
                        text = stringResource(Res.string.onboarding_done),
                        onClick = { finish() },
                        modifier = Modifier.weight(1f),
                        primary = true,
                        enabled = allDone,
                    )
                }
                GkPageBottomSpace()
            }
        }
    }
}

@Composable
private fun OnboardingStepCard(
    title: String,
    desc: String,
    done: Boolean,
    onGo: () -> Unit,
) {
    GkGlassCard {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (done) {
                GkIcon(
                    imageVector = GkIcons.CheckCircle,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                    contentDescription = null,
                )
            } else {
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (done) {
                Text(
                    text = stringResource(Res.string.onboarding_step_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                GkGlassButton(
                    text = stringResource(Res.string.onboarding_step_go),
                    onClick = onGo,
                )
            }
        }
    }
}
