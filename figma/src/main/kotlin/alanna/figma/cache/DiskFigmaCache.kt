package alanna.figma.cache

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Persistent disk-based implementation of [FigmaCache].
 *
 * Stores raw Figma JSON responses in the resolved system cache directory (ADR-03).
 * Derives cache entry timestamps directly from native filesystem attributes ([Files.getLastModifiedTime])
 * preserving raw JSON byte-for-byte integrity without custom envelopes.
 *
 * Writes are atomic: [put] writes a temporary file in the same directory and moves it into place,
 * so a parallel run never reads half-written JSON (AL-006). Caching is best effort: when a write
 * fails, e.g. because Windows has locked the file, the run continues with the data it already has.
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

    /**
     * Stores [json] for the node, replacing any earlier entry in one atomic step.
     *
     * The JSON is first written to a unique `*.tmp` file in [cacheDir] and then moved onto the
     * cache file. Readers see either the old or the new file, never a partly written one. When the
     * file system cannot move atomically, a plain replacing move is used instead.
     *
     * A failed write (locked file, full disk, no permission) is ignored and the temporary file is
     * removed, because the caller already holds the fetched JSON and can continue without the cache.
     */
    override fun put(fileKey: String, nodeId: String, json: String) {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        val filePath = cacheDir.resolve(fileName)
        var tempFile: Path? = null
        try {
            Files.createDirectories(cacheDir)
            // Same directory as the target, so the move stays on one file system and can be atomic.
            tempFile = Files.createTempFile(cacheDir, "$fileName.", TEMP_SUFFIX)
            Files.writeString(tempFile, json)
            moveIntoPlace(tempFile, filePath)
        } catch (_: IOException) {
            // Best effort: the run continues without caching this node.
            tempFile?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun moveIntoPlace(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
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

    private companion object {
        /** Suffix of temporary files; [clear] only deletes `*.json`, so it never touches them. */
        const val TEMP_SUFFIX = ".tmp"
    }
}
