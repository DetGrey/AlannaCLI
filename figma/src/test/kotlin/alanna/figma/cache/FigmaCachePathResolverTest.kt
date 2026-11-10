package alanna.figma.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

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

    @Test
    fun `sanitizes colons and path separators in Figma file key and node id`() {
        val fileName = FigmaCachePathResolver.sanitizeKey("figmaFileKey", "1:23")
        assertEquals("figmaFileKey_1_23.json", fileName)

        val complexFileName = FigmaCachePathResolver.sanitizeKey("key:prefix/1", "108:433/sub")
        assertEquals("key_prefix_1_108_433_sub.json", complexFileName)
    }
}
