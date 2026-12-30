package alanna.penpot.cache

import alanna.design.cache.DesignCachePathResolver
import java.nio.file.Path

/**
 * Resolves the shared Alanna cache directory and builds safe Penpot cache filenames
 * (`penpot_<fileId>_<pageId>_<boardId>.json`), delegating OS resolution and sanitization
 * to [DesignCachePathResolver] (ADR-03).
 */
object PenpotCachePathResolver {

    /** Prefix separating Penpot cache files from Figma cache files in the shared cache directory. */
    const val FILE_PREFIX: String = "penpot_"

    private const val DEFAULT_BOARD_SEGMENT: String = "root"

    /**
     * Resolves the shared Alanna cache directory.
     */
    fun resolveCacheDirectory(
        env: Map<String, String> = System.getenv(),
        osName: String = System.getProperty("os.name", ""),
        userHome: String = System.getProperty("user.home", "")
    ): Path = DesignCachePathResolver.resolveCacheDirectory(env = env, osName = osName, userHome = userHome)

    /**
     * Builds a cross-platform cache filename for a Penpot file/page/board combination.
     */
    fun buildCacheFileName(fileId: String, pageId: String, boardId: String?): String {
        val boardSegment = if (boardId.isNullOrBlank()) DEFAULT_BOARD_SEGMENT else DesignCachePathResolver.sanitizeSegment(boardId)
        val sanitizedPage = DesignCachePathResolver.sanitizeSegment(pageId)
        return "${cacheFilePrefix(fileId)}${sanitizedPage}_$boardSegment.json"
    }

    /**
     * Returns the filename prefix shared by every cached entry of [fileId], e.g. `penpot_<fileId>_`.
     */
    fun cacheFilePrefix(fileId: String): String =
        "$FILE_PREFIX${DesignCachePathResolver.sanitizeSegment(fileId)}_"
}
