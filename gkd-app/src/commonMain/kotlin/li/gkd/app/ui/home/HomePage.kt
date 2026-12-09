package li.gkd.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.navigation.OnboardingRoute

@Composable
fun HomePage() {
    val navigator = MainViewModel.requireCurrent().navigator
    val vm = viewModel { HomeViewModel() }
    DisposableEffect(vm, navigator) {
        navigator.bindHomeState(vm.homeState)
        onDispose { navigator.unbindHomeState(vm.homeState) }
    }
    val apps = vm.appsState.collectAsStateWithLifecycle()
    val subscriptions = vm.subscriptionsState.collectAsStateWithLifecycle()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    // 首次打开走一站式权限引导（只自动推一次；跳过也算完成，可在功能页重开）。
    var onboardingPushed by remember { mutableStateOf(false) }
    LaunchedEffect(store.onboardingCompleted, onboardingPushed) {
        if (!store.onboardingCompleted && !onboardingPushed) {
            onboardingPushed = true
            navigator.navigate(OnboardingRoute)
        }
    }
    GkHomeHost(vm.homeState) { tab ->
        when (tab) {
            BottomNavItem.Dashboard -> dashboardPage(vm)
            BottomNavItem.Features -> featuresPage(vm)
            BottomNavItem.AppList -> appListPage(vm, apps.value)
            BottomNavItem.SubsManage -> subsManagePage(vm, subscriptions.value)
            BottomNavItem.Settings -> settingsPage(vm)
        }
    }
}
