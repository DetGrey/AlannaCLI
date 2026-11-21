package alanna.figma.api

import alanna.figma.cache.DiskFigmaCache
import alanna.figma.cache.FigmaCache
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.model.FigmaJsonParser
import alanna.figma.model.FigmaNode
import alanna.figma.target.FigmaTarget
import alanna.figma.target.FigmaTargetParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Transparent ingestion service and repository coordinating local caching and remote Figma REST API calls (ADR-03, FR-04).
 *
 * Implements offline-first caching semantics:
 * 1. Checks local cache first (instant return, zero network latency, sub-300 ms NFR-01).
 * 2. On cache miss or explicit [--refresh], queries [FigmaRestClient] over HTTPS and stores response in cache.
 * 3. Supports [--no-cache] ephemeral zero-disk mode via [InMemoryFigmaCache] for ISO 27001 / confidential NDA environments.
 *
 * @property restClient The Ktor REST client used for remote API queries.
 * @property diskCache Persistent disk cache manager targeting user's XDG cache directory.
 * @property inMemoryCache Ephemeral in-memory cache used when `noCache = true`.
 */
class FigmaIngestionService(
    private val restClient: FigmaRestClient,
    private val diskCache: FigmaCache = DiskFigmaCache(),
    private val inMemoryCache: FigmaCache = InMemoryFigmaCache()
) : Closeable {

    /**
     * Fetches raw Figma node JSON payload with transparent cache fallback.
     *
     * @param fileKey The Figma file identifier.
     * @param nodeId The target node identifier (e.g., "1:65" or "1-65").
     * @param refresh If true, bypasses reading from cache and forces a live API fetch, updating cache.
     * @param noCache If true, uses ephemeral in-memory cache and prevents writing to disk.
     * @param token Optional per-call token override.
     * @return Raw JSON string received from cache or remote API.
     */
    suspend fun fetchNodeJson(
        fileKey: String,
        nodeId: String,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): String {
        val normalizedId = FigmaTargetParser.normalizeNodeId(nodeId)
        val targetCache = if (noCache) inMemoryCache else diskCache

        if (!refresh) {
            val cached = targetCache.get(fileKey, normalizedId)
            if (cached != null) {
                return cached.json
            }
        }

        val networkJson = restClient.fetchNodeJson(
            fileKey = fileKey,
            nodeId = normalizedId,
            token = token
        )

        targetCache.put(fileKey, normalizedId, networkJson)
        return networkJson
    }

    /**
     * Fetches and parses the target root [FigmaNode] AST document.
     *
     * @param fileKey The Figma file identifier.
     * @param nodeId The target node identifier.
     * @param refresh Whether to force live remote fetch.
     * @param noCache Whether to enforce ephemeral zero-disk caching.
     * @param token Optional per-call token override.
     * @return Strongly-typed root [FigmaNode] ready for IR transformation.
     */
    suspend fun fetchParsedDocument(
        fileKey: String,
        nodeId: String,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): FigmaNode {
        val json = fetchNodeJson(
            fileKey = fileKey,
            nodeId = nodeId,
            refresh = refresh,
            noCache = noCache,
            token = token
        )
        return FigmaJsonParser.extractDocument(json, nodeId)
    }

    /**
     * Fetches raw Figma node JSON payload with transparent cache fallback based on a [FigmaTarget].
     */
    suspend fun fetchNodeJson(
        target: FigmaTarget,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): String = when (target) {
        is FigmaTarget.LocalFile -> withContext(Dispatchers.IO) {
            Files.readString(target.jsonPath, StandardCharsets.UTF_8)
        }
        is FigmaTarget.Remote -> fetchNodeJson(
            fileKey = target.fileKey,
            nodeId = target.nodeId,
            refresh = refresh,
            noCache = noCache,
            token = token
        )
    }

    /**
     * Fetches and parses the target root [FigmaNode] AST document based on a [FigmaTarget].
     */
    suspend fun fetchParsedDocument(
        target: FigmaTarget,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): FigmaNode = when (target) {
        is FigmaTarget.LocalFile -> {
            val json = withContext(Dispatchers.IO) {
                Files.readString(target.jsonPath, StandardCharsets.UTF_8)
            }
            FigmaJsonParser.extractDocument(json, target.nodeId)
        }
        is FigmaTarget.Remote -> fetchParsedDocument(
            fileKey = target.fileKey,
            nodeId = target.nodeId,
            refresh = refresh,
            noCache = noCache,
            token = token
        )
    }

    override fun close() {
        restClient.close()
    }
}
