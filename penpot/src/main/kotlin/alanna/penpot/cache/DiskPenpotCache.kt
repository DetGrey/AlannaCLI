package alanna.penpot.cache

import alanna.design.cache.CachedDesignEntry
import alanna.design.cache.DiskDesignCache
import java.nio.file.Path

/**
 * Persistent disk-based implementation of [PenpotCache] delegating atomic file storage
 * and deletion to [DiskDesignCache] (ADR-03).
 *
 * @property cacheDir Directory where cached files are stored.
 */
class DiskPenpotCache(
    val cacheDir: Path = PenpotCachePathResolver.resolveCacheDirectory()
) : PenpotCache {

    private val delegate = DiskDesignCache(cacheDir)

    override fun get(fileId: String, pageId: String, boardId: String?): CachedDesignEntry? =
        delegate.get(PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId))

    override fun put(fileId: String, pageId: String, boardId: String?, json: String) {
        delegate.put(PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId), json)
    }

    override fun remove(fileId: String, pageId: String, boardId: String?): Boolean =
        delegate.remove(PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId))

    override fun clear() {
        deleteAll()
    }

    /**
     * Deletes every cached Penpot response (`penpot_*.json`) in [cacheDir].
     *
     * @return Number of files deleted.
     */
    fun deleteAll(): Int = delegate.deleteMatching { it.startsWith(PenpotCachePathResolver.FILE_PREFIX) }

    /**
     * Deletes the cached response for a single board.
     *
     * @return Number of files deleted (`0` or `1`).
     */
    fun delete(fileId: String, pageId: String, boardId: String?): Int {
        val fileName = PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId)
        return delegate.deleteMatching { it == fileName }
    }

    /**
     * Deletes every cached board response belonging to [fileId].
     *
     * @return Number of files deleted.
     */
    fun deleteFile(fileId: String): Int {
        val prefix = PenpotCachePathResolver.cacheFilePrefix(fileId)
        return delegate.deleteMatching { it.startsWith(prefix) }
    }
}
