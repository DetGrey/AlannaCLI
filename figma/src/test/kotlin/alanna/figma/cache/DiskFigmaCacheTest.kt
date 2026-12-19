package alanna.figma.cache

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DiskFigmaCache], verifying file persistence, timestamp tracking,
 * eviction, and clearing.
 */
class DiskFigmaCacheTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var cache: DiskFigmaCache

    @BeforeEach
    fun setUp() {
        cache = DiskFigmaCache(cacheDir = tempDir)
    }

    /**
     * Verifies that JSON content written to disk cache is accurately retrieved with a valid lastModified timestamp.
     */
    @Test
    fun `put writes raw JSON and get retrieves identical content and valid timestamp`() {
        val fileKey = "testFileKey"
        val nodeId = "1:23"
        val rawJson = """{"name":"Button","type":"FRAME","children":[]}"""

        val beforeWrite = Instant.now().minusSeconds(1)
        cache.put(fileKey, nodeId, rawJson)
        val afterWrite = Instant.now().plusSeconds(1)

        val cached = checkNotNull(cache.get(fileKey, nodeId)) { "Cached node must not be null after put" }
        assertEquals(rawJson, cached.json)

        val lastModified = cached.lastModified
        assertTrue(
            !lastModified.isBefore(beforeWrite) && !lastModified.isAfter(afterWrite),
            "Timestamp $lastModified should be between $beforeWrite and $afterWrite"
        )
    }

    /**
     * Verifies that requesting a cache entry that does not exist returns null.
     */
    @Test
    fun `get returns null when key does not exist`() {
        val cached = cache.get("nonExistentKey", "0:0")
        assertNull(cached)
    }

    /**
     * Verifies that removing an existing cache entry deletes the corresponding file and returns true.
     */
    @Test
    fun `remove deletes existing file and returns true`() {
        val fileKey = "fileToDelete"
        val nodeId = "2:5"
        cache.put(fileKey, nodeId, """{"status":"temp"}""")

        assertTrue(cache.remove(fileKey, nodeId), "remove should return true for existing entry")
        assertNull(cache.get(fileKey, nodeId), "get should return null after removal")
        assertFalse(cache.remove(fileKey, nodeId), "second remove should return false")
    }

    /**
     * Verifies that clearing the cache removes all JSON cache files while leaving non-cache files intact.
     */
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

    /**
     * Verifies that saving new content under an existing file key and node ID overwrites the previous entry.
     */
    @Test
    fun `put overwrites existing cache entry with new content`() {
        val fileKey = "updateKey"
        val nodeId = "3:10"

        cache.put(fileKey, nodeId, """{"version":1}""")
        assertEquals("""{"version":1}""", cache.get(fileKey, nodeId)?.json)

        cache.put(fileKey, nodeId, """{"version":2}""")
        assertEquals("""{"version":2}""", cache.get(fileKey, nodeId)?.json)
    }

    /**
     * Verifies that put leaves no temporary files behind next to the cache entry.
     */
    @Test
    fun `put leaves only the cache file in the directory`() {
        cache.put("atomicKey", "4:1", """{"version":1}""")
        cache.put("atomicKey", "4:1", """{"version":2}""")

        val files = Files.list(tempDir).use { stream -> stream.map { it.fileName.toString() }.toList() }
        assertEquals(listOf("atomicKey_4_1.json"), files)
    }

    /**
     * Verifies that a failed write is skipped without an exception, so the run can continue
     * with the JSON it already fetched.
     */
    @Test
    fun `put ignores a write that cannot be completed`() {
        // A directory where the cache file should be makes the final move fail.
        Files.createDirectories(tempDir.resolve("blockedKey_5_1.json").resolve("child"))

        cache.put("blockedKey", "5:1", """{"version":1}""")

        assertNull(cache.get("blockedKey", "5:1"))
    }

    /**
     * Verifies that deleteAll returns the number of cached responses it deleted.
     */
    @Test
    fun `deleteAll returns the number of deleted cache files`() {
        cache.put("fileA", "1:1", """{"id":"A"}""")
        cache.put("fileB", "2:2", """{"id":"B"}""")

        assertEquals(2, cache.deleteAll())
    }

    /**
     * Verifies that deleteAll returns zero when the cache folder does not exist yet.
     */
    @Test
    fun `deleteAll returns zero for a missing cache folder`() {
        val missing = DiskFigmaCache(cacheDir = tempDir.resolve("missing"))

        assertEquals(0, missing.deleteAll())
    }

    /**
     * Verifies that delete removes only the cached response of the given frame.
     */
    @Test
    fun `delete removes only the given frame`() {
        cache.put("fileA", "1:1", """{"id":"A1"}""")
        cache.put("fileA", "1:2", """{"id":"A2"}""")

        val deleted = cache.delete("fileA", "1:1")

        assertEquals(1, deleted)
        assertNull(cache.get("fileA", "1:1"))
        assertNotNull(cache.get("fileA", "1:2"))
    }

    /**
     * Verifies that deleteFile removes every frame of one file and keeps files whose key starts the same way.
     */
    @Test
    fun `deleteFile removes every frame of one file only`() {
        cache.put("abc", "1:1", """{"id":"1"}""")
        cache.put("abc", "I1:2;3:4", """{"id":"2"}""")
        cache.put("abc_def", "1:1", """{"id":"3"}""")
        cache.put("abcd", "1:1", """{"id":"4"}""")

        val deleted = cache.deleteFile("abc")

        assertEquals(2, deleted)
        assertNotNull(cache.get("abc_def", "1:1"))
        assertNotNull(cache.get("abcd", "1:1"))
    }
}
