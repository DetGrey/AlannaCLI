package alanna.figma.cache

import java.nio.file.Path

/**
 * Resolves the cache directory and generates safe cache keys across operating systems
 * in accordance with the XDG Base Directory Specification and Windows Known Folders (ADR-03).
 */
object FigmaCachePathResolver {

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
     * Sanitizes a Figma file key and node ID into a safe cross-platform file name.
     *
     * Figma node IDs frequently contain colons (e.g. "1:23" or "108:433"), which are forbidden
     * in Windows file names and reserved in POSIX paths.
     *
     * @param fileKey The Figma file identifier.
     * @param nodeId The Figma node identifier.
     * @return A sanitized file name formatted as `${fileKey}_${sanitizedNodeId}.json`.
     */
    fun buildCacheFileName(fileKey: String, nodeId: String): String =
        "${cacheFilePrefix(fileKey)}${sanitize(nodeId)}.json"

    /**
     * Returns the start that every cache file name of [fileKey] shares, e.g. `abc123_` for the files
     * `abc123_1_65.json` and `abc123_108_559.json`.
     *
     * @param fileKey The Figma file identifier.
     * @return The sanitized file key followed by `_`.
     */
    fun cacheFilePrefix(fileKey: String): String = "${sanitize(fileKey)}_"

    // Replaces characters that are not allowed in file names, e.g. `1:65` becomes `1_65`.
    private fun sanitize(value: String): String = value
        .replace(':', '_')
        .replace('/', '_')
        .replace('\\', '_')
}
