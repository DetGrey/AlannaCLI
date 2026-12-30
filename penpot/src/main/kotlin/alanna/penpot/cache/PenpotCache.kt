package alanna.penpot.cache

import alanna.design.cache.CachedDesignEntry

/**
 * Cache abstraction for Penpot RPC API board responses, mirroring `FigmaCache`.
 */
interface PenpotCache {
    /**
     * Retrieves a cached Penpot board payload, or `null` if absent or unreadable.
     */
    fun get(fileId: String, pageId: String, boardId: String?): CachedDesignEntry?

    /**
     * Stores the compact JSON subtree for the given Penpot file, page, and optional board.
     */
    fun put(fileId: String, pageId: String, boardId: String?, json: String)

    /**
     * Removes a specific cache entry, returning `true` if it existed.
     */
    fun remove(fileId: String, pageId: String, boardId: String?): Boolean

    /**
     * Clears all Penpot cached entries managed by this cache instance.
     */
    fun clear()
}
