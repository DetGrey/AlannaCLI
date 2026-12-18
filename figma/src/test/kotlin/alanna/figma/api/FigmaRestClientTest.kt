package alanna.figma.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.net.ConnectException
import java.net.http.HttpTimeoutException
import java.security.cert.CertPathBuilderException
import javax.net.ssl.SSLHandshakeException
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [FigmaRestClient], verifying HTTP header dispatching, URL query formation,
 * and error handling.
 */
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

    /**
     * Verifies that requests using a Personal Access Token dispatch the token via the X-Figma-Token header.
     */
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

    /**
     * Verifies that requests using an OAuth token dispatch the token via the Authorization Bearer header.
     */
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

    /**
     * Verifies that hyphenated node IDs from Figma URLs are normalized to colon format in query parameters.
     */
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

    /**
     * Verifies that omitting authentication tokens results in a [FigmaApiException.MissingTokenException].
     */
    @Test
    fun `should throw MissingTokenException when no token is provided or configured in environment`() {
        val mockEngine = MockEngine { respond(content = "", status = HttpStatusCode.OK) }
        // No FIGMA_TOKEN either, whatever is set on the machine running the tests.
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = null, environmentToken = { null })

        val ex = assertFailsWith<FigmaApiException.MissingTokenException> {
            runBlocking {
                client.fetchNodeJson("fileKey", "1:65", token = null)
            }
        }
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("FIGMA_TOKEN"))
    }

    /**
     * Verifies that HTTP error statuses map to their corresponding FigmaApiException subclasses.
     */
    @ParameterizedTest(name = "HTTP {0} should throw {1}")
    @MethodSource("httpErrorStatusCases")
    fun `should throw expected FigmaApiException on HTTP error status`(
        statusCode: HttpStatusCode,
        expectedExceptionClass: KClass<out FigmaApiException>,
        expectedMessageSnippet: String
    ) {
        val mockEngine = MockEngine {
            respond(
                content = """{"err": "Error message"}""",
                status = statusCode
            )
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token")
        val ex = assertFailsWith(expectedExceptionClass) {
            runBlocking {
                client.fetchNodeJson("testFileKey", "1:65")
            }
        }

        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains(expectedMessageSnippet), "Expected '$expectedMessageSnippet' in '$message'")
    }

    /**
     * Verifies that 401 and 403 responses are told apart by the `err` text in Figma's body (AL-002).
     */
    @ParameterizedTest(name = "HTTP {0} with body {1} should throw {2}")
    @MethodSource("authorizationErrorCases")
    fun `should map authorization errors by Figma err text`(
        statusCode: Int,
        body: String,
        expectedExceptionClass: KClass<out FigmaApiException>
    ) {
        val mockEngine = MockEngine { respond(content = body, status = HttpStatusCode.fromValue(statusCode)) }
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token")

        assertFailsWith(expectedExceptionClass) {
            runBlocking { client.fetchNodeJson("testFileKey", "1:65") }
        }
    }

    /**
     * Verifies that the expired-token message tells the user to create a new token and update FIGMA_TOKEN.
     */
    @Test
    fun `expired token message explains how to replace the token`() {
        val message = checkNotNull(FigmaApiException.TokenExpiredException("key", "1:65").message)

        assertTrue(message.contains("Personal access tokens") && message.contains("FIGMA_TOKEN"), message)
    }

    /**
     * Verifies that a connection error never ends in "null" and names the cause (AL-017).
     */
    @ParameterizedTest(name = "{0} is described as ''{1}''")
    @MethodSource("connectionErrorCases")
    fun `should describe connection errors without null`(error: Throwable, expectedDescription: String) {
        val mockEngine = MockEngine { throw error }
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")

        val ex = assertFailsWith<FigmaApiException.FigmaNetworkException> {
            runBlocking { client.fetchNodeJson("blockedFile", "1:65") }
        }

        val message = checkNotNull(ex.message)
        assertTrue(message.contains("blockedFile': $expectedDescription."), message)
        assertFalse(message.contains("null"), message)
    }

    /**
     * Verifies that a certificate path (PKIX) error points to antivirus or proxy software (AL-001).
     */
    @Test
    fun `should explain certificate path errors`() {
        val pkix = SSLHandshakeException("PKIX path building failed").apply {
            initCause(CertPathBuilderException("unable to find valid certification path to requested target"))
        }
        val mockEngine = MockEngine { throw pkix }
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")

        val ex = assertFailsWith<FigmaApiException.FigmaNetworkException> {
            runBlocking { client.fetchNodeJson("scannedFile", "1:65") }
        }

        assertTrue(checkNotNull(ex.message).contains("ALANNA_OPTS"), ex.message)
    }

    /**
     * Verifies that a plain connection error suggests a local JSON file instead of certificate settings.
     */
    @Test
    fun `should suggest a local file for other connection errors`() {
        val mockEngine = MockEngine { throw ConnectException("Connection refused") }
        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")

        val ex = assertFailsWith<FigmaApiException.FigmaNetworkException> {
            runBlocking { client.fetchNodeJson("offlineFile", "1:65") }
        }

        val message = checkNotNull(ex.message)
        assertTrue(message.contains("local Figma JSON file") && !message.contains("ALANNA_OPTS"), message)
    }

    /**
     * Verifies that HTTP 429 Too Many Requests responses parse the Retry-After header and throw [FigmaApiException.RateLimitExceededException].
     */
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
        val ex = assertFailsWith<FigmaApiException.RateLimitExceededException> {
            runBlocking {
                client.fetchNodeJson("rateLimitedFile", "1:1")
            }
        }

        assertEquals("rateLimitedFile", ex.fileKey)
        assertEquals(30L, ex.retryAfterSeconds)
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("HTTP 429"))
    }

    /**
     * Verifies that HTTP client timeout exceptions map to [FigmaApiException.FigmaNetworkException]
     * with an actionable timeout message and preserved cause.
     */
    @ParameterizedTest(name = "Timeout {0} maps to FigmaNetworkException")
    @MethodSource("timeoutExceptionCases")
    fun `should map timeout exceptions to FigmaNetworkException`(timeoutException: Throwable) {
        val mockEngine = MockEngine {
            throw timeoutException
        }

        val client = FigmaRestClient(HttpClient(mockEngine), defaultToken = "valid-token")
        val ex = assertFailsWith<FigmaApiException.FigmaNetworkException> {
            runBlocking {
                client.fetchNodeJson("timedOutFile", "1:65")
            }
        }

        val message = checkNotNull(ex.message)
        assertTrue(message.contains("Timed out"))
        assertTrue(message.contains("timedOutFile"))
        val cause = assertNotNull(ex.cause)
        assertEquals(timeoutException::class, cause::class)
        assertEquals(timeoutException.message, cause.message)
    }

    /**
     * Verifies that FigmaRestClient.create builds cleanly with the expected default timeout constants.
     */
    @Test
    fun `create configures default timeouts and closes cleanly`() {
        assertEquals(10_000L, FigmaRestClient.DEFAULT_CONNECT_TIMEOUT_MILLIS)
        assertEquals(30_000L, FigmaRestClient.DEFAULT_REQUEST_TIMEOUT_MILLIS)
        assertEquals(30_000L, FigmaRestClient.DEFAULT_SOCKET_TIMEOUT_MILLIS)

        FigmaRestClient.create(token = "token").use { client ->
            assertNotNull(client)
        }
    }

    companion object {
        @JvmStatic
        fun httpErrorStatusCases(): List<Arguments> = listOf(
            Arguments.of(HttpStatusCode.Unauthorized, FigmaApiException.UnauthorizedException::class, "HTTP 401"),
            Arguments.of(HttpStatusCode.Forbidden, FigmaApiException.ForbiddenException::class, "HTTP 403"),
            Arguments.of(HttpStatusCode.NotFound, FigmaApiException.NotFoundException::class, "HTTP 404"),
            Arguments.of(HttpStatusCode.InternalServerError, FigmaApiException.FigmaNetworkException::class, "500")
        )

        @JvmStatic
        fun authorizationErrorCases(): List<Arguments> = listOf(
            Arguments.of(403, """{"status":403,"err":"Token expired"}""", FigmaApiException.TokenExpiredException::class),
            Arguments.of(401, """{"status":401,"err":"Token expired"}""", FigmaApiException.TokenExpiredException::class),
            Arguments.of(403, """{"status":403,"err":"Invalid token"}""", FigmaApiException.UnauthorizedException::class),
            Arguments.of(401, """{"status":401,"err":"Unauthorized"}""", FigmaApiException.UnauthorizedException::class),
            Arguments.of(403, """{"status":403,"err":"Forbidden"}""", FigmaApiException.ForbiddenException::class),
            Arguments.of(403, "not json", FigmaApiException.ForbiddenException::class),
            Arguments.of(403, "", FigmaApiException.ForbiddenException::class)
        )

        @JvmStatic
        fun connectionErrorCases(): List<Arguments> = listOf(
            Arguments.of(ConnectException(), "ConnectException"),
            Arguments.of(ConnectException("Connection refused"), "Connection refused"),
            Arguments.of(RuntimeException(null, ConnectException("Network is unreachable")), "Network is unreachable")
        )

        @JvmStatic
        fun timeoutExceptionCases(): List<Throwable> = listOf(
            HttpRequestTimeoutException("https://api.figma.com/v1/files/timedOutFile/nodes", 30_000L),
            ConnectTimeoutException("Connection timed out"),
            SocketTimeoutException("Read timed out"),
            HttpTimeoutException("Request timed out")
        )
    }
}
