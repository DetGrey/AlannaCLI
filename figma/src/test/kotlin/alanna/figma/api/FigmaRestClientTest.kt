package alanna.figma.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FigmaRestClientTest {

    private val sampleJson = """
        {
          "name": "Test Project",
          "nodes": {
            "1:65": {
              "document": {
                "id": "1:65",
                "name": "Frame 1",
                "type": "FRAME"
              }
            }
          }
        }
    """.trimIndent()

    @Test
    fun `should fetch JSON successfully and send X-Figma-Token header for Personal Access Token`() = runBlocking {
        var recordedUrl: String? = null
        var recordedFigmaTokenHeader: String? = null
        var recordedAuthHeader: String? = null

        val mockEngine = MockEngine { request ->
            recordedUrl = request.url.toString()
            recordedFigmaTokenHeader = request.headers["X-Figma-Token"]
            recordedAuthHeader = request.headers["Authorization"]

            respond(
                content = sampleJson,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token-123")
        val response = client.fetchNodeJson("testFileKey", "1:65")

        assertEquals(sampleJson, response)
        assertEquals("https://api.figma.com/v1/files/testFileKey/nodes?ids=1:65", recordedUrl)
        assertEquals("test-token-123", recordedFigmaTokenHeader)
        assertNull(recordedAuthHeader, "Authorization header should not be set for PAT")
    }

    @Test
    fun `should send Authorization Bearer header when token starts with Bearer prefix`() = runBlocking {
        var recordedFigmaTokenHeader: String? = null
        var recordedAuthHeader: String? = null

        val mockEngine = MockEngine { request ->
            recordedFigmaTokenHeader = request.headers["X-Figma-Token"]
            recordedAuthHeader = request.headers["Authorization"]
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "Bearer oauth-token-xyz")
        client.fetchNodeJson("testFileKey", "1:65")

        assertEquals("Bearer oauth-token-xyz", recordedAuthHeader)
        assertNull(recordedFigmaTokenHeader, "X-Figma-Token should not be set for OAuth Bearer token")
    }

    @Test
    fun `should normalize hyphenated node ID from URL to colon in query parameters`() = runBlocking {
        var recordedUrl: String? = null

        val mockEngine = MockEngine { request ->
            recordedUrl = request.url.toString()
            respond(content = sampleJson, status = HttpStatusCode.OK)
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "token")
        client.fetchNodeJson("key123", "1-65")

        assertEquals("https://api.figma.com/v1/files/key123/nodes?ids=1:65", recordedUrl)
    }

    @Test
    fun `should throw MissingTokenException when no token is provided or configured in environment`() {
        val mockEngine = MockEngine { respond(content = "", status = HttpStatusCode.OK) }
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = null)

        val ex = assertThrows(FigmaApiException.MissingTokenException::class.java) {
            runBlocking {
                client.fetchNodeJson("fileKey", "1:65", token = null)
            }
        }
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("FIGMA_TOKEN"))
    }

    @Test
    fun `should throw UnauthorizedException on HTTP 401 with clear diagnostic message`() {
        val mockEngine = MockEngine {
            respond(
                content = """{"err": "Invalid token"}""",
                status = HttpStatusCode.Unauthorized
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "bad-token")
        val ex = assertThrows(FigmaApiException.UnauthorizedException::class.java) {
            runBlocking {
                client.fetchNodeJson("secretFileKey", "1:65")
            }
        }

        assertEquals("secretFileKey", ex.fileKey)
        assertEquals("1:65", ex.nodeId)
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("HTTP 401"))
        assertTrue(message.contains("FIGMA_TOKEN"))
    }

    @Test
    fun `should throw ForbiddenException on HTTP 403`() {
        val mockEngine = MockEngine {
            respond(
                content = """{"err": "Forbidden"}""",
                status = HttpStatusCode.Forbidden
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")
        val ex = assertThrows(FigmaApiException.ForbiddenException::class.java) {
            runBlocking {
                client.fetchNodeJson("forbiddenKey", "2:10")
            }
        }

        assertEquals("forbiddenKey", ex.fileKey)
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("HTTP 403"))
        assertTrue(message.contains("forbiddenKey"))
    }

    @Test
    fun `should throw NotFoundException on HTTP 404`() {
        val mockEngine = MockEngine {
            respond(
                content = """{"err": "File not found"}""",
                status = HttpStatusCode.NotFound
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")
        val ex = assertThrows(FigmaApiException.NotFoundException::class.java) {
            runBlocking {
                client.fetchNodeJson("missingKey", "99:99")
            }
        }

        assertEquals("missingKey", ex.fileKey)
        assertEquals("99:99", ex.nodeId)
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("HTTP 404"))
        assertTrue(message.contains("missingKey"))
    }

    @Test
    fun `should throw RateLimitExceededException on HTTP 429 with retry-after header`() {
        val mockEngine = MockEngine {
            respond(
                content = """{"err": "Rate limit exceeded"}""",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf("Retry-After", "30")
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")
        val ex = assertThrows(FigmaApiException.RateLimitExceededException::class.java) {
            runBlocking {
                client.fetchNodeJson("rateLimitedFile", "1:1")
            }
        }

        assertEquals("rateLimitedFile", ex.fileKey)
        assertEquals(30L, ex.retryAfterSeconds)
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("HTTP 429"))
    }

    @Test
    fun `should throw FigmaNetworkException on unexpected 500 server error`() {
        val mockEngine = MockEngine {
            respond(
                content = "Internal Server Error",
                status = HttpStatusCode.InternalServerError
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")
        val ex = assertThrows(FigmaApiException.FigmaNetworkException::class.java) {
            runBlocking {
                client.fetchNodeJson("serverErrorFile", "1:1")
            }
        }

        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("500"))
    }
}
