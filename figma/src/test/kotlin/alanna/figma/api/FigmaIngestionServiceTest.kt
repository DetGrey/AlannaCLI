package alanna.figma.api

import alanna.design.DesignIngestionSource
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaLayoutMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [FigmaIngestionService], verifying multi-tier caching semantics,
 * transparent API fallbacks, and typed error propagation.
 */
class FigmaIngestionServiceTest {

    companion object {
        @JvmStatic
        fun httpErrorStatusCases() = listOf(
            Arguments.of(HttpStatusCode.Unauthorized, FigmaApiException.UnauthorizedException::class),
            Arguments.of(HttpStatusCode.NotFound, FigmaApiException.NotFoundException::class),
            Arguments.of(HttpStatusCode.TooManyRequests, FigmaApiException.RateLimitExceededException::class),
            Arguments.of(HttpStatusCode.InternalServerError, FigmaApiException.FigmaNetworkException::class)
        )
    }

    private val sampleJson = """
        {
          "name": "Project Alpha",
          "nodes": {
            "1:65": {
              "document": {
                "id": "1:65",
                "name": "MainScreen",
                "type": "FRAME",
                "layoutMode": "VERTICAL"
              }
            }
          }
        }
    """.trimIndent()

    /**
     * Checks that a cache hit immediately returns cached JSON without making any remote HTTP network calls.
     */
    @Test
    fun `should return cached JSON immediately on cache hit without making HTTP call`() = runBlocking {
        val networkCallCount = AtomicInteger(0)
        val mockEngine = MockEngine {
            networkCallCount.incrementAndGet()
            respond(content = "network-response", status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        val inMemoryCache = InMemoryFigmaCache()

        // Prepopulate disk cache
        diskCache.put("file123", "1:65", sampleJson)

        val service = FigmaIngestionService(restClient, diskCache, inMemoryCache)
        val result = service.fetchNodeJson("file123", "1:65", refresh = false)

        assertEquals(sampleJson, result)
        assertEquals(0, networkCallCount.get(), "No network call should be made on cache hit")
    }

    /**
     * Checks that a cache miss triggers a remote HTTP network call and stores the response in cache.
     */
    @Test
    fun `should make HTTP call on cache miss and store result in cache`() = runBlocking {
        val networkCallCount = AtomicInteger(0)
        val mockEngine = MockEngine {
            networkCallCount.incrementAndGet()
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        val inMemoryCache = InMemoryFigmaCache()

        val service = FigmaIngestionService(restClient, diskCache, inMemoryCache)
        assertNull(diskCache.get("file123", "1:65"), "Cache should initially be empty")

        val result = service.fetchNodeJson("file123", "1:65", refresh = false)

        assertEquals(sampleJson, result)
        assertEquals(1, networkCallCount.get(), "Expected exactly 1 network call on cache miss")

        val cachedEntry = checkNotNull(diskCache.get("file123", "1:65")) { "Expected cache entry after miss" }
        assertEquals(sampleJson, cachedEntry.json)
    }

    /**
     * Checks that refresh = true forces a live remote fetch, bypassing cache read and updating stored data.
     */
    @Test
    fun `should bypass cache read and update cache when refresh is true`() = runBlocking {
        val networkCallCount = AtomicInteger(0)
        val freshJson = """{"name": "Updated", "nodes": {"1:65": {"document": {"id": "1:65", "name": "Fresh", "type": "FRAME"}}}}"""
        val oldJson = """{"name": "Stale", "nodes": {"1:65": {"document": {"id": "1:65", "name": "Stale", "type": "FRAME"}}}}"""

        val mockEngine = MockEngine {
            networkCallCount.incrementAndGet()
            respond(content = freshJson, status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        diskCache.put("file123", "1:65", oldJson)

        val service = FigmaIngestionService(restClient, diskCache)
        val result = service.fetchNodeJson("file123", "1:65", refresh = true)

        assertEquals(freshJson, result)
        assertEquals(1, networkCallCount.get(), "Network call must occur when refresh = true")

        val updatedEntry = checkNotNull(diskCache.get("file123", "1:65")) { "Expected updated cache entry" }
        assertEquals(freshJson, updatedEntry.json)
    }

    /**
     * Checks that noCache = true isolates caching in ephemeral RAM and prevents disk writes.
     */
    @Test
    fun `should use in-memory RAM cache and avoid disk cache writes when noCache is true`() = runBlocking {
        val mockEngine = MockEngine {
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        val inMemoryCache = InMemoryFigmaCache()

        val service = FigmaIngestionService(restClient, diskCache, inMemoryCache)
        val result = service.fetchNodeJson("file123", "1:65", noCache = true)

        assertEquals(sampleJson, result)
        assertNull(diskCache.get("file123", "1:65"), "Disk cache must remain empty in zero-disk mode")

        val ramEntry = checkNotNull(inMemoryCache.get("file123", "1:65")) { "RAM cache must receive the payload" }
        assertEquals(sampleJson, ramEntry.json)
    }

    /**
     * Checks that fetchParsedDocument retrieves and parses raw JSON into strongly-typed FigmaNode.
     */
    @Test
    fun `should fetch and parse target document into strongly-typed FigmaNode`() = runBlocking {
        val mockEngine = MockEngine {
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()

        val service = FigmaIngestionService(restClient, diskCache)
        val documentNode = service.fetchParsedDocument("file123", "1:65")

        val frame = assertIs<FigmaFrameNode>(documentNode)
        assertEquals("1:65", frame.id)
        assertEquals("MainScreen", frame.name)
        assertEquals(FigmaLayoutMode.VERTICAL, frame.layoutMode)
    }

    /**
     * Checks that HTTP API errors propagate as typed FigmaApiException on cache miss and keep the cache clean.
     */
    @ParameterizedTest(name = "HTTP {0} propagates as {1} on cache miss")
    @MethodSource("httpErrorStatusCases")
    fun `propagates typed FigmaApiException on cache miss and leaves cache empty`(
        status: HttpStatusCode,
        expectedExceptionClass: KClass<out FigmaApiException>
    ) = runBlocking {
        val mockEngine = MockEngine {
            respond(content = "Error", status = status)
        }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        val service = FigmaIngestionService(restClient, diskCache)

        assertFailsWith(expectedExceptionClass) {
            service.fetchNodeJson("file123", "1:65", refresh = false)
        }
        assertNull(diskCache.get("file123", "1:65"), "Cache must remain empty when network call fails")
    }

    /**
     * Checks that a failed refresh call preserves the existing cached entry without overwriting or corruption.
     */
    @Test
    fun `failed refresh preserves existing cached node without corruption`() = runBlocking {
        val oldJson = """{"name": "Stale", "nodes": {"1:65": {"document": {"id": "1:65"}}}}"""
        val mockEngine = MockEngine {
            respond(content = "Internal Server Error", status = HttpStatusCode.InternalServerError)
        }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        diskCache.put("file123", "1:65", oldJson)

        val service = FigmaIngestionService(restClient, diskCache)

        assertFailsWith<FigmaApiException.FigmaNetworkException> {
            service.fetchNodeJson("file123", "1:65", refresh = true)
        }

        val preservedEntry = diskCache.get("file123", "1:65")
        assertEquals(oldJson, preservedEntry?.json, "Existing cache entry must be preserved on network failure")
    }

    /**
     * Checks that fetchParsedDocument records CACHE_HIT with zero network duration
     * and positive local lookup/parse time on a cache hit.
     */
    @Test
    fun `fetchParsedDocument reports CACHE_HIT and zero network time on cache hit`(): Unit = runBlocking {
        val clockNanos = AtomicLong(1_000_000L)
        val mockEngine = MockEngine { error("Network must not be called on cache hit") }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        diskCache.put("file123", "1:65", sampleJson)

        val service = FigmaIngestionService(
            restClient = restClient,
            diskCache = diskCache,
            nanoTimeProvider = { clockNanos.addAndGet(500_000L) }
        )

        val result = service.fetchParsedDocument(
            alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65")
        )

        assertEquals(DesignIngestionSource.CACHE_HIT, result.metrics.source)
        assertEquals(0L, result.metrics.networkDurationNanos)
        assertEquals(1_000_000L, result.metrics.localDurationNanos)
        assertIs<FigmaFrameNode>(result.document)
    }

    /**
     * Checks that fetchParsedDocument separates external network duration from local
     * cache-write and JSON-parsing time on a cold remote API call.
     */
    @Test
    fun `fetchParsedDocument isolates network time from local overhead on remote fetch`(): Unit = runBlocking {
        val clockNanos = AtomicLong(0L)
        val mockEngine = MockEngine {
            clockNanos.addAndGet(50_000_000L) // Simulate 50 ms external HTTPS roundtrip
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()

        val service = FigmaIngestionService(
            restClient = restClient,
            diskCache = diskCache,
            nanoTimeProvider = { clockNanos.addAndGet(1_000_000L) } // 1 ms per local step boundary
        )

        val result = service.fetchParsedDocument(
            alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65")
        )

        assertEquals(DesignIngestionSource.REMOTE_API, result.metrics.source)
        assertEquals(51_000_000L, result.metrics.networkDurationNanos)
        assertEquals(2_000_000L, result.metrics.localDurationNanos)
        assertIs<FigmaFrameNode>(result.document)
    }

    /**
     * Checks that fetchParsedDocument records LOCAL_FILE source and zero network time
     * when reading from a local JSON file target.
     */
    @Test
    fun `fetchParsedDocument reports LOCAL_FILE for local JSON targets`(@TempDir tempDir: Path): Unit = runBlocking {
        val jsonFile = tempDir.resolve("screen.json")
        Files.writeString(jsonFile, sampleJson)
        val clockNanos = AtomicLong(0L)
        val restClient = FigmaRestClient(HttpClient(MockEngine { error("No network for local file") }), defaultToken = "token")

        val service = FigmaIngestionService(
            restClient = restClient,
            diskCache = InMemoryFigmaCache(),
            nanoTimeProvider = { clockNanos.addAndGet(2_000_000L) }
        )

        val result = service.fetchParsedDocument(
            alanna.figma.target.FigmaTarget.LocalFile(jsonPath = jsonFile, nodeId = "1:65")
        )

        assertEquals(DesignIngestionSource.LOCAL_FILE, result.metrics.source)
        assertEquals(0L, result.metrics.networkDurationNanos)
        assertEquals(2_000_000L, result.metrics.localDurationNanos)
        assertIs<FigmaFrameNode>(result.document)
    }

    /**
     * Checks that an HTTP 200 response with a null node entry throws NotFoundException
     * and does not persist the unusable payload into the cache.
     */
    @Test
    fun `fetchParsedDocument throws NotFoundException on null node entry and leaves cache empty`(): Unit = runBlocking {
        val nullNodeJson = """{"name": "Project Alpha", "nodes": {"1:65": null}}"""
        val mockEngine = MockEngine {
            respond(content = nullNodeJson, status = HttpStatusCode.OK)
        }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        val service = FigmaIngestionService(restClient, diskCache)

        val ex = assertFailsWith<FigmaApiException.NotFoundException> {
            service.fetchParsedDocument(
                alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65")
            )
        }

        val message = checkNotNull(ex.message)
        assertTrue(message.contains("1:65"))
        assertTrue(message.contains("file123"))
        assertNull(diskCache.get("file123", "1:65"), "Null-node response must not be cached")
    }

    /**
     * Checks that malformed remote JSON fails before caching and preserves any prior cache entry on refresh.
     */
    @Test
    fun `fetchParsedDocument does not overwrite cache when remote JSON is malformed`(): Unit = runBlocking {
        val oldJson = """{"name": "Stale", "nodes": {"1:65": {"document": {"id": "1:65"}}}}"""
        val mockEngine = MockEngine {
            respond(content = "{not-valid-json", status = HttpStatusCode.OK)
        }
        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()
        diskCache.put("file123", "1:65", oldJson)
        val service = FigmaIngestionService(restClient, diskCache)

        assertFailsWith<Exception> {
            service.fetchParsedDocument(
                target = alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65"),
                refresh = true
            )
        }

        assertEquals(oldJson, diskCache.get("file123", "1:65")?.json)
    }

    /**
     * Checks that downloadNodeJson fetches live even when the frame is cached, and returns the body unchanged.
     */
    @Test
    fun `downloadNodeJson fetches live and ignores a cached frame`(): Unit = runBlocking {
        val mockEngine = MockEngine { respond(content = sampleJson, status = HttpStatusCode.OK) }
        val diskCache = InMemoryFigmaCache()
        diskCache.put("file123", "1:65", "cached")
        val service = FigmaIngestionService(FigmaRestClient(HttpClient(mockEngine), defaultToken = "token"), diskCache)

        val json = service.downloadNodeJson(alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1-65"))

        assertEquals(sampleJson, json)
    }

    /**
     * Checks that downloadNodeJson does not write the fetched frame to the cache.
     */
    @Test
    fun `downloadNodeJson does not write the cache`(): Unit = runBlocking {
        val mockEngine = MockEngine { respond(content = sampleJson, status = HttpStatusCode.OK) }
        val diskCache = InMemoryFigmaCache()
        val service = FigmaIngestionService(FigmaRestClient(HttpClient(mockEngine), defaultToken = "token"), diskCache)

        service.downloadNodeJson(alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65"))

        assertNull(diskCache.get("file123", "1:65"))
    }

    /**
     * Checks that downloadNodeJson reports a response without the requested frame as not found.
     */
    @Test
    fun `downloadNodeJson rejects a response without the frame`(): Unit = runBlocking {
        val mockEngine = MockEngine { respond(content = """{"name":"App","nodes":{"1:65":null}}""", status = HttpStatusCode.OK) }
        val service = FigmaIngestionService(FigmaRestClient(HttpClient(mockEngine), defaultToken = "token"), InMemoryFigmaCache())

        assertFailsWith<FigmaApiException.NotFoundException> {
            service.downloadNodeJson(alanna.figma.target.FigmaTarget.Remote(fileKey = "file123", nodeId = "1:65"))
        }
    }
}
