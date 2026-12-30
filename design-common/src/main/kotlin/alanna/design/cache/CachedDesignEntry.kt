package alanna.design.cache

import java.time.Instant

/**
 * Represents a cached raw JSON design payload alongside its last modified timestamp.
 *
 * @property json Raw JSON string received from a remote design API.
 * @property lastModified Instant when this cache entry was written or last modified.
 */
data class CachedDesignEntry(
    val json: String,
    val lastModified: Instant
)
