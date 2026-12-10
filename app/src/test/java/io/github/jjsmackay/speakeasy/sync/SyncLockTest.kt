package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UploadResult
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncLockTest {
    /** Slow enough that a second run would list the same files before the first records them. */
    private class SlowUploader : Uploader {
        val sent = CopyOnWriteArrayList<String>()
        private val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()

        override suspend fun upload(file: UploadFile): UploadResult {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            delay(50)
            sent += file.displayName
            inFlight.decrementAndGet()
            return UploadResult.Accepted(sent.size.toLong(), replay = false)
        }
    }

    @Test
    fun concurrentRunsNeverUploadTheSameCandidateTwice() = runBlocking {
        val source = FakeSource(recording("a.m4a"), recording("b.m4a"), recording("c.m4a"))
        val store = FakeStore()
        val uploader = SlowUploader()

        // Separate engines, as separate workers would build, share the process-wide lock.
        val runs = (1..4).map {
            async(Dispatchers.Default) {
                SyncEngine(source, store, session(uploader), clock = { NOW_MILLIS }).run(RunTrigger.MANUAL)
            }
        }.awaitAll()

        assertEquals(listOf("a.m4a", "b.m4a", "c.m4a"), uploader.sent.sorted())
        assertEquals(1, uploader.maxInFlight.get())
        assertEquals(3, runs.sumOf { it.counts.uploaded })
    }

    @Test
    fun withoutASharedLockRunsWouldOverlap() = runBlocking {
        // Guards the test above: it only proves something if unlocked runs do collide.
        val source = FakeSource(recording("a.m4a"))
        val store = FakeStore()
        val bothUploading = CountDownLatch(2)
        val sent = CopyOnWriteArrayList<String>()
        // Each upload waits until the other run is uploading too, so the overlap is certain.
        val uploader = Uploader { file ->
            bothUploading.countDown()
            runInterruptible { bothUploading.await(5, TimeUnit.SECONDS) }
            sent += file.displayName
            UploadResult.Accepted(sent.size.toLong(), replay = false)
        }

        (1..2).map {
            async(Dispatchers.Default) {
                SyncEngine(source, store, session(uploader), clock = { NOW_MILLIS }, lock = Mutex())
                    .run(RunTrigger.MANUAL)
            }
        }.awaitAll()

        assertEquals(listOf("a.m4a", "a.m4a"), sent.toList())
    }
}
