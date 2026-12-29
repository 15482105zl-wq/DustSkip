package li.gkd.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import li.gkd.app.ui.navigation.GkdLink
import li.gkd.app.ui.navigation.CallDndRoute
import li.gkd.app.ui.navigation.MatchDebugRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.SkipAdsRoute
import li.gkd.app.ui.navigation.SpeakRoute
import li.gkd.app.ui.navigation.SnapshotPageRoute

class GkdLinkTest {
    @Test
    fun existingWebsiteLinksKeepTheirNavigationMeaning() {
        assertEquals(GkdLink.Home(2), GkdLink.parse("gkd://page?tab=%32"))
        assertEquals(GkdLink.Home(null), GkdLink.parse("gkd://page?tab=invalid"))
        assertEquals(
            GkdLink.Page(MatchDebugRoute),
            GkdLink.parse("gkd://page/matching-diagnostics"),
        )
        assertEquals(
            GkdLink.Page(CallDndRoute),
            GkdLink.parse("gkd://page/call-dnd"),
        )
        assertEquals(
            GkdLink.Page(PrivilegeServiceRoute),
            GkdLink.parse("gkd://page/4"),
        )
        assertEquals(
            GkdLink.Page(SnapshotPageRoute),
            GkdLink.parse("gkd://page/2"),
        )
        assertEquals(
            GkdLink.Page(SkipAdsRoute),
            GkdLink.parse("gkd://page/skip-ads"),
        )
        assertEquals(
            GkdLink.Page(SpeakRoute),
            GkdLink.parse("gkd://page/speak"),
        )
        assertEquals(GkdLink.WeChatScanner, GkdLink.parse("gkd://invoke/1"))
    }

    @Test
    fun removedPagesNoLongerParse() {
        for (value in
            listOf(
                "gkd://page/1",
                "gkd://page/3",
                "gkd://page/1?section=http",
                "gkd://page/1?section=diagnostics",
                "gkd://page/1?section=snapshot-button",
                "gkd://page/2?section=diagnostics",
            )) {
            assertNull(GkdLink.parse(value), value)
        }
    }

    @Test
    fun malformedAndUnknownLinksDoNotTriggerActions() {
        for (value in
            listOf(
                "https://page/1",
                "gkd://page/100",
                "gkd://invoke/2",
                "gkd://page?tab=%ZZ",
                "gkd://page/1?section=%ZZ",
            )) {
            assertNull(GkdLink.parse(value), value)
        }
    }
}
