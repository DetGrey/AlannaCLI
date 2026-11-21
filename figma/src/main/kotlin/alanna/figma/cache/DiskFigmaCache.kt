package alanna.figma.cache

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Persistent disk-based implementation of [FigmaCache].
 *
 * Stores raw Figma JSON responses in the resolved system cache directory (ADR-03).
 * Derives cache entry timestamps directly from native filesystem attributes ([Files.getLastModifiedTime])
 * preserving raw JSON byte-for-byte integrity without custom envelopes.
 *
 * @property cacheDir The directory where cache files are stored.
 */
class DiskFigmaCache(
    val cacheDir: Path = FigmaCachePathResolver.resolveCacheDirectory()
) : FigmaCache {

    init {
        try {
            Files.createDirectories(cacheDir)
        } catch (_: IOException) {
            // Directory creation failure will be handled gracefully during individual I/O operations
        }
    }

    override fun get(fileKey: String, nodeId: String): CachedNode? {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        val filePath = cacheDir.resolve(fileName)
        if (!Files.isRegularFile(filePath)) {
            return null
        }
        return try {
            val json = Files.readString(filePath)
            val lastModified = Files.getLastModifiedTime(filePath).toInstant()
            CachedNode(json = json, lastModified = lastModified)
        } catch (_: IOException) {
            null
        }
    }

    override fun put(fileKey: String, nodeId: String, json: String) {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        val filePath = cacheDir.resolve(fileName)
        try {
            if (!Files.exists(cacheDir)) {
                Files.createDirectories(cacheDir)
            }
            Files.writeString(
                filePath,
                json,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            )
        } catch (e: IOException) {
            throw IllegalStateException("Failed to write Figma cache entry to: $filePath", e)
        }
    }

    override fun remove(fileKey: String, nodeId: String): Boolean {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        val filePath = cacheDir.resolve(fileName)
        return try {
            Files.deleteIfExists(filePath)
        } catch (_: IOException) {
            false
        }
    }

    override fun clear() {
        if (!Files.exists(cacheDir)) return
        try {
            Files.newDirectoryStream(cacheDir, "*.json").use { stream ->
                for (file in stream) {
                    try {
                        Files.deleteIfExists(file)
                    } catch (_: IOException) {
                        // Best-effort removal of individual files
                    }
                }
            }
        } catch (_: IOException) {
            // Ignore directory iteration errors
        }
    }
}
