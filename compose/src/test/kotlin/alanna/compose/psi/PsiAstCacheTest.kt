package alanna.compose.psi

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit tests for [PsiAstCache] and cached [KotlinFileParser] behavior (FR-14).
 */
@ExtendWith(PsiTestExtension::class)
class PsiAstCacheTest(private val psi: PsiTestEnvironment) {

    /**
     * Verifies that [KotlinFileParser] with [PsiAstCache] returns the exact same [ParsedKotlinFile]
     * instance when `lastModifiedTime` and file size have not changed.
     */
    @Test
    fun `cache hit returns identical ParsedKotlinFile when lastModifiedTime and size match`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("Screen.kt")
        Files.writeString(file, "@androidx.compose.runtime.Composable fun Screen() {}")
        val cache = PsiAstCache()
        val parser = KotlinFileParser(psi.envManager, astCache = cache)

        val first = parser.parseFile(file)
        val second = parser.parseFile(file)

        assertSame(first, second)
        assertEquals(1, cache.size)
    }

    /**
     * Verifies that [KotlinFileParser] misses the cache and re-parses when file contents
     * and modification metadata change.
     */
    @Test
    fun `cache miss reparses when file content and lastModifiedTime change`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("Card.kt")
        Files.writeString(file, "@androidx.compose.runtime.Composable fun CardA() {}")
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000L))
        val cache = PsiAstCache()
        val parser = KotlinFileParser(psi.envManager, astCache = cache)

        val first = parser.parseFile(file)

        Files.writeString(file, "@androidx.compose.runtime.Composable fun CardB_Updated() {}")
        Files.setLastModifiedTime(file, FileTime.fromMillis(2_000_000L))

        val second = parser.parseFile(file)

        assertNotSame(first, second)
        assertTrue(second.ktFile.text.contains("CardB_Updated"))
    }

    /**
     * Verifies that syntax errors invalidate any prior cached entry and are never cached themselves.
     */
    @Test
    fun `syntax error invalidates prior cache entry and does not cache broken AST`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("Broken.kt")
        Files.writeString(file, "fun Valid() {}")
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000L))
        val cache = PsiAstCache()
        val parser = KotlinFileParser(psi.envManager, astCache = cache)

        parser.parseFile(file)
        assertEquals(1, cache.size)

        Files.writeString(file, "fun Broken( {")
        Files.setLastModifiedTime(file, FileTime.fromMillis(2_000_000L))

        assertFailsWith<KotlinSyntaxException> {
            parser.parseFile(file)
        }
        assertEquals(0, cache.size)
    }

    /**
     * Verifies that missing files throw [NoSuchFileException] and evict stale cached AST entries.
     */
    @Test
    fun `deleted file invalidates cached AST entry`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("Temporary.kt")
        Files.writeString(file, "fun Temporary() {}")
        val cache = PsiAstCache()
        val parser = KotlinFileParser(psi.envManager, astCache = cache)

        parser.parseFile(file)
        assertEquals(1, cache.size)

        Files.delete(file)
        assertFailsWith<NoSuchFileException> {
            parser.parseFile(file)
        }
        assertEquals(0, cache.size)
    }

    /**
     * Verifies that [PsiAstCache] evicts the least-recently-used entry once `maxEntries` is exceeded.
     */
    @Test
    fun `LRU cache evicts least recently accessed entry when exceeding capacity`(@TempDir tempDir: Path) {
        val cache = PsiAstCache(maxEntries = 2)
        val parser = KotlinFileParser(psi.envManager, astCache = null)
        val fileA = tempDir.resolve("A.kt").also { Files.writeString(it, "fun A() {}") }
        val fileB = tempDir.resolve("B.kt").also { Files.writeString(it, "fun B() {}") }
        val fileC = tempDir.resolve("C.kt").also { Files.writeString(it, "fun C() {}") }

        val time = FileTime.fromMillis(1_000_000L)
        val parsedA = parser.parseFile(fileA)
        val parsedB = parser.parseFile(fileB)
        val parsedC = parser.parseFile(fileC)

        cache.put(fileA, time, 10L, parsedA)
        cache.put(fileB, time, 10L, parsedB)
        // Touch A so B becomes least recently used.
        assertSame(parsedA, cache.findFreshFile(fileA, time, 10L))

        cache.put(fileC, time, 10L, parsedC)

        assertEquals(2, cache.size)
        assertSame(parsedA, cache.findFreshFile(fileA, time, 10L))
        assertNull(cache.findFreshFile(fileB, time, 10L))
        assertSame(parsedC, cache.findFreshFile(fileC, time, 10L))
    }

    /**
     * Verifies that [KotlinFileParser] tracks accessed `.kt` paths between `clearAccessedFiles` calls.
     */
    @Test
    fun `parser tracks and clears accessed source file paths`(@TempDir tempDir: Path) {
        val fileA = tempDir.resolve("First.kt").also { Files.writeString(it, "fun First() {}") }
        val fileB = tempDir.resolve("Second.kt").also { Files.writeString(it, "fun Second() {}") }
        val parser = KotlinFileParser(psi.envManager, astCache = PsiAstCache())

        parser.clearAccessedFiles()
        parser.parseFile(fileA)
        assertEquals(setOf(fileA.toAbsolutePath().normalize()), parser.snapshotAccessedFiles())

        parser.clearAccessedFiles()
        parser.parseFile(fileB)
        val snapshot = parser.snapshotAccessedFiles()
        assertFalse(fileA.toAbsolutePath().normalize() in snapshot)
        assertTrue(fileB.toAbsolutePath().normalize() in snapshot)
    }
}
