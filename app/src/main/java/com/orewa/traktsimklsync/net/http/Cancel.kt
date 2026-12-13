package com.orewa.traktsimklsync.net.http

import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

/**
 * Lets the Stop button work right away. The sync worker thread registers itself here (and so does every helper
 * thread that sends to one Simkl account while the others are sent to at the same time); Stop closes the
 * connections they are waiting on and every wait (retry pause, pacing) wakes up within 200 ms.
 * Requests made by other threads (sign-in, the Doctor, a Discord test) are never affected.
 */
object Cancel {
    @Volatile
    var requested: Boolean = false
        private set

    @Volatile
    var worker: Thread? = null

    private val conns = ConcurrentHashMap<HttpURLConnection, Thread>()
    private val helpers = ConcurrentHashMap.newKeySet<Thread>()

    /** A thread that works for the running sync (one per Simkl account when they are sent to together). */
    fun addHelper(t: Thread) {
        helpers.add(t)
    }

    fun removeHelper(t: Thread) {
        helpers.remove(t)
    }

    private fun isSyncThread(t: Thread?): Boolean = t != null && (t === worker || helpers.contains(t))

    fun register(c: HttpURLConnection) {
        conns[c] = Thread.currentThread()
    }

    fun unregister(c: HttpURLConnection) {
        conns.remove(c)
    }

    /** Called by the engine when Stop is pressed (possibly on the UI thread, so sockets are closed on a helper thread). */
    fun abort() {
        requested = true
        val victims = ArrayList<HttpURLConnection>()
        for ((c, t) in conns) {
            if (isSyncThread(t)) victims.add(c)
        }
        if (victims.isEmpty()) return
        Thread({
            for (c in victims) {
                try {
                    c.disconnect()
                } catch (e: Exception) {
                    // already closed
                }
            }
        }, "cancel-close").start()
    }

    fun reset() {
        requested = false
    }

    /** True when Stop was pressed and the calling thread is the sync worker (or one of its helpers). */
    fun stopping(): Boolean = requested && isSyncThread(Thread.currentThread())

    /** Throws [StopRequested] on the sync worker after Stop; does nothing elsewhere. */
    fun check() {
        if (stopping()) throw StopRequested()
    }

    /** Sleeps in short steps so Stop is noticed quickly. */
    fun sleep(ms: Long) {
        var left = ms
        while (left > 0L) {
            check()
            val step = if (left > 200L) 200L else left
            Thread.sleep(step)
            left -= step
        }
        check()
    }
}
