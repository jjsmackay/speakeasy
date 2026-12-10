package io.github.jjsmackay.speakeasy

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingRowTest {
    private val brisbane = ZoneId.of("Australia/Brisbane")

    private fun row(owner: String?, isPending: Int = 0) = recordingRowOf(
        id = 7,
        displayName = "Standup with Alex.m4a",
        sizeBytes = 1_234_567,
        mimeType = "audio/mp4",
        dateAddedSeconds = 1_796_860_800, // 2026-12-10 00:00:00 UTC
        dateModifiedSeconds = 1_796_860_861,
        relativePath = "Recordings/",
        isPending = isPending,
        ownerPackage = owner,
        zone = brisbane,
    )

    @Test
    fun nullOwnerShowsUnknown() {
        assertEquals("unknown", row(owner = null).ownerPackage)
    }

    @Test
    fun ownerIsKeptWhenPresent() {
        assertEquals("com.example.recorder", row(owner = "com.example.recorder").ownerPackage)
    }

    @Test
    fun secondsBecomeLocalTimeToTheSecond() {
        val r = row(owner = null)
        assertEquals("2026-12-10 10:00:00", r.dateAdded)
        assertEquals("2026-12-10 10:01:01", r.dateModified)
    }

    @Test
    fun pendingFlagMapsFromInt() {
        assertFalse(row(owner = null, isPending = 0).pending)
        assertTrue(row(owner = null, isPending = 1).pending)
    }

    @Test
    fun otherFieldsPassThrough() {
        val r = row(owner = null)
        assertEquals("Standup with Alex.m4a", r.displayName)
        assertEquals(1_234_567L, r.sizeBytes)
        assertEquals("audio/mp4", r.mimeType)
        assertEquals("Recordings/", r.relativePath)
    }
}
