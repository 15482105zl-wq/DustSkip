package li.gkd.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import li.gkd.app.META
import li.gkd.app.error.displayMessage
import li.gkd.app.network.AppLinks
import li.gkd.app.resources.*
import li.gkd.app.time.format
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.DialogRequests
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.GlassShapeSmall
import li.gkd.app.ui.component.GlassSurface
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.page.GkBackupDialogs
import li.gkd.app.ui.page.BackupDialog
import li.gkd.app.ui.home.shareAppBackup
import li.gkd.app.ui.home.saveAppBackup
import li.gkd.app.ui.home.importAppBackup
import li.gkd.app.ui.home.importPreImportAppBackup
import li.gkd.app.ui.icon.GkDustanLogo
import li.gkd.app.ui.navigation.CrashReportRoute
import li.gkd.app.ui.navigation.PrivacyInfoRoute
import li.gkd.app.ui.page.GkVersionInfoDialog
import li.gkd.app.ui.page.feedbackNotice
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.ui.style.itemPadding
import li.gkd.app.ui.style.titleItemPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
fun AboutPage() {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { AboutViewModel() }
    val advancedVm = viewModel { AdvancedViewModel() }
    val backupDialog by advancedVm.backupDialog.collectAsStateWithLifecycle()
    GkBackupDialogs(
        dialog = backupDialog,
        onDismiss = { advancedVm.setBackupDialog(null) },
        onExport = { advancedVm.setBackupDialog(BackupDialog.Export) },
        onImport = host::importAppBackup,
        onShare = host::shareAppBackup,
        onSaveDownloads = host::saveAppBackup,
        hasPreImportBackup =
            li.gkd.app.backup.BackupManager.hasPreImportBackup(),
        onImportPreImportBackup = host::importPreImportAppBackup,
    )
    val showVersionInfoDialog by vm.showVersionInfoDialog.collectAsStateWithLifecycle()
    val showShareAppDialog by vm.showShareAppDialog.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val primary = MaterialTheme.colorScheme.primary
    fun launchAction(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mainVm.dialogRequests.showMessage(
                    getString(Res.string.notice_title),
                    e.displayMessage(),
                )
            }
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
                        onClick = {
                            mainVm.navigator.pop()
                        },
                    )
                },
                title = { Text(text = stringResource(Res.string.about_title)) },
                actions = {
                    GkIconButton(
                        imageVector = GkIcons.Share,
                        onClick = { vm.setShowShareAppDialog(true) },
                    )
                },
            )
        },
    ) { contentPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .verticalScroll(rememberScrollState())
                    .padding(contentPadding),
        ) {
            // Header per the 2026-12-26 template: icon about a
            // third of the screen width, then name, version,
            // based-on line and the carrier-quiet note with even
            // spacing before the backup card. The page scrolls,
            // so large fonts wrap instead of truncating.
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(16.dp))
                GkDustanLogo(
                    modifier =
                        Modifier.clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = {
                                    ToastUtils.show(Res.string.about_easter_egg.getSync())
                                },
                            )
                            .fillMaxWidth(0.34f)
                            .aspectRatio(1f),
                )
                Spacer(modifier = Modifier.height(20.dp))
                Column(
                    modifier =
                        Modifier.clip(MaterialTheme.shapes.extraSmall)
                            .clickable(onClick = { vm.setShowVersionInfoDialog(true) })
                            .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = META.appName,
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = META.versionName,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(Res.string.about_based_on),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            Res.string.about_carrier_quiet_own,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(28.dp))
            }

            AboutCard {
                GkSettingItem(
                    title = stringResource(Res.string.backup_restore),
                    subtitle = stringResource(Res.string.backup_restore_description),
                    onClick = { advancedVm.setBackupDialog(BackupDialog.Main) },
                )
            }
            AboutCard {
                GkSettingItem(
                    title = stringResource(Res.string.logs_export),
                    imageVector = GkIcons.Share,
                    onClick = { mainVm.shareLog.show() },
                )
            }
            AboutCard {
                GkSettingItem(
                    imageVector = null,
                    title = stringResource(Res.string.source_code),
                    onClick = {
                        SystemActionFeedback.openExternal(AppLinks.Repository)
                    },
                )
            }
            AboutCard {
                GkSettingItem(
                    imageVector = null,
                    title = stringResource(Res.string.privacy_info_title),
                    onClick = {
                        mainVm.navigator.navigate(PrivacyInfoRoute)
                    },
                )
            }

            FeedbackSection {
                launchAction {
                    if (
                        mainVm.dialogRequests.confirm(
                            title = getString(Res.string.feedback_notice),
                            text = feedbackNotice(primary),
                            confirmText = getString(Res.string.action_continue),
                            dismissOnRequest = true,
                        )
                    )
                        mainVm.textDialog.showUrl(AppLinks.Issues)
                }
            }
            AboutCard {
                GkSettingItem(
                    title = stringResource(Res.string.crash_reports),
                    onClick = { mainVm.navigator.navigate(CrashReportRoute) },
                )
            }
            Text(
                text = stringResource(Res.string.about_open_source_title),
                modifier = Modifier.titleItemPadding(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            AboutCard {
                GkSettingItem(
                    title = "GKD",
                    subtitle = stringResource(Res.string.about_open_source_gkd),
                    onClick = {
                        SystemActionFeedback.openExternal("https://github.com/gkd-kit/gkd")
                    },
                )
            }
            AboutCard {
                GkSettingItem(
                    title = "Voice Notify",
                    subtitle = stringResource(Res.string.about_open_source_voice_notify),
                    onClick = {
                        SystemActionFeedback.openExternal(
                            "https://github.com/pilot51/voicenotify",
                        )
                    },
                )
            }
            AboutCard {
                GkSettingItem(
                    title = "GhostMode",
                    subtitle = stringResource(Res.string.about_open_source_ghostmode),
                    onClick = {
                        SystemActionFeedback.openExternal(
                            "https://github.com/Foxlape/GhostMode",
                        )
                    },
                )
            }
            Text(
                text = stringResource(Res.string.about_open_source_gpl),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )
            GkPageBottomSpace(height = 24.dp)
        }
    }

    GkVersionInfoDialog(
        showVersionInfoDialog,
        META.channel,
        META.versionCode.toString(),
        META.versionName,
        META.tagName ?: META.commitId.take(16),
        META.commitTime.format("yyyy-MM-dd HH:mm:ss ZZ"),
        { mainVm.textDialog.showUrl(META.commitUrl) },
        { vm.setShowVersionInfoDialog(false) },
    )
    host.GkShareAppDialog(
        visible = showShareAppDialog,
        dialogs = mainVm.dialogRequests,
        scope = mainVm.scope,
        onOpenUrl = mainVm.textDialog::showUrl,
    ) {
        vm.setShowShareAppDialog(false)
    }
}

@Composable
expect fun UiHost.GkShareAppDialog(
    visible: Boolean,
    dialogs: DialogRequests,
    scope: CoroutineScope,
    onOpenUrl: (String) -> Unit,
    onDismissRequest: () -> Unit,
)

/** 关于页每行一张玻璃卡，和其他页同款圆角描边，行与行之间留 10dp。 */
@Composable
private fun AboutCard(content: @Composable () -> Unit) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = GlassShapeSmall,
        content = content,
    )
    Spacer(modifier = Modifier.height(10.dp))
}

@Composable
private fun FeedbackSection(onClick: () -> Unit) {
    Text(
        stringResource(Res.string.feedback_title),
        modifier = Modifier.titleItemPadding(),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    AboutCard {
        Column(Modifier.clickable(onClick = onClick).fillMaxWidth().itemPadding()) {
            Text(
                stringResource(Res.string.feedback_report),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
