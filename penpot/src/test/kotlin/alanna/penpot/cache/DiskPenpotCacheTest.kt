package alanna.penpot.cache

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DiskPenpotCache] storage, targeted board deletion, file deletion, and isolation from Figma files.
 */
class DiskPenpotCacheTest {

    /**
     * Verifies that put, get, and delete operate on the target board entry without affecting sibling boards.
     */
    @Test
    fun `put get and delete manage individual Penpot board entries`(@TempDir tempDir: Path) {
        val cache = DiskPenpotCache(tempDir)
        cache.put("file-1", "page-1", "board-1", """{"objects":{"board-1":{}}}""")
        cache.put("file-1", "page-1", "board-2", """{"objects":{"board-2":{}}}""")

        assertNotNull(cache.get("file-1", "page-1", "board-1"))
        assertEquals(1, cache.delete("file-1", "page-1", "board-1"))
        assertNull(cache.get("file-1", "page-1", "board-1"))
        assertNotNull(cache.get("file-1", "page-1", "board-2"))
    }

    /**
     * Verifies that deleteFile removes only entries for the specified Penpot file and preserves Figma cache files.
     */
    @Test
    fun `deleteFile removes only matching Penpot file entries and preserves Figma cache files`(@TempDir tempDir: Path) {
        val cache = DiskPenpotCache(tempDir)
        cache.put("file-1", "page-1", "board-1", "{}")
        cache.put("file-1", "page-2", "board-2", "{}")
        cache.put("file-2", "page-1", "board-1", "{}")
        val figmaFile = tempDir.resolve("abc123_1_65.json")
        Files.writeString(figmaFile, "{}")

        val deleted = cache.deleteFile("file-1")

        assertEquals(2, deleted)
        assertNotNull(cache.get("file-2", "page-1", "board-1"))
        assertTrue(Files.exists(figmaFile))
    }
}
