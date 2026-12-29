package li.gkd.app.ui.navigation

import androidx.navigation3.runtime.NavBackStack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import li.gkd.app.logging.LogUtils
import li.gkd.app.ui.home.BottomNavItem
import li.gkd.app.ui.home.HomeState
import li.songe.codeorigin.CallSite

class AppNavigator(private val scope: CoroutineScope) {
    val backStack: List<AppNavEntry>
        field = NavBackStack(AppNavEntry(HomeRoute))

    private var homeState: HomeState? = null
    private var pendingHomeTab: BottomNavItem? = null

    val selectedHomeTab: BottomNavItem
        get() = homeState?.selectedTab?.value ?: pendingHomeTab ?: BottomNavItem.Dashboard

    fun bindHomeState(state: HomeState) {
        homeState = state
        pendingHomeTab?.let(state::selectTab)
        pendingHomeTab = null
    }

    fun unbindHomeState(state: HomeState) {
        if (homeState === state) {
            pendingHomeTab = state.selectedTab.value
            homeState = null
        }
    }

    val topEntry
        get() = backStack.last()

    val topRoute
        get() = topEntry.route

    fun pop(
        @CallSite loc: String = "",
        entry: AppNavEntry = topEntry,
    ) {
        scope.launch {
            if (backStack.size > 1 && topEntry === entry) {
                val old = backStack.removeAt(backStack.lastIndex)
                LogUtils.i(
                    "pop: ${old.route} -> $topRoute",
                    loc = loc,
                )
            }
        }
    }

    fun navigate(route: AppRoute, replaced: Boolean = false, @CallSite loc: String = "") {
        scope.launch {
            if (route != topRoute) {
                val old = topRoute
                val entry = AppNavEntry(route)
                if (replaced) backStack[backStack.lastIndex] = entry else backStack.add(entry)
                LogUtils.i(
                    "navigate: $old -> $topRoute",
                    loc = loc,
                )
            }
        }
    }

    fun openWebPage(url: String) = navigate(WebViewRoute(url))

    fun openPage(link: GkdLink.Page) {
        if (link.route == MatchDebugRoute) {
            scope.launch {
                val route = link.route
                val index = backStack.indexOfLast { it.route == route }
                if (index < 0) {
                    if (topRoute != AdvancedPageRoute) {
                        if (topRoute == HomeRoute) {
                            selectHomeTab(BottomNavItem.Settings.key)
                        }
                        backStack.add(AppNavEntry(AdvancedPageRoute))
                    }
                    backStack.add(AppNavEntry(route))
                } else {
                    backStack.subList(index + 1, backStack.size).clear()
                }
            }
        } else {
            navigate(link.route)
        }
    }

    fun openHome(tabKey: Int?) {
        scope.launch {
            // 旧深链 tab=1/2（跳广告/朗读标签已删）落到各自独立页，
            // 底部选中回首页，返回即回首页五行。
            val legacyRoute = legacyTabRoute(tabKey)
            selectHomeTab(if (legacyRoute != null) BottomNavItem.Dashboard.key else tabKey)
            backStack.subList(1, backStack.size).clear()
            if (legacyRoute != null) backStack.add(AppNavEntry(legacyRoute))
        }
    }

    fun reset(route: AppRoute? = null, homeTabKey: Int? = null) {
        scope.launch {
            backStack.clear()
            backStack.add(AppNavEntry(HomeRoute))
            val legacyRoute = if (route == null) legacyTabRoute(homeTabKey) else null
            val target = route ?: legacyRoute
            if (target != null && target != HomeRoute) backStack.add(AppNavEntry(target))
            selectHomeTab(
                if (legacyRoute != null) BottomNavItem.Dashboard.key else homeTabKey
            )
        }
    }

    private fun legacyTabRoute(tabKey: Int?): AppRoute? =
        when (tabKey) {
            BottomNavItem.SkipAds.key -> SkipAdsRoute
            BottomNavItem.Speak.key -> SpeakRoute
            else -> null
        }

    private fun selectHomeTab(tabKey: Int?) {
        val tab = BottomNavItem.allSubObjects.firstOrNull { it.key == tabKey } ?: return
        val state = homeState
        if (state == null) pendingHomeTab = tab else state.selectTab(tab)
    }

    fun popFromFirst(predicate: (AppRoute) -> Boolean) = scope.launch {
        val first = backStack.indexOfFirst { predicate(it.route) }
        if (first > 0) backStack.subList(first, backStack.size).clear()
    }
}
