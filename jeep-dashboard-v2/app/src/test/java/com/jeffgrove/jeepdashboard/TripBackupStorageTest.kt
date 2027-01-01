package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TripBackupStorageTest {
    @Test
    fun defaultFolderBackupNeverOverwritesExistingLog() {
        val directory = Files.createTempDirectory("trip-backup").toFile()
        try {
            val original = File(directory, "trip_2026-12-31_18-30-00.tsv")
            original.writeText("existing\n")
            val destination = TripBackupStorage.fileDestination(directory)
            assertTrue(original.name in destination.names)
            assertTrue(runCatching { destination.openWriter(original.name).use { it.write("bad") } }.isFailure)
            assertEquals("existing\n", original.readText())
            val nextName = "trip_2026-12-31_18-30-00a.tsv"
            val content = "android_utc\tgps_utc\n2027-01-01T02:30:00Z\t\n"
            destination.openWriter(nextName).use { it.write(content) }
            assertEquals(content, File(directory, nextName).readText())
            assertTrue(runCatching { destination.openWriter(nextName).close() }.isFailure)
            assertEquals("existing\n", original.readText())
        } finally {
            directory.deleteRecursively()
        }
    }
}
