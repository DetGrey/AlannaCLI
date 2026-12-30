package alanna.figma.api

import alanna.design.net.SystemTrustManager
import alanna.figma.target.FigmaTargetParser
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Closeable
import java.net.http.HttpTimeoutException
import java.security.cert.CertPathBuilderException

/**
 * Lightweight, non-blocking HTTPS REST client for Figma Cloud API (FR-03).
 *
 * Communicates with the official endpoint `GET https://api.figma.com/v1/files/{fileKey}/nodes?ids={nodeId}`
 * and translates HTTP status codes into strict, actionable [FigmaApiException] types.
 *
 * @property httpClient The underlying Ktor [HttpClient] engine.
 * @property defaultToken Optional default token override (defaults to the `FIGMA_TOKEN` environment variable).
 * @property environmentToken Reads the `FIGMA_TOKEN` environment variable. Tests replace it so the
 * result does not depend on the machine the tests run on.
 */
class FigmaRestClient(
    private val httpClient: HttpClient,
    private val defaultToken: String? = null,
    private val environmentToken: () -> String? = { System.getenv("FIGMA_TOKEN") }
) : Closeable {

    /**
     * Fetches raw JSON payload for the requested Figma node.
     *
     * @param fileKey The Figma file identifier (e.g., "j0bVfnsIkEZZR8Oy1gM0rw").
     * @param nodeId The target node identifier (e.g., "1:65" or "1-65").
     * @param token Optional per-call token override. If null, falls back to [defaultToken] or `FIGMA_TOKEN`.
     * @return The raw JSON response string returned by Figma Cloud API.
     * @throws FigmaApiException.MissingTokenException If no token is provided or resolved from environment.
     * @throws FigmaApiException.TokenExpiredException On HTTP 401 or 403 when Figma reports "Token expired".
     * @throws FigmaApiException.UnauthorizedException On HTTP 401, or HTTP 403 with "Invalid token".
     * @throws FigmaApiException.ForbiddenException On any other HTTP 403.
     * @throws FigmaApiException.NotFoundException On HTTP 404.
     * @throws FigmaApiException.RateLimitExceededException On HTTP 429.
     * @throws FigmaApiException.FigmaNetworkException On network timeouts, connection drops, or unhandled 5xx codes.
     */
    suspend fun fetchNodeJson(
        fileKey: String,
        nodeId: String,
        token: String? = null
    ): String {
        val resolvedToken = token
            ?: defaultToken
            ?: environmentToken()

        if (resolvedToken.isNullOrBlank()) {
            throw FigmaApiException.MissingTokenException()
        }

        val trimmedToken = resolvedToken.trim()
        val isOAuthBearer = trimmedToken.startsWith("Bearer ", ignoreCase = true)
        val rawToken = if (isOAuthBearer) trimmedToken.substring(7).trim() else trimmedToken
        val normalizedNodeId = FigmaTargetParser.normalizeNodeId(nodeId)
        val url = "https://api.figma.com/v1/files/$fileKey/nodes?ids=$normalizedNodeId"

        val response = try {
            httpClient.get(url) {
                if (isOAuthBearer) {
                    header("Authorization", "Bearer $rawToken")
                } else {
                    header("X-Figma-Token", rawToken)
                }
            }
        } catch (e: FigmaApiException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            throw timeoutNetworkException(fileKey, e)
        } catch (e: ConnectTimeoutException) {
            throw timeoutNetworkException(fileKey, e)
        } catch (e: SocketTimeoutException) {
            throw timeoutNetworkException(fileKey, e)
        } catch (e: HttpTimeoutException) {
            throw timeoutNetworkException(fileKey, e)
        } catch (e: Exception) {
            throw connectionNetworkException(fileKey, e)
        }

        return when (response.status) {
            HttpStatusCode.OK -> response.bodyAsText()

            HttpStatusCode.Unauthorized,
            HttpStatusCode.Forbidden -> throw authorizationException(
                status = response.status,
                figmaError = parseFigmaError(response.bodyAsText()),
                fileKey = fileKey,
                nodeId = normalizedNodeId
            )

            HttpStatusCode.NotFound -> throw FigmaApiException.NotFoundException(
                fileKey = fileKey,
                nodeId = normalizedNodeId
            )

            HttpStatusCode.TooManyRequests -> {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull()
                throw FigmaApiException.RateLimitExceededException(
                    fileKey = fileKey,
                    retryAfterSeconds = retryAfter
                )
            }

            else -> throw FigmaApiException.FigmaNetworkException(
                message = "Figma API returned unexpected HTTP status ${response.status.value} (${response.status.description}): ${response.bodyAsText()}"
            )
        }
    }

    /**
     * Picks the exception for a 401 or 403 response from the `err` text in Figma's response body.
     *
     * Figma answers an expired token with `{"status":403,"err":"Token expired"}` and a wrong token
     * with `{"status":403,"err":"Invalid token"}`. Any other 403 means the token has no access to the file.
     *
     * @param status The HTTP status, 401 or 403.
     * @param figmaError The `err` text from the response body, or null if there was none.
     * @return The exception that names the actual problem.
     */
    private fun authorizationException(
        status: HttpStatusCode,
        figmaError: String?,
        fileKey: String,
        nodeId: String
    ): FigmaApiException {
        val error = figmaError?.lowercase().orEmpty()
        return when {
            "expired" in error -> FigmaApiException.TokenExpiredException(fileKey = fileKey, nodeId = nodeId)
            status == HttpStatusCode.Unauthorized || "invalid token" in error ->
                FigmaApiException.UnauthorizedException(fileKey = fileKey, nodeId = nodeId)
            else -> FigmaApiException.ForbiddenException(fileKey = fileKey, nodeId = nodeId)
        }
    }

    /**
     * Parses the `err` field of a Figma error body such as `{"status":403,"err":"Token expired"}`.
     *
     * @return The `err` text, or null when the body is not JSON or has no `err` string.
     */
    private fun parseFigmaError(body: String): String? = try {
        ((Json.parseToJsonElement(body) as? JsonObject)?.get("err") as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
    } catch (_: Exception) {
        null
    }

    /**
     * Builds the error for a request that failed before Figma answered, e.g. a blocked or refused connection.
     *
     * The message uses the first non-blank message in the cause chain, or the exception type when
     * there is none (a sandbox without network gives a `ConnectException` with no message).
     * A certificate error (PKIX) gets a hint about antivirus and proxy software.
     */
    private fun connectionNetworkException(
        fileKey: String,
        cause: Throwable
    ): FigmaApiException.FigmaNetworkException {
        val hint = if (isCertificatePathError(cause)) PKIX_HINT else LOCAL_FILE_HINT
        return FigmaApiException.FigmaNetworkException(
            message = "Failed to connect to Figma Cloud API for file '$fileKey': ${describeCause(cause)}. $hint",
            cause = cause
        )
    }

    private fun timeoutNetworkException(
        fileKey: String,
        cause: Throwable
    ): FigmaApiException.FigmaNetworkException = FigmaApiException.FigmaNetworkException(
        message = "Timed out waiting for Figma Cloud API for file '$fileKey'. Retry or use cached designs if available.",
        cause = cause
    )

    /**
     * Closes the underlying Ktor [HttpClient] engine.
     */
    override fun close() {
        httpClient.close()
    }

    companion object {
        private const val LOCAL_FILE_HINT =
            "Check the network connection, or pass a local Figma JSON file instead of the URL."

        private const val PKIX_HINT =
            "The certificate chain was not trusted. Antivirus or proxy software that scans HTTPS can cause this. " +
                "Pass a local Figma JSON file instead of the URL, or let Java use the system certificates, " +
                "e.g. ALANNA_OPTS=-Djavax.net.ssl.trustStoreType=Windows-ROOT on Windows."

        /**
         * Describes [error] with the first non-blank message in its cause chain,
         * or with the simple name of its type when no exception in the chain has a message.
         *
         * Example: a `ConnectException` with no message gives `"ConnectException"`.
         *
         * @param error The exception to describe.
         * @return A short, non-blank description.
         */
        internal fun describeCause(error: Throwable): String {
            val message = generateSequence(error) { it.cause }
                .take(MAX_CAUSE_DEPTH)
                .firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) }
            return message ?: (error::class.simpleName ?: error::class.java.name)
        }

        /**
         * Returns true when the cause chain holds a certificate path error, which is what Java reports
         * when no trusted root certificate signs the server's certificate ("PKIX path building failed").
         */
        internal fun isCertificatePathError(error: Throwable): Boolean =
            generateSequence(error) { it.cause }
                .take(MAX_CAUSE_DEPTH)
                .any { it is CertPathBuilderException || it.message?.contains("PKIX path building failed") == true }

        private const val MAX_CAUSE_DEPTH = 20

        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Long = 10_000L
        const val DEFAULT_REQUEST_TIMEOUT_MILLIS: Long = 30_000L
        const val DEFAULT_SOCKET_TIMEOUT_MILLIS: Long = 30_000L

        /**
         * Creates a production-ready [FigmaRestClient] using the lightweight Java HttpClient engine
         * with explicit connection, request, and socket timeouts.
         *
         * Server certificates are trusted when Java's default store or the operating system's store
         * trusts them (see [SystemTrustManager]), so HTTPS-scanning antivirus and proxies work.
         *
         * @param token Optional default Figma API token override.
         * @param connectTimeoutMillis Maximum time to wait for a TCP/TLS connection in milliseconds.
         * @param requestTimeoutMillis Maximum total time for a Figma HTTP request in milliseconds.
         * @param socketTimeoutMillis Maximum inactivity time between bytes on an open socket in milliseconds.
         * @return Configured [FigmaRestClient] instance.
         */
        fun create(
            token: String? = null,
            connectTimeoutMillis: Long = DEFAULT_CONNECT_TIMEOUT_MILLIS,
            requestTimeoutMillis: Long = DEFAULT_REQUEST_TIMEOUT_MILLIS,
            socketTimeoutMillis: Long = DEFAULT_SOCKET_TIMEOUT_MILLIS
        ): FigmaRestClient {
            val client = HttpClient(Java) {
                expectSuccess = false
                engine {
                    // Ktor runs this block when it builds the Java client on the first request,
                    // so cache hits never load the certificate stores.
                    config {
                        SystemTrustManager.sslContextOrNull()?.let { sslContext(it) }
                    }
                }
                install(HttpTimeout) {
                    this.connectTimeoutMillis = connectTimeoutMillis
                    this.requestTimeoutMillis = requestTimeoutMillis
                    this.socketTimeoutMillis = socketTimeoutMillis
                }
            }
            return FigmaRestClient(client, token)
        }
    }
}
