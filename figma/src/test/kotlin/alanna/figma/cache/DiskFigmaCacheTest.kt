package alanna.figma.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class DiskFigmaCacheTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var cache: DiskFigmaCache

    @BeforeEach
    fun setUp() {
        cache = DiskFigmaCache(cacheDir = tempDir)
    }

    @Test
    fun `put writes raw JSON and get retrieves identical content and valid timestamp`() {
        val fileKey = "testFileKey"
        val nodeId = "1:23"
        val rawJson = """{"name":"Button","type":"FRAME","children":[]}"""

        val beforeWrite = Instant.now().minusSeconds(1)
        cache.put(fileKey, nodeId, rawJson)
        val afterWrite = Instant.now().plusSeconds(1)

        val cached = cache.get(fileKey, nodeId)
        assertNotNull(cached, "Cached node must not be null after put")
        assertEquals(rawJson, cached?.json)

        val lastModified = cached!!.lastModified
        assertTrue(
            !lastModified.isBefore(beforeWrite) && !lastModified.isAfter(afterWrite),
            "Timestamp $lastModified should be between $beforeWrite and $afterWrite"
        )
    }

    @Test
    fun `get returns null when key does not exist`() {
        val cached = cache.get("nonExistentKey", "0:0")
        assertNull(cached)
    }

    @Test
    fun `remove deletes existing file and returns true`() {
        val fileKey = "fileToDelete"
        val nodeId = "2:5"
        cache.put(fileKey, nodeId, """{"status":"temp"}""")

        assertTrue(cache.remove(fileKey, nodeId), "remove should return true for existing entry")
        assertNull(cache.get(fileKey, nodeId), "get should return null after removal")
        assertFalse(cache.remove(fileKey, nodeId), "second remove should return false")
    }

    @Test
    fun `clear removes all cached json files in the cache directory`() {
        cache.put("fileA", "1:1", """{"id":"A"}""")
        cache.put("fileB", "2:2", """{"id":"B"}""")

        // Write a non-json file to ensure clear only targets json cache files
        val otherFile = tempDir.resolve("keep_me.txt")
        Files.writeString(otherFile, "important")

        cache.clear()

        assertNull(cache.get("fileA", "1:1"))
        assertNull(cache.get("fileB", "2:2"))
        assertTrue(Files.exists(otherFile), "Non-json files should not be deleted by clear")
    }

    @Test
    fun `put overwrites existing cache entry with new content`() {
        val fileKey = "updateKey"
        val nodeId = "3:10"

        cache.put(fileKey, nodeId, """{"version":1}""")
        assertEquals("""{"version":1}""", cache.get(fileKey, nodeId)?.json)

        cache.put(fileKey, nodeId, """{"version":2}""")
        assertEquals("""{"version":2}""", cache.get(fileKey, nodeId)?.json)
    }
}
