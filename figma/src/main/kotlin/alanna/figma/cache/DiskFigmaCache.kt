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
 * so a parallel run never reads half-written JSON. Caching is best effort: when a write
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
        deleteAll()
    }

    /**
     * Deletes every cached Figma response (`*.json`) in [cacheDir], as `alanna --clear-cache=all` does.
     * Temporary files and other folders, such as the update-check stamps, are kept. A file that
     * cannot be deleted, e.g. because another run has it open, is skipped.
     *
     * @return The number of files that were deleted.
     */
    fun deleteAll(): Int = deleteMatching { true }

    /**
     * Deletes the cached response of one frame, as `alanna --clear-cache=<figma-url>` does for a link
     * with a `node-id`.
     *
     * @param fileKey Figma file key of the frame.
     * @param nodeId Figma node ID of the frame, e.g. `108:559`.
     * @return The number of files that were deleted, 0 or 1.
     */
    fun delete(fileKey: String, nodeId: String): Int {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        return deleteMatching { it == fileName }
    }

    /**
     * Deletes the cached responses of every frame of one Figma file, as `alanna --clear-cache=<figma-url>`
     * does for a link without a `node-id`. Responses of other files are kept, also when their file key
     * starts with the same characters.
     *
     * @param fileKey Figma file key.
     * @return The number of files that were deleted.
     */
    fun deleteFile(fileKey: String): Int {
        // Cache files are named `<fileKey>_<nodeId>.json`, and a node ID such as `1:65` or
        // `I1:2;3:4` becomes `1_65` or `I1_2;3_4`. Requiring that shape after the prefix keeps
        // `abc_def_1_2.json` when deleting file `abc`.
        val prefix = FigmaCachePathResolver.cacheFilePrefix(fileKey)
        return deleteMatching { name -> name.startsWith(prefix) && CACHED_NODE_ID.matches(name.removePrefix(prefix)) }
    }

    /**
     * Deletes the cached responses (`*.json`) in [cacheDir] whose file name matches [predicate].
     * A file that cannot be deleted is skipped.
     *
     * @return The number of files that were deleted.
     */
    private fun deleteMatching(predicate: (String) -> Boolean): Int {
        if (!Files.exists(cacheDir)) return 0
        var deleted = 0
        try {
            Files.newDirectoryStream(cacheDir, "*.json").use { stream ->
                for (file in stream) {
                    if (!predicate(file.fileName.toString())) continue
                    try {
                        if (Files.deleteIfExists(file)) deleted++
                    } catch (_: IOException) {
                        // Best-effort removal of individual files
                    }
                }
            }
        } catch (_: IOException) {
            // Ignore directory iteration errors
        }
        return deleted
    }

    private companion object {
        /** Suffix of temporary files; [clear] only deletes `*.json`, so it never touches them. */
        const val TEMP_SUFFIX = ".tmp"

        /** File name after `<fileKey>_` for a cached node, e.g. `1_65.json` or `I1_2;3_4.json`. */
        val CACHED_NODE_ID = Regex("""[0-9I;_]+\.json""")
    }
}
