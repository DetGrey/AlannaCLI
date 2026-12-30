package alanna.cli

import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import alanna.figma.target.FigmaTargetParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Resolves raw CLI design target inputs (URL, file path, or file key) into a typed [DesignTarget],
 * auto-detecting Figma vs. Penpot when `--provider` is omitted.
 */
object DesignTargetResolver {

    /**
     * Parses a raw URL target for [explicitProvider], or auto-detects the provider from the URL
     * host and query parameters.
     *
     * @param url Raw browser URL passed via `--url`.
     * @param explicitProvider Optional `--provider` override.
     * @return Resolved [DesignTarget].
     * @throws IllegalArgumentException When the URL is invalid or belongs to an unimplemented provider.
     */
    fun parseUrl(url: String, explicitProvider: DesignProviderId? = null): DesignTarget {
        val provider = explicitProvider ?: detectProviderFromUrl(url) ?: DesignProviderId.FIGMA
        return when (provider) {
            DesignProviderId.FIGMA -> FigmaTargetParser.parseUrl(url)
            DesignProviderId.PENPOT -> throw IllegalArgumentException(
                "Penpot URL detected, but Penpot design extraction is not enabled yet."
            )
        }
    }

    /**
     * Parses a raw CLI target (URL, local JSON path, or Figma file key) using [explicitProvider]
     * or deterministic provider auto-detection.
     *
     * @param rawTarget Raw target value from positional argument or `--file`.
     * @param nodeId Optional node/frame identifier (used for Figma file keys or multi-node files).
     * @param explicitProvider Optional `--provider` override.
     * @return Resolved [DesignTarget].
     * @throws IllegalArgumentException When the target is invalid or belongs to an unimplemented provider.
     */
    fun parse(
        rawTarget: String,
        nodeId: String? = null,
        explicitProvider: DesignProviderId? = null
    ): DesignTarget {
        val trimmed = rawTarget.trim()
        val provider = explicitProvider ?: detectProvider(trimmed) ?: DesignProviderId.FIGMA
        return when (provider) {
            DesignProviderId.FIGMA -> FigmaTargetParser.parse(trimmed, nodeId)
            DesignProviderId.PENPOT -> throw IllegalArgumentException(
                "Penpot design detected for '$trimmed', but Penpot design extraction is not enabled yet."
            )
        }
    }

    /**
     * Detects the design provider for [rawTarget] from URL shape or local JSON root keys.
     *
     * @param rawTarget Trimmed CLI target string.
     * @return Detected [DesignProviderId], or `null` when the target cannot be classified unambiguously.
     */
    fun detectProvider(rawTarget: String): DesignProviderId? {
        if (rawTarget.startsWith("http://", ignoreCase = true) ||
            rawTarget.startsWith("https://", ignoreCase = true)
        ) {
            return detectProviderFromUrl(rawTarget)
        }
        val path = runCatching { Path.of(rawTarget) }.getOrNull() ?: return null
        if (Files.isRegularFile(path)) {
            return detectProviderFromJsonFile(path)
        }
        return null
    }

    /**
     * Detects the provider from a browser URL.
     *
     * - Hosts ending in `figma.com` resolve to [DesignProviderId.FIGMA].
     * - URLs carrying Penpot workspace query parameters (`file-id` together with `page-id` or `board-id`)
     *   resolve to [DesignProviderId.PENPOT], supporting both `design.penpot.app` and self-hosted instances.
     *
     * @param rawUrl HTTP(S) URL string.
     * @return Detected [DesignProviderId], or `null` when unrecognized.
     */
    fun detectProviderFromUrl(rawUrl: String): DesignProviderId? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)
        if (host != null && (host == "figma.com" || host.endsWith(".figma.com"))) {
            return DesignProviderId.FIGMA
        }
        val queryKeys = parseQueryKeys(uri.rawQuery)
        if ("file-id" in queryKeys && ("page-id" in queryKeys || "board-id" in queryKeys)) {
            return DesignProviderId.PENPOT
        }
        return null
    }

    /**
     * Detects the provider from top-level keys of a local JSON file on disk.
     *
     * - Top-level `objects` (single-screen export) or `features` + `teamId` (full file export)
     *   identifies [DesignProviderId.PENPOT].
     * - Top-level `nodes` or `document` identifies [DesignProviderId.FIGMA].
     *
     * @param path Existing local JSON file.
     * @return Detected [DesignProviderId], or `null` if the file cannot be read or classified.
     */
    fun detectProviderFromJsonFile(path: Path): DesignProviderId? {
        val json = try {
            Files.readString(path, StandardCharsets.UTF_8)
        } catch (_: IOException) {
            return null
        }
        return detectProviderFromJson(json)
    }

    /**
     * Detects the provider from top-level keys of a JSON document string.
     *
     * @param json Raw JSON document text.
     * @return Detected [DesignProviderId], or `null` when the root is not a recognizable JSON object.
     */
    fun detectProviderFromJson(json: String): DesignProviderId? {
        val root = runCatching { JSON.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        return when {
            "objects" in root -> DesignProviderId.PENPOT
            "features" in root && "teamId" in root -> DesignProviderId.PENPOT
            "nodes" in root || "document" in root -> DesignProviderId.FIGMA
            else -> null
        }
    }

    private fun parseQueryKeys(rawQuery: String?): Set<String> {
        if (rawQuery.isNullOrBlank()) return emptySet()
        return rawQuery.split('&')
            .mapNotNull { part -> part.substringBefore('=').trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() } }
            .toSet()
    }

    private val JSON = Json { ignoreUnknownKeys = true }
}
