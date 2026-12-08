package alanna.figma.model

import kotlinx.serialization.Serializable

/**
 * Top-level response wrapper from Figma REST API endpoint `GET /v1/files/{fileKey}/nodes?ids={nodeId}`.
 *
 * @property name File name as recorded in Figma.
 * @property lastModified ISO-8601 timestamp of last modification.
 * @property thumbnailUrl URL of the document thumbnail image.
 * @property version Document version string.
 * @property err Error message if the API returned an error string.
 * @property nodes Map of requested node IDs to their deserialized node results, or `null` when Figma
 * reports a deleted or non-existent node ID inside an otherwise valid file.
 */
@Serializable
data class FigmaNodesResponse(
    val name: String? = null,
    val lastModified: String? = null,
    val thumbnailUrl: String? = null,
    val version: String? = null,
    val err: String? = null,
    val nodes: Map<String, FigmaNodeResult?> = emptyMap()
)

/**
 * Container holding the document root node for an individual node query in [FigmaNodesResponse].
 *
 * @property document The root [FigmaNode] AST representing the target screen or component.
 */
@Serializable
data class FigmaNodeResult(
    val document: FigmaNode
)
