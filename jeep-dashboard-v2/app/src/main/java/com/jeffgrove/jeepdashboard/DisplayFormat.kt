package com.jeffgrove.jeepdashboard

import java.util.Locale

/**
 * UI conventions: parameter names in Title Case; lowercase units exclusively
 * in parentheses in titles; no degree symbol or unit suffix in a numeric value.
 * The compact clock/temperature header is the explicit exception to suffix placement.
 */
data class ParameterValue(val label: String, val unit: String, val value: String)

fun elapsedParameter(label: String, milliseconds: Long?): ParameterValue {
    val seconds = (milliseconds ?: 0L).coerceAtLeast(0L) / 1000L
    val hours = seconds / 3600L
    val minutes = (seconds / 60L) % 60L
    val remainder = seconds % 60L
    val unit = if (hours > 0L) "h:mm:ss" else "mm:ss"
    val value = when {
        milliseconds == null -> "—"
        hours > 0L -> String.format(Locale.US, "%d:%02d:%02d", hours, minutes, remainder)
        else -> String.format(Locale.US, "%02d:%02d", minutes, remainder)
    }
    return ParameterValue(label, unit, value)
}

/** Compact header: omit the outside temperature until a valid reading is available. */
fun clockAndOutsideTemp(localTime: String, outsideF: Double?): String =
    if (outsideF == null || !outsideF.isFinite()) localTime
    else "$localTime / ${LiveField.OUTSIDE.formatNumber(outsideF)} ${LiveField.OUTSIDE.unit}"

/** A UI tick triggers expiration/recomposition, but can predate a new sample. */
fun uiObservationTime(lastUiTickMs: Long, observationMs: Long): Long =
    maxOf(lastUiTickMs, observationMs)

fun isFreshSample(measuredAtMs: Long, nowMs: Long, maxAgeMs: Long): Boolean =
    measuredAtMs >= 0L && nowMs - measuredAtMs in 0L..maxAgeMs
