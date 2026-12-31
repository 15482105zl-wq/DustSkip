package li.gkd.app.network

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Update-check decisions: a race that did not hear from every
 * route is incomplete (never "already latest"), and a corrupt
 * ignore list parses to null so the caller can heal the file.
 */
class UpdateCheckPolicyTest {

    @Test
    fun allRoutesAnsweredIsComplete() {
        assertFalse(
            UpdateCheckPolicy.isIncomplete(
                received = 4,
                total = 4,
                hasFailure = false,
            ),
        )
    }

    @Test
    fun slowRouteBeyondGraceIsIncomplete() {
        assertTrue(
            UpdateCheckPolicy.isIncomplete(
                received = 1,
                total = 4,
                hasFailure = false,
            ),
        )
    }

    @Test
    fun failedRouteIsIncomplete() {
        assertTrue(
            UpdateCheckPolicy.isIncomplete(
                received = 4,
                total = 4,
                hasFailure = true,
            ),
        )
    }

    @Test
    fun corruptIgnoreListParsesToNull() {
        assertNull(UpdateCheckPolicy.parseIgnoredVersions("not json", 1723))
        assertNull(UpdateCheckPolicy.parseIgnoredVersions("[\"x\"]", 1723))
        assertNull(UpdateCheckPolicy.parseIgnoredVersions("{\"a\":1}", 1723))
    }

    @Test
    fun missingOrEmptyIgnoreListIsEmpty() {
        assertEquals(
            emptySet(),
            UpdateCheckPolicy.parseIgnoredVersions(null, 1723),
        )
        assertEquals(
            emptySet(),
            UpdateCheckPolicy.parseIgnoredVersions("[]", 1723),
        )
        assertEquals(
            emptySet(),
            UpdateCheckPolicy.parseIgnoredVersions("", 1723),
        )
    }

    @Test
    fun ignoreListPrunesCodesThatCanNeverPromptAgain() {
        assertEquals(
            setOf(1800),
            UpdateCheckPolicy.parseIgnoredVersions(
                "[1700,1723,1800]",
                currentCode = 1723,
            ),
        )
        // Test-build keys are compared against the test code and
        // formal keys are left alone.
        assertEquals(
            setOf(900_010, 1723),
            UpdateCheckPolicy.parseIgnoredVersions(
                "[900001,900010,1723]",
                currentCode = 900_005,
            ),
        )
    }
}
