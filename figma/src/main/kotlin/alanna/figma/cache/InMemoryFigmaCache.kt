package alanna.figma.cache

import alanna.design.cache.CachedDesignEntry
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory implementation of [FigmaCache].
 *
 * Used when `--no-cache` is specified (RAM-only ephemeral mode for ISO 27001 compliance)
 * and for fast, hermetic unit testing without filesystem interaction.
 */
class InMemoryFigmaCache : FigmaCache {

    private val entries = ConcurrentHashMap<String, CachedDesignEntry>()

    override fun get(fileKey: String, nodeId: String): CachedDesignEntry? {
        val key = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        return entries[key]
    }

    override fun put(fileKey: String, nodeId: String, json: String) {
        val key = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        entries[key] = CachedDesignEntry(json = json, lastModified = Instant.now())
    }

    override fun remove(fileKey: String, nodeId: String): Boolean {
        val key = FigmaCachePathResolver.buildCacheFileName(fileKey, nodeId)
        return entries.remove(key) != null
    }

    override fun clear() {
        entries.clear()
    }
}
