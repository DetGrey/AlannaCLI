package alanna.penpot.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotRestClient] RPC request format, token handling, and HTTP error mapping.
 */
class PenpotRestClientTest {

    /**
     * Verifies that fetchFileJson sends POST /api/rpc/command/get-file with Token header,
     * JSON Accept header, and {"id":"..."} body.
     */
    @Test
    fun `sends POST get-file with Authorization Token header and JSON body`() {
        var capturedUrl = ""
        var capturedMethod: HttpMethod? = null
        var capturedAuth: String? = null
        var capturedAccept: String? = null
        var capturedBody = ""

        val mockEngine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedMethod = request.method
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedAccept = request.headers[HttpHeaders.Accept]
            capturedBody = request.body.toByteArray().decodeToString()
            respond(
                content = """{"id":"file-1","data":{"pagesIndex":{}}}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }

        val client = PenpotRestClient(HttpClient(mockEngine), defaultToken = "secret-token")
        val response = runBlocking { client.fetchFileJson(host = "https://design.penpot.app", fileId = "file-1") }

        assertEquals("https://design.penpot.app/api/rpc/command/get-file", capturedUrl)
        assertEquals(HttpMethod.Post, capturedMethod)
        assertEquals("Token secret-token", capturedAuth)
        assertEquals("application/json", capturedAccept)
        assertEquals("""{"id":"file-1"}""", capturedBody)
        assertTrue(response.contains("file-1"))
    }

    /**
     * Verifies that missing tokens fail fast with MissingTokenException before making network requests.
     */
    @Test
    fun `throws MissingTokenException when no token is configured`() {
        val mockEngine = MockEngine { error("Should not be called") }
        val client = PenpotRestClient(HttpClient(mockEngine), defaultToken = null, environmentToken = { null })

        assertFailsWith<PenpotApiException.MissingTokenException> {
            runBlocking { client.fetchFileJson(fileId = "file-1") }
        }
    }

    /**
     * Verifies that HTTP error statuses map to their corresponding PenpotApiException subclasses.
     */
    @ParameterizedTest(name = "HTTP {0} throws {1}")
    @MethodSource("httpErrorStatusCases")
    fun `maps HTTP error statuses to expected PenpotApiException`(
        statusCode: HttpStatusCode,
        expectedExceptionClass: KClass<out PenpotApiException>
    ) {
        val mockEngine = MockEngine { respond(content = """{"type":"error"}""", status = statusCode) }
        val client = PenpotRestClient(HttpClient(mockEngine), defaultToken = "test-token")

        assertFailsWith(expectedExceptionClass) {
            runBlocking { client.fetchFileJson(fileId = "file-1") }
        }
    }

    companion object {
        /** Supplies HTTP status code cases for parameterized error mapping tests. */
        @JvmStatic
        fun httpErrorStatusCases(): List<Arguments> = listOf(
            Arguments.of(HttpStatusCode.Unauthorized, PenpotApiException.UnauthorizedException::class),
            Arguments.of(HttpStatusCode.Forbidden, PenpotApiException.ForbiddenException::class),
            Arguments.of(HttpStatusCode.NotFound, PenpotApiException.NotFoundException::class),
            Arguments.of(HttpStatusCode.TooManyRequests, PenpotApiException.RateLimitExceededException::class),
            Arguments.of(HttpStatusCode.InternalServerError, PenpotApiException.PenpotNetworkException::class)
        )
    }
}
