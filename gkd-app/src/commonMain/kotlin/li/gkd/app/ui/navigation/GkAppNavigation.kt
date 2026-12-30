package li.gkd.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavEntry
import li.gkd.app.ui.ImagePreviewPage
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.PrivilegeServicePage
import li.gkd.app.ui.WebViewPage
import li.gkd.app.ui.crash.CrashReportPage
import li.gkd.app.ui.home.ActionToastPage
import li.gkd.app.ui.home.BlockA11ySetupPage
import li.gkd.app.ui.home.HomePage
import li.gkd.app.ui.home.SkipAdsPage
import li.gkd.app.ui.home.SpeakHomePage
import li.gkd.app.ui.home.NotificationTextPage
import li.gkd.app.ui.home.PermissionOwner
import li.gkd.app.ui.home.PermissionSetupPage
import li.gkd.app.ui.home.RestrictedSettingsPage
import li.gkd.app.ui.home.SpeakAppsPage
import li.gkd.app.ui.home.SpeakSettingsPage
import li.gkd.app.ui.home.SpeakTutorialPage
import li.gkd.app.ui.log.MatchDebugPage
import li.gkd.app.ui.settings.AboutPage
import li.gkd.app.ui.settings.AdvancedPage
import li.gkd.app.ui.settings.CallDndPage
import li.gkd.app.ui.settings.CarrierQuietPage
import li.gkd.app.ui.settings.IslandPage
import li.gkd.app.ui.settings.PrivacyInfoPage
import li.gkd.app.ui.settings.AppWhitelistPage
import li.gkd.app.ui.settings.ServiceScopeAppListPage
import li.gkd.app.ui.settings.ServiceScopeKind
import li.gkd.app.ui.settings.WorkModePage
import li.gkd.app.ui.snapshot.SnapshotPage
import li.gkd.app.ui.snapshot.SnapshotPreviewPage
import li.gkd.app.ui.snapshot.SnapshotSettingsPage
import li.gkd.app.ui.subscription.ActionLogPage
import li.gkd.app.ui.subscription.AppConfigPage
import li.gkd.app.ui.subscription.CategoryEditorPage
import li.gkd.app.ui.subscription.RuleExcludeEditorPage
import li.gkd.app.ui.subscription.SubsAppGroupListPage
import li.gkd.app.ui.subscription.SubsAppListPage
import li.gkd.app.ui.subscription.SubsCategoryGroupPage
import li.gkd.app.ui.subscription.SubsCategoryPage
import li.gkd.app.ui.subscription.SubsGlobalGroupExcludePage
import li.gkd.app.ui.subscription.SubsGlobalGroupListPage
import li.gkd.app.ui.subscription.UpsertRuleGroupPage

/** Shared production route registry for both hosts. */
@Composable
fun GkAppNavigation() {
    val mainVm = MainViewModel.requireCurrent()
    GkNavigation(mainVm.navigator.backStack, mainVm.navigator::pop) { entry ->
        val route = entry.route
        NavEntry(
            entry,
            contentKey = entry.id,
            metadata = route.transition.toMetadata(),
        ) {
            when (route) {
                is SubsAppListRoute -> SubsAppListPage(route)
                is SubsAppGroupListRoute -> SubsAppGroupListPage(route)
                is SubsGlobalGroupListRoute -> SubsGlobalGroupListPage(route)
                is SubsGlobalGroupExcludeRoute -> SubsGlobalGroupExcludePage(route)
                is SubsCategoryRoute -> SubsCategoryPage(route)
                is SubsCategoryGroupRoute -> SubsCategoryGroupPage(route)
                is RuleExcludeEditorRoute -> RuleExcludeEditorPage(route)
                is AppConfigRoute -> AppConfigPage(route)
                is ActionLogRoute -> ActionLogPage(route)
                is UpsertRuleGroupRoute -> UpsertRuleGroupPage(route)
                is CategoryEditorRoute -> CategoryEditorPage(route)
                is WebViewRoute -> WebViewPage(route)
                is ImagePreviewRoute -> ImagePreviewPage(route)

                BlockA11yAppListRoute -> ServiceScopeAppListPage(ServiceScopeKind.Disabled)
                CompanionScopeAppListRoute -> ServiceScopeAppListPage(ServiceScopeKind.Companion)
                EditBlockAppListRoute -> AppWhitelistPage()
                HomeRoute -> HomePage()
                ActionToastRoute -> ActionToastPage()
                NotificationTextRoute -> NotificationTextPage()
                WorkModeRoute -> WorkModePage()
                SpeakAppsRoute -> SpeakAppsPage()
                SpeakSettingsRoute -> SpeakSettingsPage()
                SpeakTutorialRoute -> SpeakTutorialPage()
                AboutRoute -> AboutPage()
                PrivacyInfoRoute -> PrivacyInfoPage()
                BlockA11ySetupRoute -> BlockA11ySetupPage()
                PermissionSetupRoute -> PermissionSetupPage()
                RestrictedSettingsRoute -> RestrictedSettingsPage()
                AdvancedPageRoute -> AdvancedPage()
                CallDndRoute -> CallDndPage()
                CarrierQuietRoute -> CarrierQuietPage()
                IslandRoute -> IslandPage()
                SkipAdsRoute -> SkipAdsPage()
                SpeakRoute -> SpeakHomePage()
                SpeakPermissionSetupRoute -> PermissionSetupPage(PermissionOwner.Speak)
                MatchDebugRoute -> MatchDebugPage()
                SnapshotPageRoute -> SnapshotPage()
                is SnapshotPreviewRoute -> SnapshotPreviewPage(route)
                SnapshotSettingsRoute -> SnapshotSettingsPage()
                PrivilegeServiceRoute -> PrivilegeServicePage()
                CrashReportRoute -> CrashReportPage()
            }
        }
    }
}
