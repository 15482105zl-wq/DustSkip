package li.gkd.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkScaffold

@Composable
fun HomePage() {
    val navigator = MainViewModel.requireCurrent().navigator
    val vm = viewModel { HomeViewModel() }
    DisposableEffect(vm, navigator) {
        navigator.bindHomeState(vm.homeState)
        onDispose { navigator.unbindHomeState(vm.homeState) }
    }
    val todayCount = vm.todayCountState.collectAsStateWithLifecycle()
    val last7Days = vm.last7DaysState.collectAsStateWithLifecycle()
    val subscriptions = vm.subscriptionsState.collectAsStateWithLifecycle()
    GkHomeHost(vm.homeState) { tab ->
        when (tab) {
            BottomNavItem.Settings -> settingsPage(vm)
            // 跳广告/朗读已改独立页（SkipAdsRoute/SpeakRoute），
            // 旧标签值落到这里时回首页，不留无返回的页面。
            else ->
                dashboardPage(vm, todayCount.value, last7Days.value, subscriptions.value)
        }
    }
}

/** 跳广告独立页：首页五行点进，返回回首页。页面 ViewModel 归本导航条目。 */
@Composable
fun SkipAdsPage() {
    val vm = viewModel { HomeViewModel() }
    val subscriptions = vm.subscriptionsState.collectAsStateWithLifecycle()
    val page = subsManagePage(vm, subscriptions.value)
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        floatingActionButton = page.floatingActionButton,
        content = page.content,
    )
}

/** 通知朗读独立页：首页五行点进，返回回首页。 */
@Composable
fun SpeakHomePage() {
    val page = speakPage()
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        floatingActionButton = page.floatingActionButton,
        content = page.content,
    )
}
