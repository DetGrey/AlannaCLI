package alanna.figma.api

import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.model.FigmaFrameNode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class FigmaIngestionServiceTest {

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

    @Test
    fun `should fetch and parse target document into strongly-typed FigmaNode`() = runBlocking {
        val mockEngine = MockEngine {
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        val diskCache = InMemoryFigmaCache()

        val service = FigmaIngestionService(restClient, diskCache)
        val documentNode = service.fetchParsedDocument("file123", "1:65")

        assertTrue(documentNode is FigmaFrameNode)
        val frame = documentNode as FigmaFrameNode
        assertEquals("1:65", frame.id)
        assertEquals("MainScreen", frame.name)
        assertEquals("VERTICAL", frame.layoutMode)
    }
}
