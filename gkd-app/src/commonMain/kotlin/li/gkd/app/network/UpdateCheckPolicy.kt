package li.gkd.app.network

import kotlinx.serialization.json.Json

/**
 * Pure decisions behind the update check, kept apart from the
 * network and storage code so they can be tested directly.
 */
object UpdateCheckPolicy {
    /**
     * A multi-route check only proves "already latest" when every
     * route answered. Routes still in flight when the grace window
     * ends, or routes that failed, might be the ones carrying a
     * newer manifest, so the result is incomplete: it must not be
     * reported as latest and must not be recorded as a successful
     * check that suppresses the next one for a day.
     */
    fun isIncomplete(received: Int, total: Int, hasFailure: Boolean): Boolean =
        hasFailure || received < total

    /**
     * Parses the ignored-version list. Null means the stored text
     * is unreadable; the caller heals the file instead of failing
     * every future check and ignore action on the same corrupt
     * content. Entries at or below [currentCode] can never prompt
     * again and are pruned so the list does not grow forever.
     */
    fun parseIgnoredVersions(text: String?, currentCode: Int): Set<Int>? {
        if (text.isNullOrBlank()) return emptySet()
        val parsed =
            runCatching { Json.decodeFromString<Set<Int>>(text) }
                .getOrNull() ?: return null
        return parsed.filterTo(mutableSetOf()) { code ->
            // Test-build keys live above 900_000 and are compared
            // against the test code; formal keys against the
            // version code. The caller passes the matching current
            // code for its build kind, and keys from the other
            // kind are kept untouched.
            if ((code > 900_000) == (currentCode > 900_000)) {
                code > currentCode
            } else {
                true
            }
        }
    }
}
