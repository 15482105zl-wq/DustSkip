package li.gkd.app.calldnd

/**
 * Allowed-network-types mask conversion, retained only to restore
 * the original network types recorded by beta builds, for
 * `cmd phone get/set-allowed-network-types-for-users`.
 *
 * Adapted from GhostMode (Foxlape/GhostMode) NetworkMask.kt,
 * 已修改：Modified from the original GhostMode implementation.
 * licensed under the Apache License, Version 2.0. The getter prints a
 * `|`-separated list of network type names on current builds (older
 * builds print the binary string); the setter takes a binary string
 * where bit `n - 1` enables network type `n`
 * (TelephonyManager.NETWORK_TYPE_*).
 */
object NetworkMask {
    private const val MASK_LENGTH = 20
    private val BINARY_PATTERN = Regex("(?<![0-9])[01]{16,32}(?![0-9])")

    private val NETWORK_TYPE_BY_NAME: Map<String, Int> =
        mapOf(
                "GPRS" to 1,
                "EDGE" to 2,
                "UMTS" to 3,
                "CDMA" to 4,
                "CDMA - EvDo rev. 0" to 5,
                "CDMA - EvDo rev. A" to 6,
                "CDMA - 1xRTT" to 7,
                "HSDPA" to 8,
                "HSUPA" to 9,
                "HSPA" to 10,
                "iDEN" to 11,
                "CDMA - EvDo rev. B" to 12,
                "LTE" to 13,
                "CDMA - eHRPD" to 14,
                "HSPA+" to 15,
                "GSM" to 16,
                "TD_SCDMA" to 17,
                "IWLAN" to 18,
                "LTE_CA" to 19,
                "NR" to 20,
            )
            .mapKeys { (name, _) -> name.lowercase() }

    /**
     * Parses getter output (binary string or name list) into the binary
     * mask string. Returns null when nothing recognisable was printed,
     * including name lists with unknown tokens: an incomplete conversion
     * must never be written back as the original value.
     */
    fun parse(output: String): String? {
        BINARY_PATTERN.findAll(output).lastOrNull()?.let {
            return it.value.padStart(MASK_LENGTH, '0')
        }
        val tokens =
            output
                .lineSequence()
                .flatMap { line -> line.split('|', ',').asSequence() }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
        if (tokens.isEmpty()) return null
        val types = tokens.map { NETWORK_TYPE_BY_NAME[it.lowercase()] ?: return null }.toSet()
        return fromTypes(types)
    }

    fun fromTypes(types: Set<Int>): String {
        val value = types.fold(0L) { acc, type -> acc or (1L shl (type - 1)) }
        return java.lang.Long.toBinaryString(value).padStart(MASK_LENGTH, '0')
    }

    fun toTypes(mask: String): Set<Int> {
        val value = mask.toLongOrNull(radix = 2) ?: return emptySet()
        return (1..63).filter { type -> value and (1L shl (type - 1)) != 0L }.toSet()
    }

    /** Two masks match when they enable the same network types. */
    fun sameTypes(first: String, second: String): Boolean = toTypes(first) == toTypes(second)
}
