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
 * Origin of a Figma design document retrieved by [FigmaIngestionService] (FR-18, NFR-01, NFR-02).
 *
 * @property displayLabel Human-readable label shown in pipeline profiling tables.
 */
enum class FigmaIngestionSource(val displayLabel: String) {
    /** Returned from local disk or ephemeral in-memory cache without network I/O. */
    CACHE_HIT("cache hit"),

    /** Loaded directly from a local JSON file target. */
    LOCAL_FILE("local file"),

    /** Fetched live over HTTPS from the Figma REST API, parsed, and cached locally. */
    REMOTE_API("remote API, local")
}

/**
 * Split timing metrics for a Figma ingestion operation separating local CPU/disk work
 * from external network transport time (FR-18, NFR-01, NFR-02).
 *
 * @property source Origin of the ingested payload.
 * @property localDurationNanos Local CPU/I/O duration in nanoseconds (cache lookup/store, local file read, JSON parse).
 * @property networkDurationNanos External HTTPS request duration in nanoseconds (`0` for cache hits and local files).
 */
data class FigmaIngestionMetrics(
    val source: FigmaIngestionSource,
    val localDurationNanos: Long,
    val networkDurationNanos: Long = 0L
)

/**
 * Combined result pairing a parsed [FigmaNode] AST root with its [FigmaIngestionMetrics].
 *
 * @property document Strongly-typed root [FigmaNode] extracted from the Figma response.
 * @property metrics Local vs. external network timing breakdown for this ingestion call.
 */
data class FigmaIngestionResult(
    val document: FigmaNode,
    val metrics: FigmaIngestionMetrics
)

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
 * @property nanoTimeProvider High-resolution monotonic clock provider used for split latency profiling.
 */
class FigmaIngestionService(
    private val restClient: FigmaRestClient,
    private val diskCache: FigmaCache = DiskFigmaCache(),
    private val inMemoryCache: FigmaCache = InMemoryFigmaCache(),
    private val nanoTimeProvider: () -> Long = System::nanoTime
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
    ): FigmaNode = fetchParsedDocument(
        target = FigmaTarget.Remote(fileKey = fileKey, nodeId = nodeId),
        refresh = refresh,
        noCache = noCache,
        token = token
    ).document

    /**
     * Fetches and parses the target root [FigmaNode] AST document for [target] while recording
     * split timing metrics distinguishing local CPU/I/O work from external REST API latency
     * (FR-18, NFR-01, NFR-02).
     *
     * @param target Resolved Figma design target (local JSON file or remote Figma node).
     * @param refresh Whether to bypass cache reads and force a live remote fetch.
     * @param noCache Whether to enforce ephemeral zero-disk caching.
     * @param token Optional per-call Figma API token override.
     * @return [FigmaIngestionResult] pairing the parsed [FigmaNode] with [FigmaIngestionMetrics].
     */
    suspend fun fetchParsedDocument(
        target: FigmaTarget,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): FigmaIngestionResult = when (target) {
        is FigmaTarget.LocalFile -> ingestLocalFileWithMetrics(target)
        is FigmaTarget.Remote -> ingestRemoteWithMetrics(target, refresh, noCache, token)
    }

    /**
     * Fetches the raw `/nodes` response for [target] live from the Figma API, without reading or
     * writing any cache, and checks that it holds the requested node. Used by `alanna fetch` to save
     * a frame as a local JSON file that `alanna check` can read.
     *
     * @param target The Figma file and node to fetch.
     * @param token Optional per-call Figma API token override.
     * @return The response body exactly as Figma returned it.
     * @throws FigmaApiException.NotFoundException When the response does not contain the node.
     * @throws FigmaApiException For token, permission, rate-limit and network errors from [FigmaRestClient].
     */
    suspend fun downloadNodeJson(target: FigmaTarget.Remote, token: String? = null): String {
        val normalizedId = FigmaTargetParser.normalizeNodeId(target.nodeId)
        val json = restClient.fetchNodeJson(fileKey = target.fileKey, nodeId = normalizedId, token = token)
        requireNodeDocument(json, target.fileKey, normalizedId)
        return json
    }

    /**
     * Parses a `/nodes` response and returns the document of [nodeId], or throws
     * [FigmaApiException.NotFoundException] when Figma returned no document for it, e.g.
     * `{"nodes":{"1:23":null}}` for a deleted frame.
     */
    private fun requireNodeDocument(json: String, fileKey: String, nodeId: String): FigmaNode {
        val response = FigmaJsonParser.parseNodesResponse(json)
        return FigmaJsonParser.resolveNodeDocumentOrNull(response, nodeId)
            ?: throw FigmaApiException.NotFoundException(
                fileKey = fileKey,
                nodeId = nodeId,
                message = "Figma node '$nodeId' was not found in file '$fileKey'. Please check the URL or node ID."
            )
    }

    private suspend fun ingestLocalFileWithMetrics(target: FigmaTarget.LocalFile): FigmaIngestionResult {
        val localStart = nanoTimeProvider()
        val json = withContext(Dispatchers.IO) {
            Files.readString(target.jsonPath, StandardCharsets.UTF_8)
        }
        val document = FigmaJsonParser.extractDocument(json, target.nodeId)
        val localNanos = elapsedNanosSince(localStart)
        return FigmaIngestionResult(
            document = document,
            metrics = FigmaIngestionMetrics(
                source = FigmaIngestionSource.LOCAL_FILE,
                localDurationNanos = localNanos,
                networkDurationNanos = 0L
            )
        )
    }

    private suspend fun ingestRemoteWithMetrics(
        target: FigmaTarget.Remote,
        refresh: Boolean,
        noCache: Boolean,
        token: String?
    ): FigmaIngestionResult {
        val normalizedId = FigmaTargetParser.normalizeNodeId(target.nodeId)
        val targetCache = if (noCache) inMemoryCache else diskCache

        val lookupStart = nanoTimeProvider()
        val cached = if (!refresh) targetCache.get(target.fileKey, normalizedId) else null
        val lookupNanos = elapsedNanosSince(lookupStart)

        if (cached != null) {
            val parseStart = nanoTimeProvider()
            val document = FigmaJsonParser.extractDocument(cached.json, normalizedId)
            val parseNanos = elapsedNanosSince(parseStart)
            return FigmaIngestionResult(
                document = document,
                metrics = FigmaIngestionMetrics(
                    source = FigmaIngestionSource.CACHE_HIT,
                    localDurationNanos = lookupNanos + parseNanos,
                    networkDurationNanos = 0L
                )
            )
        }

        val networkStart = nanoTimeProvider()
        val networkJson = restClient.fetchNodeJson(
            fileKey = target.fileKey,
            nodeId = normalizedId,
            token = token
        )
        val networkNanos = elapsedNanosSince(networkStart)

        val postStart = nanoTimeProvider()
        // Parse and verify the requested node before persisting so invalid or missing-node payloads never poison the cache.
        val document = requireNodeDocument(networkJson, target.fileKey, normalizedId)
        targetCache.put(target.fileKey, normalizedId, networkJson)
        val postNanos = elapsedNanosSince(postStart)

        return FigmaIngestionResult(
            document = document,
            metrics = FigmaIngestionMetrics(
                source = FigmaIngestionSource.REMOTE_API,
                localDurationNanos = lookupNanos + postNanos,
                networkDurationNanos = networkNanos
            )
        )
    }

    private fun elapsedNanosSince(startNanos: Long): Long =
        (nanoTimeProvider() - startNanos).coerceAtLeast(0L)

    override fun close() {
        restClient.close()
    }
}
