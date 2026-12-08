package com.orewa.traktsimklsync.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IdSetTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(): File = File(tmp.root, "ids.txt")

    @Test
    fun newIdsAreAppendedAndReloaded() {
        val f = file()
        val a = IdSet(f)
        a.addAll(listOf(1L, 2L))
        a.flush()
        val b = IdSet(f)
        b.addAll(listOf(2L, 3L))
        b.flush()
        val c = IdSet(f)
        assertEquals(setOf(1L, 2L, 3L), c.toSet())
        assertEquals(3, c.size)
        assertEquals(3, f.readLines().size) // no duplicate lines
    }

    @Test
    fun removalRewritesTheFile() {
        val f = file()
        val a = IdSet(f)
        a.addAll(listOf(1L, 2L, 3L))
        a.flush()
        a.removeAll(listOf(2L))
        a.flush()
        val b = IdSet(f)
        assertEquals(setOf(1L, 3L), b.toSet())
        assertFalse(b.contains(2L))
        assertTrue(b.contains(3L))
    }

    @Test
    fun addingAfterARemovalKeepsEverything() {
        val f = file()
        val a = IdSet(f)
        a.addAll(listOf(1L, 2L))
        a.flush()
        a.removeAll(listOf(1L))
        a.addAll(listOf(9L))
        a.flush()
        assertEquals(setOf(2L, 9L), IdSet(f).toSet())
    }

    @Test
    fun replaceStartsFromNothing() {
        val f = file()
        val a = IdSet(f)
        a.addAll(listOf(1L, 2L))
        a.flush()
        val b = IdSet(f, load = false)
        b.addAll(listOf(7L))
        b.flush()
        assertEquals(setOf(7L), IdSet(f).toSet())
    }

    @Test
    fun ignoresBrokenLinesAndAMissingFile() {
        val f = file()
        assertEquals(0, IdSet(f).size)
        f.writeText("1\nnot a number\n\n2\n")
        assertEquals(setOf(1L, 2L), IdSet(f).toSet())
    }
}
