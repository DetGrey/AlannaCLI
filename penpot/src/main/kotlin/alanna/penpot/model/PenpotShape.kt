package alanna.penpot.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Raw flat shape entry deserialized from a Penpot page `objects` map.
 *
 * Captures geometry, Flex/Grid layout properties, styling, rich-text content, and child references
 * (`shapes`). Grid track lists and `appliedTokens` are preserved for future Phase 3/4 support.
 */
@Serializable
data class PenpotShape(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val hidden: Boolean = false,
    val x: Float? = null,
    val y: Float? = null,
    val width: Float? = null,
    val height: Float? = null,
    val opacity: Float = 1f,
    val selrect: PenpotRect? = null,
    val parentId: String? = null,
    val frameId: String? = null,
    val shapes: List<String> = emptyList(),
    val showContent: Boolean? = null,
    val fills: List<PenpotFill> = emptyList(),
    val strokes: List<PenpotStroke> = emptyList(),
    val shadow: List<PenpotShadow> = emptyList(),
    val r1: Float? = null,
    val r2: Float? = null,
    val r3: Float? = null,
    val r4: Float? = null,
    val layout: String? = null,
    val layoutFlexDir: String? = null,
    val layoutWrapType: String? = null,
    val layoutPadding: PenpotPadding? = null,
    val layoutGap: PenpotGap? = null,
    val layoutAlignItems: String? = null,
    val layoutJustifyContent: String? = null,
    val layoutItemHSizing: String? = null,
    val layoutItemVSizing: String? = null,
    val layoutItemMargin: PenpotMargin? = null,
    val layoutItemAbsolute: Boolean = false,
    val layoutItemMinW: Float? = null,
    val layoutItemMaxW: Float? = null,
    val layoutItemMinH: Float? = null,
    val layoutItemMaxH: Float? = null,
    val layoutGridDir: String? = null,
    val layoutGridRows: List<JsonElement> = emptyList(),
    val layoutGridColumns: List<JsonElement> = emptyList(),
    val appliedTokens: Map<String, String> = emptyMap(),
    val growType: String? = null,
    val content: JsonElement? = null
) {
    /** Strongly-typed shape category derived from [type]. */
    val shapeType: PenpotShapeType get() = PenpotShapeType.fromRaw(type)

    /** Strongly-typed layout mode derived from [layout]. */
    val layoutType: PenpotLayoutType? get() = PenpotLayoutType.fromRawOrNull(layout)

    /** Strongly-typed Flex direction derived from [layoutFlexDir]. */
    val flexDir: PenpotFlexDir? get() = PenpotFlexDir.fromRawOrNull(layoutFlexDir)

    /** Strongly-typed CSS Grid flow direction derived from [layoutGridDir]. */
    val gridDir: PenpotGridDir? get() = PenpotGridDir.fromRawOrNull(layoutGridDir)

    /** Strongly-typed wrap behavior derived from [layoutWrapType]. */
    val wrapType: PenpotLayoutWrap? get() = PenpotLayoutWrap.fromRawOrNull(layoutWrapType)

    /** Strongly-typed horizontal item sizing rule. */
    val itemHSizing: PenpotItemSizing? get() = PenpotItemSizing.fromRawOrNull(layoutItemHSizing)

    /** Strongly-typed vertical item sizing rule. */
    val itemVSizing: PenpotItemSizing? get() = PenpotItemSizing.fromRawOrNull(layoutItemVSizing)

    /** Strongly-typed Flex main-axis alignment. */
    val justifyContent: PenpotJustifyContent? get() = PenpotJustifyContent.fromRawOrNull(layoutJustifyContent)

    /** Strongly-typed Flex cross-axis alignment. */
    val alignItems: PenpotAlignItems? get() = PenpotAlignItems.fromRawOrNull(layoutAlignItems)

    /** Strongly-typed text growth mode derived from [growType]. */
    val textGrowType: PenpotGrowType? get() = PenpotGrowType.fromRawOrNull(growType)

    /** `true` when this shape is visible on the canvas. */
    val isVisible: Boolean get() = !hidden
}

/**
 * Single-page or single-screen Penpot JSON export holding a flat [objects] map.
 */
@Serializable
data class PenpotPagePayload(
    val id: String? = null,
    val name: String? = null,
    val objects: Map<String, PenpotShape> = emptyMap()
)

/**
 * Reconstructed hierarchical Penpot AST node built from a flat [PenpotPagePayload.objects] map.
 *
 * Children in [children] are already ordered in visual order (reversed from Penpot's z-order `shapes`
 * list for Flex `row` and `column` containers).
 *
 * @property shape Underlying Penpot shape metadata.
 * @property children Ordered child nodes.
 */
data class PenpotNode(
    val shape: PenpotShape,
    val children: List<PenpotNode> = emptyList()
) {
    /** Unique UUID of this node. */
    val id: String get() = shape.id

    /** Layer name of this node. */
    val name: String get() = shape.name

    /** `true` when this node is visible on the canvas. */
    val isVisible: Boolean get() = shape.isVisible
}
