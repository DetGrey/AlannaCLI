package alanna.cli.update

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Reads the version published to Homebrew and Scoop by the shared package update PR.
 */
internal object PackageManifest {
    private val manifestUri = URI.create("https://raw.githubusercontent.com/DetGrey/AlannaCLI/main/bucket/alanna.json")
    private val client by lazy {
        HttpClient.newHttpClient()
    }

    /**
     * Reads the current package version, or returns null when the manifest is unavailable.
     *
     * @param timeout Maximum time to wait for the full response.
     */
    fun fetchVersion(timeout: Duration): String? {
        val request = HttpRequest.newBuilder(manifestUri).timeout(timeout).GET().build()
        val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        return try {
            // Bound the entire read, including the body, even if the server responds slowly.
            val result = response.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
            if (result.statusCode() != 200) return null
            parseVersion(result.body())
        } catch (_: TimeoutException) {
            null
        } catch (_: ExecutionException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            response.cancel(true)
        }
    }

    /**
     * Extracts the version string from a Scoop app manifest.
     *
     * @param json The response body from the public package repository.
     */
    fun parseVersion(json: String): String? {
        val manifest = try {
            Json.parseToJsonElement(json) as? JsonObject ?: return null
        } catch (_: SerializationException) {
            return null
        }
        val version = manifest["version"] as? JsonPrimitive ?: return null
        return if (version.isString) version.content else null
    }
}
