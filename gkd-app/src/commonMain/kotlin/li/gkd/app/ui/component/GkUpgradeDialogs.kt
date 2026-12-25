package li.gkd.app.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import li.gkd.app.error.displayMessage
import li.gkd.app.platform.PackageInstallCapability
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.stringResource

sealed interface UpdateInstallState {
    data object Idle : UpdateInstallState

    data object Active : UpdateInstallState

    data object Success : UpdateInstallState

    data class Failure(val exception: Exception) : UpdateInstallState
}

sealed interface UpdateDownloadState {
    data class Loading(val progress: Float) : UpdateDownloadState

    data class Failure(val exception: Exception) : UpdateDownloadState

    data object Success : UpdateDownloadState
}

@Composable
fun GkUpgradeDialogs(
    versionName: String?,
    versionDesc: String?,
    downloadStatus: UpdateDownloadState?,
    onDownload: () -> Unit,
    onIgnore: () -> Unit,
    onSnooze: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismissDownload: () -> Unit,
    onRetryDownload: () -> Unit = {},
    onInstall: () -> Unit,
    installCapability: PackageInstallCapability,
    installState: UpdateInstallState,
    downloadedVersion: String?,
    onInternalInstall: () -> Unit,
) {
    if (versionName != null) {
        val scrollState = rememberScrollState()
        GkAlertDialog(
            title = { Text(text = stringResource(Res.string.update_found_title)) },
            text = {
                Column(
                    modifier =
                        Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(scrollState),
                ) {
                    Text(
                        text = versionName,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!versionDesc.isNullOrBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(text = versionDesc)
                    }
                }
            },
            onDismissRequest = {},
            buttons = {
                UpdateVersionButtons(
                    onIgnore = onIgnore,
                    onSnooze = onSnooze,
                    onDownload = onDownload,
                )
            },
        )
    }
    downloadStatus?.let { downloadStatusVal ->
        when (downloadStatusVal) {
            is UpdateDownloadState.Loading -> {
                GkAlertDialog(
                    title = { Text(text = stringResource(Res.string.image_downloading)) },
                    text = {
                        LinearProgressIndicator(
                            progress = { downloadStatusVal.progress },
                        )
                    },
                    onDismissRequest = {},
                    confirmButton = {
                        TextButton(
                            onClick = {
                                onCancelDownload()
                            },
                        ) {
                            Text(text = stringResource(Res.string.download_abort))
                        }
                    },
                )
            }

            is UpdateDownloadState.Failure -> {
                GkAlertDialog(
                    title = { Text(text = stringResource(Res.string.download_failed)) },
                    text = {
                        Text(text = stringResource(Res.string.download_failed_description))
                    },
                    onDismissRequest = { onDismissDownload() },
                    confirmButton = {
                        TextButton(onClick = onRetryDownload) {
                            Text(text = stringResource(Res.string.action_retry))
                        }
                        TextButton(
                            onClick = {
                                onDismissDownload()
                            },
                        ) {
                            Text(text = stringResource(Res.string.action_close))
                        }
                    },
                )
            }

            UpdateDownloadState.Success -> {
                val installing = installState is UpdateInstallState.Active
                val installed = installState == UpdateInstallState.Success
                GkAlertDialog(
                    title = {
                        UpdateDialogTitle(
                            title =
                                stringResource(
                                    when (installState) {
                                        UpdateInstallState.Success -> Res.string.update_installed
                                        is UpdateInstallState.Failure ->
                                            Res.string.update_install_failed
                                        UpdateInstallState.Idle,
                                        UpdateInstallState.Active -> Res.string.download_complete
                                    },
                                ),
                            onClose = onDismissDownload,
                            closeEnabled = !installing,
                        )
                    },
                    text = {
                        Column(
                            modifier =
                                Modifier.heightIn(max = 400.dp)
                                    .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text =
                                    buildString {
                                        downloadedVersion?.let { append("v$it\n\n") }
                                        append(
                                            when (installState) {
                                                UpdateInstallState.Success ->
                                                    stringResource(
                                                        Res.string.update_installed_description,
                                                    )
                                                is UpdateInstallState.Failure ->
                                                    installState.exception.displayMessage()
                                                UpdateInstallState.Idle,
                                                UpdateInstallState.Active ->
                                                    stringResource(
                                                        Res.string.update_ready_to_install,
                                                    )
                                            },
                                        )
                                    },
                            )
                        }
                    },
                    onDismissRequest = { if (!installing) onDismissDownload() },
                    textToButtonsSpacing = if (installed) 0.dp else null,
                    confirmButton = {
                        if (!installed) {
                            TextButton(onClick = onInstall, enabled = !installing) {
                                Text(
                                    text =
                                        stringResource(
                                            if (
                                                installCapability ==
                                                    PackageInstallCapability.Available
                                            )
                                                Res.string.update_system_install
                                            else Res.string.action_install,
                                        ),
                                )
                            }
                            if (installCapability == PackageInstallCapability.Available) {
                                TextButton(onClick = onInternalInstall, enabled = !installing) {
                                    Text(
                                        text =
                                            stringResource(
                                                if (installing) Res.string.update_installing
                                                else Res.string.action_install,
                                            ),
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun UpdateDialogTitle(
    title: String,
    onClose: () -> Unit,
    closeEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f))
        GkIconButton(
            imageVector = GkIcons.Close,
            onClick = onClose,
            modifier = Modifier.size(48.dp),
            enabled = closeEnabled,
            contentDescription = stringResource(Res.string.action_close),
        )
    }
}

@Composable
private fun UpdateVersionButtons(
    onIgnore: () -> Unit,
    onSnooze: () -> Unit,
    onDownload: () -> Unit,
) {
    // 三按钮等宽一行：默认左右内边距 24dp 会把文字区挤到折行，
    // 收窄内边距，文字单行不折、放不下自动缩小字号（英文更长、系统字体放大也不折）。
    val buttonPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onIgnore,
            modifier = Modifier.weight(1f),
            contentPadding = buttonPadding,
        ) {
            UpdateButtonText(stringResource(Res.string.update_never_prompt))
        }
        OutlinedButton(
            onClick = onSnooze,
            modifier = Modifier.weight(1f),
            contentPadding = buttonPadding,
        ) {
            UpdateButtonText(stringResource(Res.string.update_snooze_prompt))
        }
        Button(
            onClick = onDownload,
            modifier = Modifier.weight(1f),
            contentPadding = buttonPadding,
        ) {
            UpdateButtonText(stringResource(Res.string.update_now))
        }
    }
}

@Composable
private fun UpdateButtonText(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp),
    )
}
