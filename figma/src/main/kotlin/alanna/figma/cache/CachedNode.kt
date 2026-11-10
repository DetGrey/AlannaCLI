package alanna.figma.cache

import java.time.Instant

/**
 * Represents a cached Figma JSON node payload alongside its last modified timestamp.
 *
 * @property json The raw JSON string received from the Figma REST API.
 * @property lastModified The instant when this cache entry was written or modified.
 */
data class CachedNode(
    val json: String,
    val lastModified: Instant
)
