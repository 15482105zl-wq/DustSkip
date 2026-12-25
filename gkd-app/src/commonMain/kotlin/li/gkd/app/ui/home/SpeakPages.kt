package li.gkd.app.ui.home

import androidx.compose.runtime.Composable

/** 念哪些应用 (DustSkip choose-apps page). Android only. */
@Composable expect fun SpeakAppsPage()

/** 朗读设置二级页：念什么/什么时候念/少打扰/声音. Android only. */
@Composable expect fun SpeakSettingsPage()

/** 朗读使用教程. Android only. */
@Composable expect fun SpeakTutorialPage()

/** 保活引导里的朗读通知栏开关. Android only. */
@Composable expect fun SpeakNotificationSwitchRow()
