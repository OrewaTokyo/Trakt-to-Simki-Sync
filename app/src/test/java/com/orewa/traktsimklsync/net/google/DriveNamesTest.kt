package com.orewa.traktsimklsync.net.google

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveNamesTest {
    @Test
    fun folderQueryLooksForANonTrashedFolderInsideTheParent() {
        val q = DriveNames.folderQuery("Anime Backups", "root")
        assertEquals(
            "name='Anime Backups' and mimeType='application/vnd.google-apps.folder' and 'root' in parents and trashed=false",
            q
        )
    }

    @Test
    fun quotesAndBackslashesInANameAreEscaped() {
        assertEquals("it\\'s", DriveNames.escape("it's"))
        assertEquals("a\\\\b", DriveNames.escape("a\\b"))
        assertEquals("a\\\\\\'b", DriveNames.escape("a\\'b"))
        assertTrue(DriveNames.folderQuery("O'Brien", "root").startsWith("name='O\\'Brien' and"))
    }
}
