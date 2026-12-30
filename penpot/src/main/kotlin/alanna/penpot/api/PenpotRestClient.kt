package alanna.penpot.api

import alanna.design.net.SystemTrustManager
import alanna.penpot.target.PenpotTargetParser
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.Closeable
import java.net.http.HttpTimeoutException

/**
 * Lightweight HTTPS client for Penpot's RPC API (`POST /api/rpc/command/get-file`),
 * mirroring `FigmaRestClient` and sharing [SystemTrustManager] from `:design-common`.
 *
 * @property httpClient Underlying Ktor [HttpClient] engine.
 * @property defaultToken Optional default token override (falls back to `PENPOT_ACCESS_TOKEN`).
 * @property environmentToken Reads `PENPOT_ACCESS_TOKEN` from the environment. Replaced in tests.
 */
class PenpotRestClient(
    private val httpClient: HttpClient,
    private val defaultToken: String? = null,
    private val environmentToken: () -> String? = { System.getenv(ENV_TOKEN_VAR) }
) : Closeable {

    /**
     * Fetches the full Penpot file JSON for [fileId] from [host] using `POST /api/rpc/command/get-file`.
     *
     * @param host Penpot base URL without trailing slash (e.g. `"https://design.penpot.app"`).
     * @param fileId Penpot file UUID.
     * @param token Optional per-call token override.
     * @return Raw JSON response string returned by Penpot.
     * @throws PenpotApiException On missing token, HTTP error statuses, or network/timeout failures.
     */
    suspend fun fetchFileJson(
        host: String = PenpotTargetParser.DEFAULT_HOST,
        fileId: String,
        token: String? = null
    ): String {
        val rawToken = resolveToken(token)
        val endpoint = "${host.trimEnd('/')}$GET_FILE_ENDPOINT"
        val bodyJson = buildJsonObject { put("id", JsonPrimitive(fileId)) }.toString()
        val response = executePost(endpoint, rawToken, bodyJson, fileId)
        return handleResponse(response, fileId)
    }

    private fun resolveToken(perCallToken: String?): String {
        val resolved = perCallToken ?: defaultToken ?: environmentToken()
        if (resolved.isNullOrBlank()) {
            throw PenpotApiException.MissingTokenException()
        }
        val trimmed = resolved.trim()
        return if (trimmed.startsWith("Token ", ignoreCase = true)) {
            trimmed.substring(TOKEN_PREFIX_LENGTH).trim()
        } else {
            trimmed
        }
    }

    private suspend fun executePost(
        endpoint: String,
        rawToken: String,
        bodyJson: String,
        fileId: String
    ): HttpResponse = try {
        httpClient.post(endpoint) {
            header(HttpHeaders.Authorization, "Token $rawToken")
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
            contentType(ContentType.Application.Json)
            setBody(bodyJson)
        }
    } catch (e: PenpotApiException) {
        throw e
    } catch (e: HttpRequestTimeoutException) {
        throw timeoutException(fileId, e)
    } catch (e: ConnectTimeoutException) {
        throw timeoutException(fileId, e)
    } catch (e: SocketTimeoutException) {
        throw timeoutException(fileId, e)
    } catch (e: HttpTimeoutException) {
        throw timeoutException(fileId, e)
    } catch (e: Exception) {
        throw PenpotApiException.PenpotNetworkException(
            message = "Network error while querying Penpot file '$fileId': ${e.message}",
            cause = e
        )
    }

    private suspend fun handleResponse(response: HttpResponse, fileId: String): String = when (response.status) {
        HttpStatusCode.OK -> response.bodyAsText()
        HttpStatusCode.Unauthorized -> throw PenpotApiException.UnauthorizedException(fileId = fileId)
        HttpStatusCode.Forbidden -> throw PenpotApiException.ForbiddenException(fileId = fileId)
        HttpStatusCode.NotFound -> throw PenpotApiException.NotFoundException(fileId = fileId)
        HttpStatusCode.TooManyRequests -> throw PenpotApiException.RateLimitExceededException(fileId = fileId)
        else -> throw PenpotApiException.PenpotNetworkException(
            message = "Penpot API returned unexpected HTTP status ${response.status.value} " +
                "(${response.status.description}): ${response.bodyAsText()}"
        )
    }

    private fun timeoutException(fileId: String, cause: Throwable): PenpotApiException.PenpotNetworkException =
        PenpotApiException.PenpotNetworkException(
            message = "Request to Penpot API timed out while fetching file '$fileId'.",
            cause = cause
        )

    override fun close() {
        httpClient.close()
    }

    companion object {
        /** Environment variable holding the Penpot personal access token. */
        const val ENV_TOKEN_VAR: String = "PENPOT_ACCESS_TOKEN"

        private const val GET_FILE_ENDPOINT: String = "/api/rpc/command/get-file"
        private const val TOKEN_PREFIX_LENGTH: Int = 6
        private const val REQUEST_TIMEOUT_MS: Long = 30_000L
        private const val CONNECT_TIMEOUT_MS: Long = 10_000L

        /**
         * Creates a default [PenpotRestClient] backed by Ktor's Java HTTP client and [SystemTrustManager].
         */
        fun create(defaultToken: String? = null): PenpotRestClient {
            val client = HttpClient(Java) {
                engine {
                    config {
                        SystemTrustManager.sslContextOrNull()?.let { sslContext(it) }
                    }
                }
                install(HttpTimeout) {
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = REQUEST_TIMEOUT_MS
                }
            }
            return PenpotRestClient(httpClient = client, defaultToken = defaultToken)
        }
    }
}
