package com.jeffgrove.jeepdashboard

enum class GaugeZone(val enlargement: Float) {
    NEUTRAL(1f), NORMAL(1f), CAUTION(1.15f), CRITICAL(1.15f);

    fun numberVisible(nowMs: Long): Boolean = this != CRITICAL || (nowMs / 500L) % 2L == 0L
}

data class GaugeBand(val lower: Double, val upper: Double, val zone: GaugeZone)

enum class GaugeSpec(
    val field: LiveField,
    val minimum: Double,
    val nominal: Double,
    val maximum: Double,
    val tick: Double
) {
    COOLANT(LiveField.COOLANT, 100.0, 210.0, 260.0, 10.0),
    TRANSMISSION(LiveField.TRANSMISSION, 80.0, 185.0, 260.0, 10.0),
    OIL(LiveField.OIL, 0.0, 30.0, 80.0, 5.0),
    VOLTAGE(LiveField.VOLTAGE, 10.0, 14.0, 16.0, 0.5);

    val label: String get() = this.field.label
    val unit: String get() = this.field.unit

    fun angle(value: Double): Double = 90.0 * (value - nominal) / maxOf(nominal - minimum, maximum - nominal)

    private fun band(lo: Double, hi: Double, zone: GaugeZone) = GaugeBand(lo, hi, zone)

    // Provisional display bands, not manufacturer-certified warning thresholds.
    fun bands(rpm: Double?): List<GaugeBand> {
        val neutral = GaugeZone.NEUTRAL
        val normal = GaugeZone.NORMAL
        val caution = GaugeZone.CAUTION
        val critical = GaugeZone.CRITICAL
        return when (this) {
            COOLANT -> listOf(band(100.0, 190.0, neutral), band(190.0, 235.0, normal),
                band(235.0, 248.0, caution), band(248.0, 260.0, critical))
            TRANSMISSION -> listOf(band(80.0, 160.0, neutral), band(160.0, 215.0, normal),
                band(215.0, 240.0, caution), band(240.0, 260.0, critical))
            OIL -> {
                val cautionEnd = if ((rpm ?: 0.0) > 2500) 30.0 else 20.0
                listOf(band(0.0, 8.0, critical), band(8.0, cautionEnd, caution),
                    band(cautionEnd, 65.0, normal), band(65.0, 80.0, neutral))
            }
            VOLTAGE -> listOf(band(10.0, 11.8, critical), band(11.8, 12.8, caution),
                band(12.8, 14.8, normal), band(14.8, 15.3, caution), band(15.3, 16.0, critical))
        }
    }

    fun zone(value: Double?, rpm: Double?): GaugeZone {
        if (value == null || !value.isFinite()) return GaugeZone.NEUTRAL
        // Suppress engine-running warnings when RPM is missing or the engine is off.
        // The static reference bands remain visible in both cases.
        if ((this == OIL || this == VOLTAGE) && (rpm == null || !rpm.isFinite() || rpm <= 0))
            return GaugeZone.NEUTRAL
        return bands(rpm).let { bands ->
            val v = value.coerceIn(minimum, maximum)
            bands.firstOrNull { v >= it.lower && v < it.upper }?.zone ?: bands.last().zone
        }
    }
}
