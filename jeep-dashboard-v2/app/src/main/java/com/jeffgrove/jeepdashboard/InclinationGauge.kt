package com.jeffgrove.jeepdashboard

/** The customer's warning preferences, NOT vehicle stability or rollover limits. */
data class InclinationConfig(
    val pitchDownWarning: Double = 28.0,
    val pitchDownCritical: Double = 33.0,
    val pitchUpWarning: Double = 30.0,
    val pitchUpCritical: Double = 36.0,
    val rollWarning: Double = 20.0,
    val rollCritical: Double = 24.0
) {
    fun valid(): Boolean = validPair(pitchDownWarning, pitchDownCritical, 40.0) &&
        validPair(pitchUpWarning, pitchUpCritical, 40.0) &&
        validPair(rollWarning, rollCritical, 30.0)

    private fun validPair(warning: Double, critical: Double, limit: Double): Boolean =
        warning.isFinite() && critical.isFinite() && warning > 0.0 && warning < critical && critical < limit

    fun pitchSpec() = LinearGaugeSpec("Pitch", 40, pitchDownWarning, pitchDownCritical, pitchUpWarning, pitchUpCritical)
    fun rollSpec() = LinearGaugeSpec("Roll", 30, rollWarning, rollCritical, rollWarning, rollCritical)
}

data class LinearGaugeSpec(
    val label: String,
    val limit: Int,
    val negativeWarning: Double,
    val negativeCritical: Double,
    val positiveWarning: Double,
    val positiveCritical: Double
) {
    fun zone(value: Double?): GaugeZone {
        if (value == null || !value.isFinite()) return GaugeZone.NEUTRAL
        return when {
            value <= -negativeCritical || value >= positiveCritical -> GaugeZone.CRITICAL
            value <= -negativeWarning || value >= positiveWarning -> GaugeZone.CAUTION
            else -> GaugeZone.NORMAL
        }
    }

    fun bands(): List<GaugeBand> = listOf(
        GaugeBand(-limit.toDouble(), -negativeCritical, GaugeZone.CRITICAL),
        GaugeBand(-negativeCritical, -negativeWarning, GaugeZone.CAUTION),
        GaugeBand(-negativeWarning, positiveWarning, GaugeZone.NORMAL),
        GaugeBand(positiveWarning, positiveCritical, GaugeZone.CAUTION),
        GaugeBand(positiveCritical, limit.toDouble(), GaugeZone.CRITICAL)
    )
}
