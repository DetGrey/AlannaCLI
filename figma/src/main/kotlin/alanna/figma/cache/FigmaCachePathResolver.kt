package alanna.figma.cache

import alanna.design.cache.DesignCachePathResolver
import java.nio.file.Path

/**
 * Resolves the cache directory and generates safe Figma cache keys across operating systems
 * by delegating shared OS resolution and sanitization to [DesignCachePathResolver] (ADR-03).
 */
object FigmaCachePathResolver {

    /**
     * Resolves the shared Alanna cache directory based on environment variables and OS properties.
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
    ): Path = DesignCachePathResolver.resolveCacheDirectory(
        env = env,
        osName = osName,
        userHome = userHome
    )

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
        "${cacheFilePrefix(fileKey)}${DesignCachePathResolver.sanitizeSegment(nodeId)}.json"

    /**
     * Returns the start that every cache file name of [fileKey] shares, e.g. `abc123_` for the files
     * `abc123_1_65.json` and `abc123_108_559.json`.
     *
     * @param fileKey The Figma file identifier.
     * @return The sanitized file key followed by `_`.
     */
    fun cacheFilePrefix(fileKey: String): String = "${DesignCachePathResolver.sanitizeSegment(fileKey)}_"
}
