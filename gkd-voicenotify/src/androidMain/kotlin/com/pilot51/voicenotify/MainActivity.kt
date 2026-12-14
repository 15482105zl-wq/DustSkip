/*
 * Copyright 2011-2025 Mark Injerd
 * 已修改：Modified for DustSkip
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.pilot51.voicenotify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pilot51.voicenotify.prefs.db.App
import com.pilot51.voicenotify.ui.AppListActions
import com.pilot51.voicenotify.ui.AppListScreen
import com.pilot51.voicenotify.ui.IPreferencesViewModel
import com.pilot51.voicenotify.ui.MainScreen
import com.pilot51.voicenotify.ui.PreferencesPreviewVM
import com.pilot51.voicenotify.ui.PreferencesViewModel
import com.pilot51.voicenotify.ui.TtsConfigScreen
import com.pilot51.voicenotify.ui.VNPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
	companion object {
		/** Intent extra: which screen AppMain starts on ("APP_LIST" opens the app list). */
		const val EXTRA_START_SCREEN = "voicenotify_start_screen"
		const val SCREEN_APP_LIST = "APP_LIST"
		/**
		 * Intent extra: host-resolved dark theme (from the app's theme mode setting).
		 * Absent means follow the system. The host (gkd-app) passes this; this
		 * module cannot depend on gkd-app, so the value arrives via Intent.
		 */
		const val EXTRA_DARK_THEME = "voicenotify_dark_theme"
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val vm: PreferencesViewModel by viewModels()
		lifecycleScope.launch(Dispatchers.IO) {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				vm.configuringSettingsComboState.collect {
					volumeControlStream = it.ttsStream!!
				}
			}
		}
		val startScreen = intent?.getStringExtra(EXTRA_START_SCREEN)
		val darkThemeOverride =
			if (intent.hasExtra(EXTRA_DARK_THEME)) intent.getBooleanExtra(EXTRA_DARK_THEME, false)
			else null
		setContent {
			CompositionLocalProvider(LocalVnDarkThemeOverride provides darkThemeOverride) {
				AppTheme {
					AppMain(startDestination = startScreen)
				}
			}
		}
	}
}

private enum class Screen(@StringRes val title: Int) {
	MAIN(R.string.vn_app_name),
	APP_LIST(R.string.app_list),
	TTS(R.string.tts)
}

/** Host-provided dark-theme override, read once from the launch Intent. */
private val LocalVnDarkThemeOverride = staticCompositionLocalOf<Boolean?> { null }

/**
 * DustSkip 绿色两套，和 gkd-app Theme.kt 同值（voicenotify 模块不能反向依赖 gkd-app，
 * 这里照抄常量，改 Theme.kt 时同步改这里）。深浅跟随宿主传入的主题模式：
 * 启动 Intent 带 EXTRA_DARK_THEME 时用它，否则跟随系统。
 */
private val LightColorScheme =
	lightColorScheme(
		primary = Color(0xFF15803D),
		onPrimary = Color.White,
		primaryContainer = Color(0xFFBBF7D0),
		onPrimaryContainer = Color(0xFF052E16),
		secondary = Color(0xFF16A34A),
		onSecondary = Color.White,
		secondaryContainer = Color(0xFFDCFCE7),
		onSecondaryContainer = Color(0xFF052E16),
		tertiary = Color(0xFF0D9488),
		onTertiary = Color.White,
		tertiaryContainer = Color(0xFFCCFBF1),
		onTertiaryContainer = Color(0xFF042F2E),
		background = Color(0xFFEEF6F1),
		onBackground = Color(0xFF0F2A1D),
		surface = Color(0xFFEEF6F1),
		onSurface = Color(0xFF0F2A1D),
		surfaceVariant = Color(0xFFDCEDE1),
		onSurfaceVariant = Color(0xFF4B6657),
		surfaceContainer = Color(0xFFE8F3EB),
		surfaceContainerLow = Color(0xFFF2F8F3),
		surfaceContainerHigh = Color(0xFFDFF0E3),
		surfaceContainerHighest = Color(0xFFD5EADD),
		surfaceContainerLowest = Color.White,
		outline = Color(0xFF8AA892),
		outlineVariant = Color(0xFFC4D8C9),
		error = Color(0xFFB3261E),
		onError = Color.White,
		errorContainer = Color(0xFFF9DEDC),
		onErrorContainer = Color(0xFF410E0B),
		inverseSurface = Color(0xFF0F2A1D),
		inverseOnSurface = Color(0xFFE8F5EC),
		inversePrimary = Color(0xFF86EFAC),
	)

