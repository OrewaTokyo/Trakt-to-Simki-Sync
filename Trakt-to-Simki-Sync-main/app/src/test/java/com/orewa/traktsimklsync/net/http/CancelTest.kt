package com.orewa.traktsimklsync.net.http

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** Stop must wake a sleeping sync quickly, and must never touch other threads. */
class CancelTest {
    @After
    fun cleanUp() {
        Cancel.reset()
        Cancel.worker = null
    }

    @Test
    fun stopWakesTheWorkerWithinAFewHundredMilliseconds() {
        val outcome = AtomicReference<String>("running")
        val t = Thread {
            Cancel.worker = Thread.currentThread()
            try {
                Cancel.sleep(10_000L)
                outcome.set("slept")
            } catch (e: StopRequested) {
                outcome.set("stopped")
            }
        }
        t.start()
        Thread.sleep(300L)
        val t0 = System.currentTimeMillis()
        Cancel.abort()
        t.join(3000L)
        assertEquals("stopped", outcome.get())
        assertTrue(System.currentTimeMillis() - t0 < 1500L)
    }

    @Test
    fun otherThreadsAreNotAffected() {
        Cancel.worker = Thread {}
        Cancel.abort()
        assertTrue(Cancel.requested)
        assertFalse(Cancel.stopping())
        Cancel.check() // does nothing here
        Cancel.sleep(10L)
    }

    @Test
    fun resetClearsTheRequest() {
        Cancel.abort()
        Cancel.reset()
        assertFalse(Cancel.requested)
    }
}
