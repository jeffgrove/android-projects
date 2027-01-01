package com.jeffgrove.jeepdashboard

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.*
import org.junit.Test

class DisplayFormatTest {
    @Test
    fun clockShowsOutsideTempWithUppercaseFAndUnavailablePlaceholder() {
        assertEquals("6:30 PM / 45 F", clockAndOutsideTemp("6:30 PM", 44.6))
        assertEquals("6:30 PM / -4 F", clockAndOutsideTemp("6:30 PM", -4.0))
        assertEquals("6:30 PM / 0 F", clockAndOutsideTemp("6:30 PM", 0.0))
        assertEquals("6:30 PM / - F", clockAndOutsideTemp("6:30 PM", null))
        assertEquals("6:30 PM / - F", clockAndOutsideTemp("6:30 PM", Double.NaN))
        assertEquals("6:30 PM / - F", clockAndOutsideTemp("6:30 PM", Double.POSITIVE_INFINITY))
    }

    @Test
    fun durationUsesTheMatchingUnitAndNoZeroHour() {
        fun check(ms: Long?, unit: String, value: String) {
            val p = elapsedParameter("Trip Time", ms)
            assertEquals("Trip Time", p.label)
            assertEquals(unit, p.unit)
            assertEquals(value, p.value)
        }
        check(null, "mm:ss", "—")
        check(0L, "mm:ss", "00:00")
        check(8_000L, "mm:ss", "00:08")
        check(1_090_000L, "mm:ss", "18:10")
        check(3_599_999L, "mm:ss", "59:59")
        check(3_600_000L, "h:mm:ss", "1:00:00")
        check(5_078_000L, "h:mm:ss", "1:24:38")
        check(360_000_000L, "h:mm:ss", "100:00:00")
    }

    @Test
    fun validSampleNewerThanUiTickDoesNotBlink() {
        val reading = Reading("12.4", valid = true, numeric = 12.4, measuredAtMs = 1200L)
        val previousTick = 1000L
        val newSampleTime = 1200L
        assertNull(reading.freshNumber(previousTick, 3500L))
        assertTrue(isFreshSample(newSampleTime, uiObservationTime(previousTick, 1250L), 3500L))
        assertEquals(12.4, reading.freshNumber(uiObservationTime(previousTick, 1250L), 3500L)!!, 1e-9)
        assertNull(reading.freshNumber(uiObservationTime(4500L, 4701L), 3500L))
        assertFalse(isFreshSample(1200L, uiObservationTime(1000L, 1199L), 3500L))
        assertNull(Reading().freshNumber(uiObservationTime(previousTick, 1250L), 3500L))
    }

    @Test
    fun titlesUseBoldNamesAndRegularLowercaseUnits() {
        val title = parameterTitle("Coolant Temp", "F")
        assertEquals("Coolant Temp (f)", title.text)
        assertEquals(FontWeight.Bold, title.spanStyles[0].item.fontWeight)
        assertEquals(FontWeight.Normal, title.spanStyles[1].item.fontWeight)
        assertEquals("Battery Voltage (v)", parameterTitle("Battery Voltage", "V").text)
        assertEquals("Gear", parameterTitle("Gear").text)
    }
}
