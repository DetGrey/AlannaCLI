package alanna.penpot.api

import alanna.design.DesignIngestionSource
import alanna.penpot.cache.InMemoryPenpotCache
import alanna.penpot.model.PenpotJsonParser
import alanna.penpot.target.PenpotTarget
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotIngestionService] offline-first caching, subtree pruning, `--refresh`,
 * `--no-cache`, and `downloadBoardJson`.
 */
class PenpotIngestionServiceTest {

    private val fullFileResponse: String = """
        {
          "id": "file-1",
          "name": "LifeTogether",
          "data": {
            "pagesIndex": {
              "page-1": {
                "id": "page-1",
                "name": "Auth",
                "objects": {
                  "board-a": {
                    "id": "board-a",
                    "name": "Login",
                    "type": "frame",
                    "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                    "shapes": ["child-a"]
                  },
                  "child-a": {
                    "id": "child-a",
                    "name": "Title",
                    "type": "text",
                    "parentId": "board-a"
                  },
                  "board-other": {
                    "id": "board-other",
                    "name": "UnusedBoard",
                    "type": "frame",
                    "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                    "shapes": []
                  }
                }
              }
            }
          }
        }
    """.trimIndent()

    /**
     * Verifies that a remote fetch prunes to the requested board subtree, caches it, and serves
     * subsequent calls from cache with zero network requests.
     */
    @Test
    fun `caches pruned board subtree on miss and serves second call from cache`() {
        val requests = AtomicInteger(0)
        val mockEngine = MockEngine {
            requests.incrementAndGet()
            respond(
                content = fullFileResponse,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val diskCache = InMemoryPenpotCache()
        val service = PenpotIngestionService(
            restClient = PenpotRestClient(HttpClient(mockEngine), defaultToken = "tok"),
            diskCache = diskCache
        )
        val target = PenpotTarget.Remote(
            host = "https://design.penpot.app",
            fileId = "file-1",
            pageId = "page-1",
            boardId = "board-a"
        )

        val first = runBlocking { service.fetchParsedDocument(target) }
        val second = runBlocking { service.fetchParsedDocument(target) }

        assertEquals(1, requests.get())
        assertEquals(DesignIngestionSource.REMOTE_API, first.metrics.source)
        assertEquals(DesignIngestionSource.CACHE_HIT, second.metrics.source)
        assertEquals("Login", second.document.name)
        val cachedEntry = assertNotNull(diskCache.get("file-1", "page-1", "board-a"))
        assertTrue(cachedEntry.json.contains("board-a"))
        assertFalse(cachedEntry.json.contains("board-other"))
    }

    /**
     * Verifies that refresh=true bypasses cached entries and performs a live API call.
     */
    @Test
    fun `refresh bypasses cache and fetches live from API`() {
        val requests = AtomicInteger(0)
        val mockEngine = MockEngine {
            requests.incrementAndGet()
            respond(content = fullFileResponse, status = HttpStatusCode.OK)
        }
        val service = PenpotIngestionService(
            restClient = PenpotRestClient(HttpClient(mockEngine), defaultToken = "tok"),
            diskCache = InMemoryPenpotCache()
        )
        val target = PenpotTarget.Remote("https://design.penpot.app", "file-1", "page-1", "board-a")

        runBlocking { service.fetchParsedDocument(target) }
        val refreshed = runBlocking { service.fetchParsedDocument(target, refresh = true) }

        assertEquals(2, requests.get())
        assertEquals(DesignIngestionSource.REMOTE_API, refreshed.metrics.source)
    }

    /**
     * Verifies that downloadBoardJson returns only the requested board subtree without writing to diskCache.
     */
    @Test
    fun `downloadBoardJson returns compact board subtree without touching disk cache`() {
        val mockEngine = MockEngine { respond(content = fullFileResponse, status = HttpStatusCode.OK) }
        val diskCache = InMemoryPenpotCache()
        val service = PenpotIngestionService(
            restClient = PenpotRestClient(HttpClient(mockEngine), defaultToken = "tok"),
            diskCache = diskCache
        )
        val target = PenpotTarget.Remote("https://design.penpot.app", "file-1", "page-1", "board-a")

        val json = runBlocking { service.downloadBoardJson(target) }

        assertTrue(json.contains("board-a"))
        assertFalse(json.contains("board-other"))
        assertEquals(null, diskCache.get("file-1", "page-1", "board-a"))
    }
}
