package li.gkd.app.calldnd

/**
 * Allowed-network-types mask conversion for
 * `cmd phone get/set-allowed-network-types-for-users`: turn-on
 * records each slot's original mask, locks it to the data
 * types below so circuit-switched fallback cannot ring
 * through, and restore writes the recorded original back.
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

    /**
     * Two masks match when they enable the same network
     * types. An empty type set on either side matches
     * nothing: two unparseable/empty masks must never
     * confirm each other as restored.
     */
    fun sameTypes(first: String, second: String): Boolean {
        val firstTypes = toTypes(first)
        val secondTypes = toTypes(second)
        return firstTypes.isNotEmpty() &&
            secondTypes.isNotEmpty() &&
            firstTypes == secondTypes
    }

    /**
     * Circuit-switched fallback types (2G/3G voice): GPRS 1,
     * EDGE 2, UMTS 3, CDMA 4, EvDo rev.0 5, EvDo rev.A 6,
     * 1xRTT 7, HSDPA 8, HSUPA 9, HSPA 10, iDEN 11, EvDo
     * rev.B 12, eHRPD 14, HSPA+ 15, GSM 16, TD-SCDMA 17.
     * None of these may stay allowed while the restriction is
     * on, or a call can fall back to them and ring.
     */
    val CS_FALLBACK_TYPES: Set<Int> =
        setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 14, 15, 16, 17)

    /** Data types kept while locked: LTE 13, LTE_CA 19, NR 20. */
    val DATA_TYPES: Set<Int> = setOf(13, 19, 20)

    /**
     * The locked mask for an original: the original types
     * intersected with [DATA_TYPES], so mobile data keeps
     * working on whatever of 4G/5G the slot originally had
     * (no NR originally means LTE + LTE_CA only, never an
     * invented NR). Null when the intersection is empty —
     * locking would kill data too, so turn-on must fail
     * instead of half-applying.
     */
    fun lockedMask(originalBinary: String): String? {
        val kept = toTypes(originalBinary) intersect DATA_TYPES
        return if (kept.isEmpty()) null else fromTypes(kept)
    }

    /**
     * Read-back confirmation that a slot is really locked:
     * no circuit-switched fallback type remains allowed, and
     * every data type the lock was supposed to keep is still
     * allowed (data must not be collateral damage). Extra
     * non-fallback types a ROM reports (e.g. IWLAN) do not
     * fail the check; a missing kept type does.
     */
    fun maskLockConfirmed(
        readBackBinary: String,
        lockedBinary: String,
    ): Boolean {
        val readBack = toTypes(readBackBinary)
        return readBack.isNotEmpty() &&
            toTypes(lockedBinary).isNotEmpty() &&
            readBack.none { it in CS_FALLBACK_TYPES } &&
            readBack.containsAll(toTypes(lockedBinary))
    }

    /**
     * Whether a lock step counts as done: the set-mask
     * command must have succeeded, and the read-back must
     * either confirm the lock or be unreadable (null: the
     * getter failed or printed nothing parseable — accepted
     * on command success, same rule as the IMS read-back,
     * never a dial test). A readable mask that still allows
     * a fallback type, or lost a kept data type, is an
     * explicitly wrong state and fails, so turn-on rolls
     * back instead of half-applying.
     */
    /**
     * Whether a mask looks like our lock (or a manual 4G/5G-only
     * setting): only data types (plus IWLAN) allowed, no 2G/3G
     * fallback. Emergency restore uses this to decide whether
     * writing the automatic mask back is warranted; a mask that
     * still allows fallback types is left exactly as the user
     * set it.
     */
    fun looksLocked(binary: String): Boolean {
        val types = toTypes(binary)
        return types.isNotEmpty() &&
            types.none { it in CS_FALLBACK_TYPES } &&
            types.any { it in DATA_TYPES } &&
            types.all { it in DATA_TYPES || it == 18 }
    }

    /** Automatic all-types mask emergency restore writes back. */
    fun automaticMask(): String = fromTypes((1..20).toSet())

    fun maskLockAccepted(
        setSucceeded: Boolean,
        readBackBinary: String?,
        lockedBinary: String,
    ): Boolean = setSucceeded &&
        toTypes(lockedBinary).isNotEmpty() &&
        (readBackBinary == null ||
            maskLockConfirmed(readBackBinary, lockedBinary))
}
