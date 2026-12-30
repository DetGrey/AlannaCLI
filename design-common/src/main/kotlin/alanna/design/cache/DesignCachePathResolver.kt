package alanna.design.cache

import java.nio.file.Path

/**
 * Resolves the shared Alanna cache directory and sanitizes cache key segments across operating systems
 * in accordance with the XDG Base Directory Specification and Windows Known Folders (ADR-03).
 */
object DesignCachePathResolver {

    /**
     * Resolves the target cache directory based on environment variables and OS properties.
     *
     * Resolution hierarchy:
     * 1. If `$XDG_CACHE_HOME` is set and non-empty: `$XDG_CACHE_HOME/alanna/`
     * 2. If OS is Windows: `%LOCALAPPDATA%/alanna/cache/` (fallback: `user.home/AppData/Local/alanna/cache/`)
     * 3. Linux / macOS / Unix default: `user.home/.cache/alanna/`
     *
     * @param env Environment variables map (defaults to [System.getenv] for production).
     * @param osName OS name string (defaults to [System.getProperty] for production).
     * @param userHome User home directory (defaults to [System.getProperty] for production).
     * @return Resolved filesystem path for Alanna's cache directory.
     */
    fun resolveCacheDirectory(
        env: Map<String, String> = System.getenv(),
        osName: String = System.getProperty("os.name", ""),
        userHome: String = System.getProperty("user.home", "")
    ): Path {
        val xdgCacheHome = env["XDG_CACHE_HOME"]?.trim()
        if (!xdgCacheHome.isNullOrEmpty()) {
            return Path.of(xdgCacheHome, "alanna")
        }

        val isWindows = osName.contains("win", ignoreCase = true)
        if (isWindows) {
            val localAppData = env["LOCALAPPDATA"]?.trim()
            return if (!localAppData.isNullOrEmpty()) {
                Path.of(localAppData, "alanna", "cache")
            } else {
                Path.of(userHome, "AppData", "Local", "alanna", "cache")
            }
        }

        return Path.of(userHome, ".cache", "alanna")
    }

    /**
     * Replaces characters that are forbidden or reserved in cross-platform filenames (`:`, `/`, `\`)
     * with underscores, e.g. `1:65` becomes `1_65`.
     *
     * @param value Raw identifier segment such as a node ID or file key.
     * @return Sanitized filename segment safe on Windows, macOS, and Linux.
     */
    fun sanitizeSegment(value: String): String = value
        .replace(':', '_')
        .replace('/', '_')
        .replace('\\', '_')
}