private val DarkColorScheme =
	darkColorScheme(
		primary = Color(0xFF4ADE80),
		onPrimary = Color(0xFF04170D),
		primaryContainer = Color(0xFF166534),
		onPrimaryContainer = Color(0xFFDCFCE7),
		secondary = Color(0xFF22C55E),
		onSecondary = Color(0xFF04170D),
		secondaryContainer = Color(0xFF14532D),
		onSecondaryContainer = Color(0xFFBBF7D0),
		tertiary = Color(0xFF14B8A6),
		onTertiary = Color(0xFF04170D),
		tertiaryContainer = Color(0xFF134E4A),
		onTertiaryContainer = Color(0xFFCCFBF1),
		background = Color(0xFF07140E),
		onBackground = Color(0xFFE8F5EC),
		surface = Color(0xFF0B1F15),
		onSurface = Color(0xFFE8F5EC),
		surfaceVariant = Color(0xFF122B1E),
		onSurfaceVariant = Color(0xFF9DB8A8),
		surfaceContainer = Color(0xFF0E2418),
		surfaceContainerLow = Color(0xFF0A1C12),
		surfaceContainerHigh = Color(0xFF142E21),
		surfaceContainerHighest = Color(0xFF1A3828),
		surfaceContainerLowest = Color(0xFF050F0A),
		outline = Color(0xFF2E4B3C),
		outlineVariant = Color(0xFF1D3327),
		error = Color(0xFFF2B8B5),
		onError = Color(0xFF601410),
		errorContainer = Color(0xFF8C1D18),
		onErrorContainer = Color(0xFFF9DEDC),
		inverseSurface = Color(0xFFE8F5EC),
		inverseOnSurface = Color(0xFF0F2A1D),
		inversePrimary = Color(0xFF166534),
	)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
	val darkTheme = LocalVnDarkThemeOverride.current ?: isSystemInDarkTheme()
	MaterialTheme(
		colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
		typography = MaterialTheme.typography.copy(
			// Increased font size for dialog buttons
			labelLarge = TextStyle(
				fontFamily = FontFamily.SansSerif,
				fontWeight = FontWeight.Medium,
				fontSize = 20.sp,
				lineHeight = 20.sp,
				letterSpacing = 0.1.sp,
			)
		),
	) {
		CompositionLocalProvider(
			LocalContentColor provides
				if (darkTheme) DarkColorScheme.onSurface else LightColorScheme.onSurface,
			content = content,
		)
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppBar(
	currentScreen: Screen,
	configApp: App?,
	canNavigateBack: Boolean,
	navigateUp: () -> Unit,
	modifier: Modifier = Modifier
) {
	TopAppBar(
		title = {
			Text(configApp?.run {
				stringResource(R.string.app_overrides, label)
			} ?: stringResource(currentScreen.title))
		},
		modifier = modifier,
		navigationIcon = {
			if (canNavigateBack) {
				IconButton(onClick = navigateUp) {
					Icon(
						imageVector = Icons.AutoMirrored.Filled.ArrowBack,
						contentDescription = stringResource(R.string.back)
					)
				}
			}
		},
		actions = {
			if (currentScreen == Screen.APP_LIST) {
				AppListActions()
			}
		},
		colors = TopAppBarDefaults.mediumTopAppBarColors(
			containerColor = MaterialTheme.colorScheme.primaryContainer
		)
	)
}

@Composable
fun AppMain(
	vm: IPreferencesViewModel = viewModel<PreferencesViewModel>(),
	startDestination: String? = null,
) {
	val navController = rememberNavController()
	val backStackEntry by navController.currentBackStackEntryAsState()
	val currentScreen = Screen.valueOf(
		backStackEntry?.destination?.route?.substringBefore("?") ?: Screen.MAIN.name
	)
	val appPkg = backStackEntry?.arguments?.getString("appPkg")
	val configApp = remember(appPkg) { appPkg?.let { vm.getApp(it) } }
	LaunchedEffect(appPkg) {
		vm.setCurrentConfigApp(configApp)
	}
	val initialScreen = remember(startDestination) {
		runCatching { Screen.valueOf(startDestination ?: Screen.MAIN.name) }
			.getOrDefault(Screen.MAIN)
	}
	val argsAppPkg = listOf(
		navArgument("appPkg") {
			type = NavType.StringType
			nullable = true
		}
	)
	Scaffold(
		topBar = {
			AppBar(
				currentScreen = currentScreen,
				configApp = configApp,
				canNavigateBack = navController.previousBackStackEntry != null,
				navigateUp = navController::navigateUp
			)
		}
	) { innerPadding ->
		NavHost(
			navController = navController,
			startDestination = initialScreen.name,
			modifier = Modifier.padding(innerPadding)
		) {
			composable(
				route = "${Screen.MAIN.name}?appPkg={appPkg}",
				arguments = argsAppPkg
			) {
				MainScreen(
					vm = vm,
					configApp = configApp,
					onClickAppList = { navController.navigate(Screen.APP_LIST.name) },
					onClickTtsConfig = {
						navController.navigate("${Screen.TTS.name}?appPkg=$appPkg")
					}
				)
			}
			composable(route = Screen.APP_LIST.name) {
				AppListScreen(
					onConfigureApp = { app ->
						navController.navigate("${Screen.MAIN.name}?appPkg=${app.packageName}")
					}
				)
			}
			composable(
				route = "${Screen.TTS.name}?appPkg={appPkg}",
				arguments = argsAppPkg
			) {
				TtsConfigScreen(vm)
			}
		}
	}
}

@VNPreview
@Composable
private fun AppPreview() {
	AppTheme {
		AppMain(PreferencesPreviewVM)
	}
}
