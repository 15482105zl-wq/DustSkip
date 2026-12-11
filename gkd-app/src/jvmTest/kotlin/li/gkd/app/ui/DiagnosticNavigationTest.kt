package li.gkd.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import li.gkd.app.ui.home.BottomNavItem
import li.gkd.app.ui.navigation.AdvancedPageRoute
import li.gkd.app.ui.navigation.AppNavigator
import li.gkd.app.ui.navigation.GkdLink
import li.gkd.app.ui.navigation.HomeRoute
import li.gkd.app.ui.navigation.MatchDebugRoute

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticNavigationTest {
    @Test
    fun diagnosticsNotificationOpensWithAdvancedPageBehindIt() = runTest {
        val navigator = AppNavigator(this)
        val link = GkdLink.parse("gkd://page/matching-diagnostics") as GkdLink.Page
        navigator.openPage(link)
        runCurrent()
        val records = navigator.topEntry
        assertEquals(BottomNavItem.Settings, navigator.selectedHomeTab)
        assertEquals(
            listOf(HomeRoute, AdvancedPageRoute, MatchDebugRoute),
            navigator.backStack.map { it.route },
        )
        repeat(2) {
            navigator.openPage(link)
            runCurrent()
            assertSame(records, navigator.topEntry)
            assertEquals(
                listOf(HomeRoute, AdvancedPageRoute, MatchDebugRoute),
                navigator.backStack.map { it.route },
            )
        }
    }

    @Test
    fun notificationPreservesPreviouslyOpenPageBelowAdvanced() = runTest {
        val navigator = AppNavigator(this)
        navigator.navigate(AdvancedPageRoute)
        runCurrent()
        val previous = navigator.topEntry

        navigator.openPage(GkdLink.Page(MatchDebugRoute))
        runCurrent()
        assertEquals(
            listOf(HomeRoute, AdvancedPageRoute, MatchDebugRoute),
            navigator.backStack.map { it.route },
        )
        assertSame(previous, navigator.backStack[1])
        assertEquals(BottomNavItem.Dashboard, navigator.selectedHomeTab)
    }
}
