package com.mojrucek.app.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CatalogRefresherTest {

    private var now = 1_000_000L
    private val runs = AtomicInteger()
    /** What the last download was asked for: true = the whole catalog, false = only what changed. */
    private val fullAsked = ArrayList<Boolean>()
    private fun refresher(gap: Long = 30_000L, answer: suspend () -> SyncResult = { SyncResult.Success(0, runs.get()) }) =
        CatalogRefresher(sync = { full -> runs.incrementAndGet(); fullAsked += full; answer() }, clock = { now }, minGapMs = gap)

    @Test fun `a refresh the user asked for always runs, even right after another`() = runBlocking {
        val r = refresher()
        r.refreshNow(); r.refreshNow(); r.refreshNow()
        assertEquals(3, runs.get())
    }

    @Test fun `an automatic refresh runs the first time`() = runBlocking {
        val r = refresher()
        assertNotNull(r.refreshIfDue())
        assertEquals(1, runs.get())
    }

    @Test fun `an automatic refresh is skipped when one just ran, and runs again after the gap`() = runBlocking {
        val r = refresher(gap = 30_000L)
        r.refreshIfDue()
        now += 29_999
        assertNull("still within the gap", r.refreshIfDue())
        assertEquals(1, runs.get())
        now += 1
        assertNotNull("exactly at the gap it is due", r.refreshIfDue())
        assertEquals(2, runs.get())
    }

    @Test fun `a refresh the user asked for resets the gap for the automatic ones`() = runBlocking {
        val r = refresher()
        r.refreshNow()
        now += 10_000
        assertNull(r.refreshIfDue())
        assertEquals(1, runs.get())
    }

    @Test fun `the answer of the download is passed on`() = runBlocking {
        val r = refresher(answer = { SyncResult.Failure("нема интернет") })
        assertEquals(SyncResult.Failure("нема интернет"), r.refreshNow())
        now += 60_000
        assertEquals(SyncResult.Failure("нема интернет"), r.refreshIfDue())
    }

    @Test fun `only one refresh runs at a time, an automatic one is skipped while one is going`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val r = refresher(answer = { gate.await(); SyncResult.Success(1, 1) })
        val first = async { r.refreshNow() }
        while (runs.get() == 0) delay(5)
        assertNull("one is under way", r.refreshIfDue())
        assertEquals(1, runs.get())
        gate.complete(Unit)
        assertTrue(first.await() is SyncResult.Success)
    }

    @Test fun `a refresh the user asked for waits for the one under way, then runs itself`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var overlap = false
        val r = refresher(answer = {
            running++
            if (running > 1) overlap = true
            gate.await()
            running--
            SyncResult.Success(0, 0)
        })
        val first = async { r.refreshNow() }
        while (runs.get() == 0) delay(5)
        val second = async { r.refreshNow() }
        delay(50)
        assertEquals("the second waits: still only one has started", 1, runs.get())
        gate.complete(Unit)
        first.await(); second.await()
        assertEquals(2, runs.get())
        assertTrue("never two downloads at once", !overlap)
    }

    @Test fun `the sync the user asks for downloads the whole catalog`() = runBlocking {
        val r = refresher()
        r.refreshNow(full = true)
        assertEquals(listOf(true), fullAsked)
    }

    @Test fun `an automatic refresh asks only for what changed`() = runBlocking {
        val r = refresher()
        r.refreshIfDue()
        assertEquals(listOf(false), fullAsked)
    }

    @Test fun `refreshNow without an argument stays incremental, so app start does not download everything`() = runBlocking {
        val r = refresher()
        r.refreshNow()
        assertEquals("the default stays incremental", listOf(false), fullAsked)
    }

    @Test fun `a failure does not block the next try`() = runBlocking {
        var fail = true
        val r = refresher(answer = { if (fail) SyncResult.Failure("x") else SyncResult.Success(0, 1) })
        assertTrue(r.refreshNow() is SyncResult.Failure)
        fail = false
        assertTrue(r.refreshNow() is SyncResult.Success)
        assertEquals(2, runs.get())
    }
}
