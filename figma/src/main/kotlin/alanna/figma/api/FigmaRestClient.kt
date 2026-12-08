package alanna.figma.api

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
import java.io.Closeable
import java.net.http.HttpTimeoutException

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
     * @throws FigmaApiException.UnauthorizedException On HTTP 401.
     * @throws FigmaApiException.ForbiddenException On HTTP 403.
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
            throw FigmaApiException.FigmaNetworkException(
                message = "Failed to connect to Figma Cloud API for file '$fileKey': ${e.message}",
                cause = e
            )
        }

        return when (response.status) {
            HttpStatusCode.OK -> response.bodyAsText()

            HttpStatusCode.Unauthorized -> throw FigmaApiException.UnauthorizedException(
                fileKey = fileKey,
                nodeId = normalizedNodeId
            )

            HttpStatusCode.Forbidden -> throw FigmaApiException.ForbiddenException(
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
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Long = 10_000L
        const val DEFAULT_REQUEST_TIMEOUT_MILLIS: Long = 30_000L
        const val DEFAULT_SOCKET_TIMEOUT_MILLIS: Long = 30_000L

        /**
         * Creates a production-ready [FigmaRestClient] using the lightweight Java HttpClient engine
         * with explicit connection, request, and socket timeouts.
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
