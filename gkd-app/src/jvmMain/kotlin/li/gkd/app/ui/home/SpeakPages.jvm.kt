package li.gkd.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.stringResource

// Notification reading is Android only; there is no Desktop equivalent.
@Composable
private fun SpeakUnsupportedPage() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(Res.string.platform_action_unsupported))
    }
}

@Composable actual fun SpeakAppsPage() = SpeakUnsupportedPage()

@Composable actual fun SpeakSettingsPage() = SpeakUnsupportedPage()

@Composable actual fun SpeakTutorialPage() = SpeakUnsupportedPage()

@Composable actual fun SpeakNotificationSwitchRow() {}
