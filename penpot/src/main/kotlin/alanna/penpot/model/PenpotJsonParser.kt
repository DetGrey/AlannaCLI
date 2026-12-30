package alanna.penpot.model

import alanna.penpot.model.PenpotJsonParser.ROOT_FRAME_UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Parses exported Penpot JSON payloads (single-screen `objects` exports and full `_file.json`
 * exports) and reconstructs a visual-order [PenpotNode] tree.
 */
object PenpotJsonParser {

    /** Synthetic root frame UUID that Penpot assigns as `parentId` of top-level boards. */
    const val ROOT_FRAME_UUID: String = "00000000-0000-0000-0000-000000000000"

    private val JSON = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses [json] and builds the [PenpotNode] tree for [boardId] (or the first top-level board
     * when [boardId] is `null`).
     *
     * @param json Raw Penpot JSON document text.
     * @param pageId Optional page UUID used when [json] is a full `_file.json` export.
     * @param boardId Optional root board UUID override.
     * @return Reconstructed root [PenpotNode].
     * @throws IllegalArgumentException When the payload is unreadable or no root board can be found.
     */
    fun extractDocument(
        json: String,
        pageId: String? = null,
        boardId: String? = null
    ): PenpotNode {
        val page = parsePagePayload(json, pageId)
        val rootShape = resolveRootShape(page.objects, boardId)
        return buildNodeTree(rootShape, page.objects, emptySet())
    }

    /**
     * Decodes [json] into a [PenpotPagePayload], supporting both single-screen `objects` payloads
     * and full `_file.json` payloads containing `data.pagesIndex`.
     */
    fun parsePagePayload(json: String, pageId: String? = null): PenpotPagePayload {
        val root = try {
            JSON.parseToJsonElement(json) as? JsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Penpot JSON payload: ${e.message}", e)
        } ?: throw IllegalArgumentException("Penpot JSON root must be an object.")

        if ("objects" in root) {
            return JSON.decodeFromJsonElement<PenpotPagePayload>(root)
        }

        val data = root["data"] as? JsonObject
            ?: throw IllegalArgumentException("Penpot JSON payload contains neither 'objects' nor 'data.pagesIndex'.")
        val pagesIndex = data["pagesIndex"] as? JsonObject
            ?: throw IllegalArgumentException("Penpot file JSON is missing 'data.pagesIndex'.")

        val selectedPage = selectPageObject(pagesIndex, pageId)
        return JSON.decodeFromJsonElement<PenpotPagePayload>(selectedPage)
    }

    private fun selectPageObject(pagesIndex: JsonObject, pageId: String?): JsonObject {
        if (pageId != null) {
            return pagesIndex[pageId] as? JsonObject
                ?: throw IllegalArgumentException("Penpot page '$pageId' was not found in 'data.pagesIndex'.")
        }
        val firstEntry = pagesIndex.values.firstOrNull() as? JsonObject
            ?: throw IllegalArgumentException("Penpot 'data.pagesIndex' contains no pages.")
        return firstEntry
    }

    /**
     * Selects the root board from [objects]: uses [boardId] when supplied, otherwise picks the first
     * top-level shape whose `parentId` is [ROOT_FRAME_UUID] (preferring `frame` shapes).
     */
    private fun resolveRootShape(objects: Map<String, PenpotShape>, boardId: String?): PenpotShape {
        if (objects.isEmpty()) {
            throw IllegalArgumentException("Penpot JSON 'objects' map is empty.")
        }
        if (boardId != null) {
            return objects[boardId]
                ?: throw IllegalArgumentException("Penpot board '$boardId' was not found in 'objects'.")
        }

        val topLevel = objects.values.filter { shape ->
            shape.id != ROOT_FRAME_UUID &&
                (shape.parentId == ROOT_FRAME_UUID || shape.parentId !in objects)
        }
        return topLevel.firstOrNull { it.shapeType == PenpotShapeType.FRAME }
            ?: topLevel.firstOrNull()
            ?: objects.values.firstOrNull { it.id != ROOT_FRAME_UUID }
            ?: throw IllegalArgumentException("Could not determine a root board in Penpot 'objects'.")
    }

    /**
     * Recursively reconstructs [PenpotNode] children from [objects], guarding against cyclic IDs
     * and reversing Penpot's z-order `shapes` list for Flex `row`/`column` containers.
     */
    private fun buildNodeTree(
        shape: PenpotShape,
        objects: Map<String, PenpotShape>,
        visited: Set<String>
    ): PenpotNode {
        val nextVisited = if (shape.id.isNotBlank()) visited + shape.id else visited
        val orderedIds = orderChildIds(shape)
        val children = orderedIds.mapNotNull { childId ->
            if (childId in nextVisited) return@mapNotNull null
            val childShape = objects[childId] ?: return@mapNotNull null
            buildNodeTree(childShape, objects, nextVisited)
        }
        return PenpotNode(shape = shape, children = children)
    }

    private fun orderChildIds(shape: PenpotShape): List<String> {
        val isFlex = shape.layoutType == PenpotLayoutType.FLEX
        val reverseForVisualOrder = isFlex && shape.flexDir?.needsVisualReversal == true
        return if (reverseForVisualOrder) shape.shapes.asReversed() else shape.shapes
    }
}
