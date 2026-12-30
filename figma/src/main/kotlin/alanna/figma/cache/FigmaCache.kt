package alanna.figma.cache

import alanna.design.cache.CachedDesignEntry

/**
 * Cache abstraction for Figma REST API node responses.
 *
 * Supports persistent disk caching ([DiskFigmaCache]) as well as ephemeral in-memory
 * caching ([InMemoryFigmaCache]), the latter used for `--no-cache` / ISO 27001 compliance and testing.
 */
interface FigmaCache {
    /**
     * Retrieves a cached Figma node payload, or null if not present or unreadable.
     *
     * @param fileKey The Figma file key (e.g. "V123abc").
     * @param nodeId The Figma node identifier (e.g. "1:23").
     * @return [CachedDesignEntry] containing raw JSON and last modified timestamp, or null on cache miss.
     */
    fun get(fileKey: String, nodeId: String): CachedDesignEntry?

    /**
     * Stores the raw JSON response for the given Figma file key and node id.
     *
     * @param fileKey The Figma file key.
     * @param nodeId The Figma node identifier.
     * @param json The raw JSON payload to cache.
     */
    fun put(fileKey: String, nodeId: String, json: String)

    /**
     * Removes a specific cache entry.
     *
     * @param fileKey The Figma file key.
     * @param nodeId The Figma node identifier.
     * @return true if an entry was found and removed, false otherwise.
     */
    fun remove(fileKey: String, nodeId: String): Boolean

    /**
     * Clears all cached entries managed by this cache instance.
     */
    fun clear()
}
