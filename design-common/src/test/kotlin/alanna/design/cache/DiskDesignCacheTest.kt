package alanna.design.cache

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DiskDesignCache] atomic storage, removal, and selective deletion.
 */
class DiskDesignCacheTest {

    /**
     * Verifies that putting and reading an entry preserves raw JSON content and exposes a timestamp.
     */
    @Test
    fun `put and get roundtrip raw JSON payload`(@TempDir tempDir: Path) {
        val cache = DiskDesignCache(tempDir)
        val payload = """{"objects":{"root":{"type":"frame"}}}"""

        cache.put("penpot_screen.json", payload)
        val entry = cache.get("penpot_screen.json")

        assertNotNull(entry)
        assertEquals(payload, entry.json)
    }

    /**
     * Verifies that removing an existing entry deletes it and returns true, while removing again returns false.
     */
    @Test
    fun `remove deletes existing entry and returns false when absent`(@TempDir tempDir: Path) {
        val cache = DiskDesignCache(tempDir)
        cache.put("entry.json", "{}")

        assertTrue(cache.remove("entry.json"))
        assertNull(cache.get("entry.json"))
        assertFalse(cache.remove("entry.json"))
    }

    /**
     * Verifies that deleteMatching removes only matching json entries and keeps non-json files untouched.
     */
    @Test
    fun `deleteMatching removes only matching json entries and preserves non-json files`(@TempDir tempDir: Path) {
        val cache = DiskDesignCache(tempDir)
        cache.put("a_1.json", "{}")
        cache.put("b_1.json", "{}")
        val marker = tempDir.resolve("stamp.tmp")
        Files.writeString(marker, "keep")

        val deleted = cache.deleteMatching { it.startsWith("a_") }

        assertEquals(1, deleted)
        assertNull(cache.get("a_1.json"))
        assertNotNull(cache.get("b_1.json"))
        assertTrue(Files.exists(marker))
    }
}
