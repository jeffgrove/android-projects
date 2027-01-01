package com.jeffgrove.jeepdashboard

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class TripLogNamesTest {
    @Test
    fun localTimeAndAlphabeticalCollisionSuffix() {
        val utc = Instant.parse("2027-01-01T02:30:00Z").toEpochMilli()
        val base = TripLogNames.base(utc, ZoneId.of("America/Los_Angeles"))
        assertEquals("trip_2026-12-31_18-30-00", base)
        assertEquals("${base}.tsv", TripLogNames.candidate(base, 0))
        assertEquals("${base}a.tsv", TripLogNames.candidate(base, 1))
        assertEquals("${base}b.tsv", TripLogNames.candidate(base, 2))
        assertEquals("${base}z.tsv", TripLogNames.candidate(base, 26))
        assertEquals("${base}aa.tsv", TripLogNames.candidate(base, 27))
        assertEquals("${base}ab.tsv", TripLogNames.candidate(base, 28))
    }

    @Test
    fun versionInFilenameAndLetterSuffixes() {
        val utc = Instant.parse("2027-01-01T02:30:00Z").toEpochMilli()
        val base = TripLogNames.base(utc, ZoneId.of("America/Los_Angeles"), version = "2.17")
        assertEquals("trip_2026-12-31_18-30-00_v2.17.tsv", TripLogNames.candidate(base, 0))
        assertEquals("trip_2026-12-31_18-30-00_v2.17a.tsv", TripLogNames.candidate(base, 1))
        assertEquals("trip_2026-12-31_18-30-00_v2.17aa.tsv", TripLogNames.candidate(base, 27))
    }

}
