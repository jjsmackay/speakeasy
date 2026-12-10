package io.github.jjsmackay.speakeasy

import org.junit.Assert.assertEquals
import org.junit.Test

class ChangeEventLogTest {
    private fun event(n: Int) = ChangeEvent("2026-12-10 10:00:${"%02d".format(n % 60)}", "content://media/external/audio/media/$n", "insert")

    @Test
    fun newestComesFirst() {
        val log = ChangeEventLog()
        log.add(event(1))
        val snapshot = log.add(event(2))
        assertEquals(listOf(event(2), event(1)), snapshot)
    }

    @Test
    fun capsAtFiftyAndDropsTheOldest() {
        val log = ChangeEventLog()
        var snapshot = emptyList<ChangeEvent>()
        for (n in 1..60) snapshot = log.add(event(n))
        assertEquals(50, snapshot.size)
        assertEquals(event(60), snapshot.first())
        assertEquals(event(11), snapshot.last())
    }

    @Test
    fun describesFlags() {
        assertEquals("insert", describeChangeFlags(1 shl 2))
        assertEquals("update", describeChangeFlags(1 shl 3))
        assertEquals("delete", describeChangeFlags(1 shl 4))
        assertEquals("insert+update", describeChangeFlags((1 shl 2) or (1 shl 3)))
        assertEquals("none (0x0)", describeChangeFlags(0))
        assertEquals("update (0x9)", describeChangeFlags((1 shl 3) or 1))
    }
}
