package alanna.penpot.api

import alanna.design.DesignIngestionMetrics
import alanna.design.DesignIngestionSource
import alanna.penpot.cache.DiskPenpotCache
import alanna.penpot.cache.InMemoryPenpotCache
import alanna.penpot.cache.PenpotCache
import alanna.penpot.model.PenpotJsonParser
import alanna.penpot.model.PenpotNode
import alanna.penpot.target.PenpotTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Combined result pairing a parsed [PenpotNode] root with its [DesignIngestionMetrics].
 *
 * @property document Reconstructed root [PenpotNode].
 * @property metrics Local vs. external network timing breakdown for this ingestion call.
 */
data class PenpotIngestionResult(
    val document: PenpotNode,
    val metrics: DesignIngestionMetrics
)

/**
 * Offline-first ingestion service for Penpot designs, coordinating local JSON files,
 * disk/in-memory caching, and remote [PenpotRestClient] calls (ADR-03).
 *
 * Remote responses from `get-file` are pruned to the target board subtree via
 * [PenpotJsonParser.extractSubtreeJson] before caching so cached files stay compact.
 *
 * @property restClient Ktor RPC client used for remote `get-file` calls.
 * @property diskCache Persistent disk cache manager.
 * @property inMemoryCache Ephemeral in-memory cache used when `noCache = true`.
 * @property nanoTimeProvider High-resolution monotonic clock provider used for `--profile` metrics.
 */
class PenpotIngestionService(
    private val restClient: PenpotRestClient = PenpotRestClient.create(),
    private val diskCache: PenpotCache = DiskPenpotCache(),
    private val inMemoryCache: PenpotCache = InMemoryPenpotCache(),
    private val nanoTimeProvider: () -> Long = System::nanoTime
) : Closeable {

    /**
     * Fetches and parses the target root [PenpotNode] for [target] while recording split
     * local vs. network latency metrics.
     *
     * @param target Local JSON file or remote Penpot board target.
     * @param refresh Whether to bypass cache reads and force a live remote fetch.
     * @param noCache Whether to enforce ephemeral zero-disk caching.
     * @param token Optional per-call Penpot access token override.
     * @return [PenpotIngestionResult] pairing the parsed [PenpotNode] with [DesignIngestionMetrics].
     */
    suspend fun fetchParsedDocument(
        target: PenpotTarget,
        refresh: Boolean = false,
        noCache: Boolean = false,
        token: String? = null
    ): PenpotIngestionResult = when (target) {
        is PenpotTarget.LocalFile -> ingestLocalFile(target)
        is PenpotTarget.Remote -> ingestRemote(target, refresh, noCache, token)
    }

    /**
     * Fetches [target] live from the Penpot RPC API without reading or writing any cache,
     * and returns the compact single-screen JSON subtree ready for `alanna check`.
     *
     * @param target Remote Penpot file, page, and optional board target.
     * @param token Optional per-call Penpot access token override.
     * @return Compact JSON string containing the requested board subtree.
     */
    suspend fun downloadBoardJson(target: PenpotTarget.Remote, token: String? = null): String {
        val rawFileJson = restClient.fetchFileJson(
            host = target.host,
            fileId = target.fileId,
            token = token
        )
        return PenpotJsonParser.extractSubtreeJson(
            json = rawFileJson,
            pageId = target.pageId,
            boardId = target.boardId
        )
    }

    private suspend fun ingestLocalFile(target: PenpotTarget.LocalFile): PenpotIngestionResult {
        val start = nanoTimeProvider()
        val json = withContext(Dispatchers.IO) {
            Files.readString(target.jsonPath, StandardCharsets.UTF_8)
        }
        val document = PenpotJsonParser.extractDocument(
            json = json,
            pageId = target.pageId,
            boardId = target.boardId
        )
        val localNanos = elapsedNanosSince(start)
        return PenpotIngestionResult(
            document = document,
            metrics = DesignIngestionMetrics(
                source = DesignIngestionSource.LOCAL_FILE,
                localDurationNanos = localNanos,
                networkDurationNanos = 0L
            )
        )
    }

    private suspend fun ingestRemote(
        target: PenpotTarget.Remote,
        refresh: Boolean,
        noCache: Boolean,
        token: String?
    ): PenpotIngestionResult {
        val activeCache = if (noCache) inMemoryCache else diskCache
        val lookupStart = nanoTimeProvider()
        val cached = if (!refresh) activeCache.get(target.fileId, target.pageId, target.boardId) else null
        val lookupNanos = elapsedNanosSince(lookupStart)

        if (cached != null) {
            val parseStart = nanoTimeProvider()
            val document = PenpotJsonParser.extractDocument(cached.json, boardId = target.boardId)
            val parseNanos = elapsedNanosSince(parseStart)
            return PenpotIngestionResult(
                document = document,
                metrics = DesignIngestionMetrics(
                    source = DesignIngestionSource.CACHE_HIT,
                    localDurationNanos = lookupNanos + parseNanos,
                    networkDurationNanos = 0L
                )
            )
        }

        val networkStart = nanoTimeProvider()
        val rawFileJson = restClient.fetchFileJson(host = target.host, fileId = target.fileId, token = token)
        val networkNanos = elapsedNanosSince(networkStart)

        val postStart = nanoTimeProvider()
        val compactJson = PenpotJsonParser.extractSubtreeJson(rawFileJson, target.pageId, target.boardId)
        val document = PenpotJsonParser.extractDocument(compactJson, boardId = target.boardId)
        activeCache.put(target.fileId, target.pageId, target.boardId, compactJson)
        val postNanos = elapsedNanosSince(postStart)

        return PenpotIngestionResult(
            document = document,
            metrics = DesignIngestionMetrics(
                source = DesignIngestionSource.REMOTE_API,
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
