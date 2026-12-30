package alanna.figma.cache

import alanna.design.cache.CachedDesignEntry
import alanna.design.cache.DiskDesignCache
import java.nio.file.Path

/**
 * Persistent disk-based implementation of [FigmaCache] delegating atomic file storage
 * and deletion to [DiskDesignCache] (ADR-03).
 *
 * @property cacheDir The directory where cache files are stored.
 */
class DiskFigmaCache(
    val cacheDir: Path = FigmaCachePathResolver.resolveCacheDirectory()
) : FigmaCache {

    private val delegate = DiskDesignCache(cacheDir)

    override fun get(fileKey: String, nodeId: String): CachedDesignEntry? =
        delegate.get(FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId))

    override fun put(fileKey: String, nodeId: String, json: String) {
        delegate.put(FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId), json)
    }

    override fun remove(fileKey: String, nodeId: String): Boolean =
        delegate.remove(FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId))

    override fun clear() {
        deleteAll()
    }

    /**
     * Deletes every cached Figma response (`*.json`) in [cacheDir], as `alanna cache clear all` does.
     *
     * @return The number of files that were deleted.
     */
    fun deleteAll(): Int = delegate.deleteAll()

    /**
     * Deletes the cached response of one frame, as `alanna cache clear <figma-url>` does for a link
     * with a `node-id`.
     *
     * @param fileKey Figma file key of the frame.
     * @param nodeId Figma node ID of the frame, e.g. `108:559`.
     * @return The number of files that were deleted, 0 or 1.
     */
    fun delete(fileKey: String, nodeId: String): Int {
        val fileName = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        return delegate.deleteMatching { it == fileName }
    }

    /**
     * Deletes the cached responses of every frame of one Figma file, as `alanna cache clear <figma-url>`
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
        return delegate.deleteMatching { name ->
            name.startsWith(prefix) && CACHED_NODE_ID.matches(name.removePrefix(prefix))
        }
    }

    private companion object {
        /** File name after `<fileKey>_` for a cached node, e.g. `1_65.json` or `I1_2;3_4.json`. */
        val CACHED_NODE_ID = Regex("""[0-9I;_]+\.json""")
    }
}
