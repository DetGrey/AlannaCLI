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
     * @param jsonString Raw JSON string from Figma Cloud API or cached file.
     * @return Deserialized [FigmaNodesResponse] instance.
     */
    fun parseNodesResponse(jsonString: String): FigmaNodesResponse {
        return json.decodeFromString(FigmaNodesResponse.serializer(), jsonString)
    }

    /**
     * Deserializes a single standalone Figma node JSON object into a polymorphically typed [FigmaNode].
     *
     * @param jsonString Raw JSON string representing an individual node object.
     * @return Deserialized [FigmaNode] (e.g., [FigmaFrameNode], [FigmaTextNode], etc.).
     */
    fun parseNode(jsonString: String): FigmaNode {
        return json.decodeFromString(FigmaNodeSerializer, jsonString)
    }

    /**
     * Extracts the target root [FigmaNode] document from a `/nodes` API response for the given [nodeId].
     *
     * Supports both colon-separated API notation (e.g., "1:65") and hyphen-separated URL notation (e.g., "1-65").
     * If [nodeId] is null and the response contains exactly one node, that node is automatically extracted.
     *
     * @param jsonString Raw JSON string of the `/nodes` response.
     * @param nodeId The target node identifier (e.g., "1:65" or "1-65"), or null if single node is expected.
     * @return The unwrapped root [FigmaNode] of the requested component.
     * @throws IllegalArgumentException If [nodeId] is not present or if multiple nodes exist and [nodeId] is null.
     */
    fun extractDocument(jsonString: String, nodeId: String? = null): FigmaNode {
        val response = parseNodesResponse(jsonString)

        if (nodeId == null) {
            if (response.nodes.size == 1) {
                return response.nodes.values.first().document
            }
            val availableKeys = response.nodes.keys.joinToString(", ")
            throw IllegalArgumentException(
                "Multiple nodes found in Figma response, please specify a node ID. Available node IDs: [$availableKeys]"
            )
        }

        val normalizedId = FigmaTargetParser.normalizeNodeId(nodeId)
        val directMatch = response.nodes[nodeId] ?: response.nodes[normalizedId]

        if (directMatch != null) {
            return directMatch.document
        }

        val availableKeys = response.nodes.keys.joinToString(", ")
        throw IllegalArgumentException(
            "Node ID '$nodeId' (normalized: '$normalizedId') was not found in Figma response. Available node IDs: [$availableKeys]"
        )
    }
}
