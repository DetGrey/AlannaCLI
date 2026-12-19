package alanna.figma.cache

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FigmaCachePathResolverTest {

    @Test
    fun `resolves Linux and macOS default to dot-cache under user home`() {
        val userHome = "/home/developer"
        val resolved = FigmaCachePathResolver.resolveCacheDirectory(
            env = emptyMap(),
            osName = "Linux",
            userHome = userHome
        )
        val expected = Path.of(userHome, ".cache", "alanna")
        assertEquals(expected, resolved)
    }

    @Test
    fun `resolves Windows cache path using LOCALAPPDATA environment variable`() {
        val localAppData = "C:\\Users\\Developer\\AppData\\Local"
        val resolved = FigmaCachePathResolver.resolveCacheDirectory(
            env = mapOf("LOCALAPPDATA" to localAppData),
            osName = "Windows 11",
            userHome = "C:\\Users\\Developer"
        )
        val expected = Path.of(localAppData, "alanna", "cache")
        assertEquals(expected, resolved)
    }

    @Test
    fun `resolves Windows cache path using user home fallback when LOCALAPPDATA is absent`() {
        val userHome = "C:\\Users\\Developer"
        val resolved = FigmaCachePathResolver.resolveCacheDirectory(
            env = emptyMap(),
            osName = "Windows 10",
            userHome = userHome
        )
        val expected = Path.of(userHome, "AppData", "Local", "alanna", "cache")
        assertEquals(expected, resolved)
    }

    @Test
    fun `prioritizes explicit XDG_CACHE_HOME override over default dot-cache on Unix`() {
        val customXdg = "/opt/custom/cache"
        val resolved = FigmaCachePathResolver.resolveCacheDirectory(
            env = mapOf("XDG_CACHE_HOME" to customXdg),
            osName = "Linux",
            userHome = "/home/developer"
        )
        assertEquals(Path.of(customXdg, "alanna"), resolved)
    }

    @ParameterizedTest(name = "sanitizes {0} + {1} -> {2}")
    @CsvSource(
        "figmaFileKey, 1:23, figmaFileKey_1_23.json",
        "key:prefix/1, 108:433/sub, key_prefix_1_108_433_sub.json",
        "codaquest, 108:880, codaquest_108_880.json",
        "movies, home_page_108_433, movies_home_page_108_433.json"
    )
    fun `buildCacheFileName replaces illegal path characters deterministically`(
        fileKey: String,
        nodeId: String,
        expectedFileName: String
    ) {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        assertEquals(expectedFileName, fileName)
    }

    /**
     * Verifies that the file prefix is the start of every cache file name of that file.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource("abc123, abc123_", "key:prefix/1, key_prefix_1_")
    fun `cacheFilePrefix is the start of the file's cache file names`(fileKey: String, expectedPrefix: String) {
        val prefix = FigmaCachePathResolver.cacheFilePrefix(fileKey)

        assertEquals(expectedPrefix, prefix)
        assertTrue(FigmaCachePathResolver.buildCacheFileName(fileKey, "1:65").startsWith(prefix))
    }
}
