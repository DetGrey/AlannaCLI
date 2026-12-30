package alanna.design.cache

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Atomic, best-effort disk cache storing raw JSON design responses in [cacheDir] (ADR-03).
 *
 * Derives entry timestamps directly from native filesystem attributes ([Files.getLastModifiedTime])
 * so cached JSON payloads remain byte-for-byte identical to the remote response without custom envelopes.
 *
 * Writes are atomic: [put] writes a unique temporary file in [cacheDir] and moves it into place,
 * so parallel runs never read partially written JSON. Write failures (for example due to a locked
 * file on Windows) are ignored after deleting the temporary file so the caller can continue.
 *
 * @property cacheDir Directory where cached `*.json` files are stored.
 */
class DiskDesignCache(
    val cacheDir: Path = DesignCachePathResolver.resolveCacheDirectory()
) {

    init {
        try {
            Files.createDirectories(cacheDir)
        } catch (_: IOException) {
            // Directory creation failure is handled gracefully during individual I/O operations.
        }
    }

    /**
     * Reads the cached JSON entry named [fileName], or returns `null` when absent or unreadable.
     *
     * @param fileName Sanitized JSON filename within [cacheDir].
     * @return [CachedDesignEntry] with raw JSON and modification timestamp, or `null` on miss.
     */
    fun get(fileName: String): CachedDesignEntry? {
        val filePath = cacheDir.resolve(fileName)
        if (!Files.isRegularFile(filePath)) {
            return null
        }
        return try {
            val json = Files.readString(filePath)
            val lastModified = Files.getLastModifiedTime(filePath).toInstant()
            CachedDesignEntry(json = json, lastModified = lastModified)
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Stores [json] under [fileName], replacing any earlier entry in one atomic step.
     *
     * @param fileName Sanitized JSON filename within [cacheDir].
     * @param json Raw JSON response payload to store.
     */
    fun put(fileName: String, json: String) {
        val filePath = cacheDir.resolve(fileName)
        var tempFile: Path? = null
        try {
            Files.createDirectories(cacheDir)
            // Same directory as the target so the move stays on one filesystem and can be atomic.
            tempFile = Files.createTempFile(cacheDir, "$fileName.", TEMP_SUFFIX)
            Files.writeString(tempFile, json)
            moveIntoPlace(tempFile, filePath)
        } catch (_: IOException) {
            // Best effort: the run continues without caching this entry.
            tempFile?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    /**
     * Removes the cached file named [fileName].
     *
     * @param fileName Sanitized JSON filename within [cacheDir].
     * @return `true` when the file existed and was deleted, `false` otherwise.
     */
    fun remove(fileName: String): Boolean {
        val filePath = cacheDir.resolve(fileName)
        return try {
            Files.deleteIfExists(filePath)
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Deletes every cached JSON response (`*.json`) in [cacheDir], keeping temporary files and subdirectories.
     *
     * @return Number of files deleted.
     */
    fun deleteAll(): Int = deleteMatching { true }

    /**
     * Deletes every cached JSON response (`*.json`) in [cacheDir] whose filename matches [predicate].
     * Files that cannot be deleted are skipped.
     *
     * @param predicate Filter receiving each JSON entry's filename.
     * @return Number of files deleted.
     */
    fun deleteMatching(predicate: (String) -> Boolean): Int {
        if (!Files.exists(cacheDir)) return 0
        var deleted = 0
        try {
            Files.newDirectoryStream(cacheDir, "*.json").use { stream ->
                for (file in stream) {
                    if (!predicate(file.fileName.toString())) continue
                    try {
                        if (Files.deleteIfExists(file)) deleted++
                    } catch (_: IOException) {
                        // Best-effort removal of individual files.
                    }
                }
            }
        } catch (_: IOException) {
            // Ignore directory iteration errors.
        }
        return deleted
    }

    private fun moveIntoPlace(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        /** Suffix of temporary files; [deleteAll] only touches `*.json`, so temporary files are untouched. */
        const val TEMP_SUFFIX = ".tmp"
    }
}
