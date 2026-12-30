package alanna.penpot.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Parses exported Penpot JSON payloads (single-screen `objects` exports and full `_file.json`
 * exports) and reconstructs a visual-order [PenpotNode] tree.
 */
object PenpotJsonParser {

    /** Synthetic root frame UUID that Penpot assigns as `parentId` of top-level boards. */
    const val ROOT_FRAME_UUID: String = "00000000-0000-0000-0000-000000000000"

    private const val MAX_LISTED_BOARDS: Int = 10

    private val JSON = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses [json] and builds the [PenpotNode] tree for [boardId] (or the sole top-level board
     * when [boardId] is `null`).
     *
     * @param json Raw Penpot JSON document text.
     * @param pageId Optional page UUID used when [json] is a full `_file.json` export.
     * @param boardId Optional root board UUID override; required when the page contains multiple boards.
     * @return Reconstructed root [PenpotNode].
     * @throws IllegalArgumentException When the payload is unreadable, no root board can be found,
     *   or multiple top-level boards exist without an explicit [boardId].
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
        val selectedPage = resolveRawPageObject(json, pageId)
        return JSON.decodeFromJsonElement<PenpotPagePayload>(selectedPage)
    }

    /**
     * Extracts a compact single-screen JSON payload (`{ "id", "name", "objects": { ... } }`)
     * containing only the target root board and its descendants from a full Penpot file response.
     *
     * Used by remote ingestion caching and `alanna fetch` so cached/saved files stay small and
     * match the standard local `penpot-export/<screen>.json` format.
     *
     * @param json Full Penpot file JSON (or page JSON).
     * @param pageId Optional page UUID to select from `data.pagesIndex`.
     * @param boardId Optional board UUID to select as root.
     * @return Compact JSON string containing the selected board subtree.
     * @throws IllegalArgumentException When the page or board cannot be found.
     */
    fun extractSubtreeJson(json: String, pageId: String? = null, boardId: String? = null): String {
        val rawPage = resolveRawPageObject(json, pageId)
        val rawObjects = rawPage["objects"] as? JsonObject
            ?: throw IllegalArgumentException("Penpot page JSON is missing 'objects'.")
        val page = JSON.decodeFromJsonElement<PenpotPagePayload>(rawPage)
        val rootShape = resolveRootShape(page.objects, boardId)
        val subtreeIds = collectSubtreeIds(rootShape, page.objects)
        val filteredObjects = buildJsonObject {
            for (id in subtreeIds) {
                rawObjects[id]?.let { put(id, it) }
            }
        }
        val compact = buildJsonObject {
            page.id?.let { put("id", JsonPrimitive(it)) }
            page.name?.let { put("name", JsonPrimitive(it)) }
            put("objects", filteredObjects)
        }
        return compact.toString()
    }

    private fun resolveRawPageObject(json: String, pageId: String?): JsonObject {
        val root = try {
            JSON.parseToJsonElement(json) as? JsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Penpot JSON payload: ${e.message}", e)
        } ?: throw IllegalArgumentException("Penpot JSON root must be an object.")

        if ("objects" in root) {
            return root
        }

        val data = root["data"] as? JsonObject
            ?: throw IllegalArgumentException("Penpot JSON payload contains neither 'objects' nor 'data.pagesIndex'.")
        val pagesIndex = data["pagesIndex"] as? JsonObject
            ?: throw IllegalArgumentException("Penpot file JSON is missing 'data.pagesIndex'.")

        return selectPageObject(pagesIndex, pageId)
    }

    private fun collectSubtreeIds(root: PenpotShape, objects: Map<String, PenpotShape>): Set<String> {
        val visited = linkedSetOf<String>()
        val stack = ArrayDeque<PenpotShape>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current.id.isBlank() || !visited.add(current.id)) continue
            for (childId in current.shapes) {
                objects[childId]?.let { stack.add(it) }
            }
        }
        return visited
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
     * Selects the root board from [objects]: uses [boardId] when supplied, selects the sole
     * top-level `frame` when unambiguous, and fails fast with the available board list when
     * multiple top-level boards exist without an explicit [boardId].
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
        val topLevelFrames = topLevel.filter { it.shapeType == PenpotShapeType.FRAME }
        if (topLevelFrames.size > 1) {
            throw IllegalArgumentException(
                "Penpot page contains ${topLevelFrames.size} top-level boards, so a target board is required. " +
                    "Select a board in Penpot (URL with board-id) or pass --node-id <board-id>. " +
                    "Available boards: ${formatAvailableBoards(topLevelFrames)}."
            )
        }
        return topLevelFrames.singleOrNull()
            ?: topLevel.firstOrNull()
            ?: objects.values.firstOrNull { it.id != ROOT_FRAME_UUID }
            ?: throw IllegalArgumentException("Could not determine a root board in Penpot 'objects'.")
    }

    private fun formatAvailableBoards(boards: List<PenpotShape>): String {
        val listed = boards.take(MAX_LISTED_BOARDS).joinToString(", ") { board ->
            val label = board.name.ifBlank { "<unnamed>" }
            "'$label' (${board.id})"
        }
        val remaining = boards.size - MAX_LISTED_BOARDS
        return if (remaining > 0) "$listed, ... and $remaining more" else listed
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
