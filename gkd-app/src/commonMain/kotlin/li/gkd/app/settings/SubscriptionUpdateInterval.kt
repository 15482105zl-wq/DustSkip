package li.gkd.app.settings

object SubscriptionUpdateInterval {
    const val Paused = -1L
    const val Daily = 86_400_000L
    const val EveryThreeDays = Daily * 3
    const val Weekly = Daily * 7
    const val Monthly = Daily * 30

    /** 已存的旧值（比如删掉的每年）回落到每天。 */
    fun normalize(value: Long): Long =
        if (
            value == Paused || value == Daily || value == EveryThreeDays || value == Weekly ||
                value == Monthly
        ) {
            value
        } else {
            Daily
        }
}
