package alanna.penpot.cache

import alanna.design.cache.CachedDesignEntry
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory implementation of [PenpotCache] used for `--no-cache` and unit testing.
 */
class InMemoryPenpotCache : PenpotCache {

    private val entries = ConcurrentHashMap<String, CachedDesignEntry>()

    override fun get(fileId: String, pageId: String, boardId: String?): CachedDesignEntry? {
        val key = PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId)
        return entries[key]
    }

    override fun put(fileId: String, pageId: String, boardId: String?, json: String) {
        val key = PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId)
        entries[key] = CachedDesignEntry(json = json, lastModified = Instant.now())
    }

    override fun remove(fileId: String, pageId: String, boardId: String?): Boolean {
        val key = PenpotCachePathResolver.buildCacheFileName(fileId, pageId, boardId)
        return entries.remove(key) != null
    }

    override fun clear() {
        entries.clear()
    }
}
