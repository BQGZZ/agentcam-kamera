package fam.agentcam.kamera.camera

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeAttemptTrackerTest {

    @Test
    fun failureReleasesSlotAndAllowsRetryUntilMaxAttempts() {
        val tracker = ProbeAttemptTracker(maxAttemptsPerKey = 3)

        assertTrue(tracker.tryBegin("0"))
        assertFalse(tracker.tryBegin("0")) // in-flight blocks concurrent duplicate
        tracker.markFailed("0")

        assertTrue(tracker.tryBegin("0"))
        tracker.markFailed("0")

        assertTrue(tracker.tryBegin("0"))
        tracker.markFailed("0") // 3rd attempt failed -> budget exhausted

        assertFalse(tracker.tryBegin("0"))
        assertTrue(tracker.completedKeysSnapshot().isEmpty())
    }

    @Test
    fun completedKeyIsNeverAdmittedAgainEvenAfterMarkFailed() {
        val tracker = ProbeAttemptTracker(maxAttemptsPerKey = 3)
        assertTrue(tracker.tryBegin("2"))
        tracker.markCompleted("2")
        assertFalse(tracker.tryBegin("2"))
        tracker.markFailed("2")
        assertFalse(tracker.tryBegin("2"))
        assertEquals(setOf("2"), tracker.completedKeysSnapshot())
    }

    @Test
    fun differentKeysAreIndependent() {
        val tracker = ProbeAttemptTracker(maxAttemptsPerKey = 2)
        assertTrue(tracker.tryBegin("0"))
        assertTrue(tracker.tryBegin("2"))
        tracker.markCompleted("0")
        tracker.markFailed("2")
        assertFalse(tracker.tryBegin("0")) // completed rejected
        assertTrue(tracker.tryBegin("2")) // failed once out of 2 -> still retryable
        assertTrue(tracker.tryBegin("3")) // unrelated fresh key admitted
    }

    @Test
    fun retryBudgetIsOneWhenMaxAttemptsIsOne() {
        val tracker = ProbeAttemptTracker(maxAttemptsPerKey = 1)
        assertTrue(tracker.tryBegin("2"))
        tracker.markFailed("2")
        assertFalse(tracker.tryBegin("2"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroMaxAttemptsRejected() {
        ProbeAttemptTracker(maxAttemptsPerKey = 0)
    }

    @Test
    fun concurrentCallsForSameKeyOnlyOneInFlightAtATime() {
        val tracker = ProbeAttemptTracker(maxAttemptsPerKey = 8)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val admitted = AtomicInteger(0)
        val tasks = (1..32).map {
            pool.submit {
                start.await()
                if (tracker.tryBegin("0")) {
                    admitted.incrementAndGet()
                    Thread.sleep(20)
                    tracker.markFailed("0")
                }
            }
        }
        start.countDown()
        tasks.forEach { it.get(5, TimeUnit.SECONDS) }
        pool.shutdownNow()
        assertTrue("at least one admission expected", admitted.get() >= 1)
        assertTrue("maxAttempts cap respected under concurrency, admitted=${admitted.get()}", admitted.get() <= 8)
    }
}
