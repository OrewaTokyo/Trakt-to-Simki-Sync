package com.orewa.traktsimklsync.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileIoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writeAtomicReplacesTheFileAndLeavesNoTempFile() {
        val f = File(tmp.root, "a.txt")
        FileIo.writeAtomic(f, "one")
        FileIo.writeAtomic(f, "two\nthree")
        assertEquals(listOf("two", "three"), FileIo.readLines(f))
        assertFalse(File(tmp.root, "a.txt.tmp").exists())
    }

    @Test
    fun aFinishedTempFileIsRecoveredWhenTheMainFileIsGone() {
        val f = File(tmp.root, "b.txt")
        File(tmp.root, "b.txt.tmp").writeText("kept\n")
        assertEquals(listOf("kept"), FileIo.readLines(f))
        assertTrue(f.exists())
    }

    @Test
    fun readingAMissingFileGivesNothing() {
        val f = File(tmp.root, "none.txt")
        assertTrue(FileIo.readLines(f).isEmpty())
        assertEquals("", FileIo.readText(f))
    }

    @Test
    fun appendLinesAddsToTheEnd() {
        val f = File(tmp.root, "c.txt")
        FileIo.appendLines(f, listOf("1", "2"))
        FileIo.appendLines(f, listOf("3"))
        assertEquals(listOf("1", "2", "3"), FileIo.readLines(f))
    }
}
