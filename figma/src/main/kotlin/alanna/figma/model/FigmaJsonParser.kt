package alanna.figma.model

import alanna.figma.target.FigmaTargetParser
import kotlinx.serialization.json.Json

/**
 * High-performance, fail-safe JSON parser configured specifically for Figma REST API payloads.
 *
 * Configured with `ignoreUnknownKeys = true` and `isLenient = true` to gracefully handle Figma's
 * voluminous payload schemas without throwing exceptions on unmodeled experimental fields.
 */
object FigmaJsonParser {

    /**
     * Reusable, thread-safe [Json] instance configured for Figma REST API parsing.
     */
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * Deserializes a full Figma `/nodes` REST API response into a [FigmaNodesResponse].
     *
     * @param jsonString Raw JSON string from Figma Cloud API or cached file. A leading UTF-8 byte order
     * mark is ignored.
     * @return Deserialized [FigmaNodesResponse] instance.
     */
    fun parseNodesResponse(jsonString: String): FigmaNodesResponse {
        return json.decodeFromString(FigmaNodesResponse.serializer(), stripByteOrderMark(jsonString))
    }

    /**
     * Removes a leading UTF-8 byte order mark (`U+FEFF`). Windows PowerShell 5.1 writes one when a
     * Figma export is saved with `Out-File` or `Set-Content -Encoding utf8`, and the JSON decoder
     * rejects it as an unexpected token.
     *
     * @param jsonString Raw JSON text.
     * @return [jsonString] without the leading byte order mark, or unchanged when there is none.
     */
    private fun stripByteOrderMark(jsonString: String): String = jsonString.removePrefix(BYTE_ORDER_MARK)

    private const val BYTE_ORDER_MARK: String = "\uFEFF"

    /**
     * Resolves the root [FigmaNode] for [nodeId] from a parsed [FigmaNodesResponse], returning `null`
     * when the entry is absent or explicitly `null` (which Figma returns for deleted or mistyped node IDs).
     *
     * @param response Deserialized Figma `/nodes` response.
     * @param nodeId Target node identifier (colon or hyphen notation).
     * @return The matching [FigmaNode] document, or `null` if missing or `null`.
     */
    fun resolveNodeDocumentOrNull(response: FigmaNodesResponse, nodeId: String): FigmaNode? {
        val normalizedId = FigmaTargetParser.normalizeNodeId(nodeId)
        return (response.nodes[nodeId] ?: response.nodes[normalizedId])?.document
    }

    /**
     * Extracts the target root [FigmaNode] document from a `/nodes` API response for the given [nodeId].
     *
     * Supports both colon-separated API notation (e.g., "1:65") and hyphen-separated URL notation (e.g., "1-65").
     * If [nodeId] is null and the response contains exactly one node, that node is automatically extracted.
     * Tilted layers get the size they have before they are turned, see [withUntiltedBounds].
     *
     * @param jsonString Raw JSON string of the `/nodes` response.
     * @param nodeId The target node identifier (e.g., "1:65" or "1-65"), or null if single node is expected.
     * @return The unwrapped root [FigmaNode] of the requested component.
     * @throws IllegalArgumentException If [nodeId] is not present, is `null`, or if multiple nodes exist and [nodeId] is null.
     */
    fun extractDocument(jsonString: String, nodeId: String? = null): FigmaNode {
        val response = parseNodesResponse(jsonString)

        if (nodeId == null) {
            if (response.nodes.size == 1) {
                val entry = response.nodes.entries.first()
                val result = entry.value
                if (result != null) {
                    return result.document.withUntiltedBounds()
                }
                throw IllegalArgumentException("Node ID '${entry.key}' was null in Figma response.")
            }
            val availableKeys = response.nodes.entries
                .mapNotNull { (key, value) -> if (value != null) key else null }
                .joinToString(", ")
            throw IllegalArgumentException(
                "Multiple nodes found in Figma response, please specify a node ID. Available node IDs: [$availableKeys]"
            )
        }

        val normalizedId = FigmaTargetParser.normalizeNodeId(nodeId)
        val document = resolveNodeDocumentOrNull(response, nodeId)
        if (document != null) {
            return document.withUntiltedBounds()
        }

        val availableKeys = response.nodes.entries
            .mapNotNull { (key, value) -> if (value != null) key else null }
            .joinToString(", ")
        throw IllegalArgumentException(
            "Node ID '$nodeId' (normalized: '$normalizedId') was not found in Figma response. Available node IDs: [$availableKeys]"
        )
    }
}
