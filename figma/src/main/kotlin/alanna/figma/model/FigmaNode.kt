package alanna.figma.model

import alanna.core.ir.transform.isSystemUiOverlayName
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Common root interface for heterogeneous Figma AST nodes (Parr, 2010 - Pattern 10).
 * Handled polymorphically via [FigmaNodeSerializer] based on the JSON "type" discriminator.
 */
@Serializable(with = FigmaNodeSerializer::class)
sealed interface FigmaNode {
    val id: String
    val name: String
    val type: String
    val visible: Boolean

    /** Opacity of the whole layer, from `0` (nothing is drawn) to `1`. Figma omits it when it is `1`. */
    val opacity: Float

    /**
     * Whether the layer can be seen. A designer may hide a layer by setting its opacity to `0` instead of turning it
     * off. It is then not drawn, but it still takes space in an Auto Layout frame.
     *
     * A status bar with opacity `0` still counts as shown, because it marks where the system draws its own bar.
     * It is left out later, see `pruneSystemUiNodes`.
     */
    val isShown: Boolean
        get() = visible && (opacity > 0f || isSystemUiOverlayName(name))
}

/**
 * Common interface for Figma AST nodes declaring sizing constraints and bounding box.
 */
sealed interface FigmaSizedNode : FigmaNode {
    val layoutSizingHorizontal: FigmaLayoutSizing?
    val layoutSizingVertical: FigmaLayoutSizing?
    val layoutAlign: FigmaLayoutAlign?
    val layoutGrow: Float?
    val layoutPositioning: FigmaLayoutPositioning?
    val absoluteBoundingBox: FigmaBoundingBox?
    /** Rotation relative to the parent in radians, or `null` when the layer is not rotated. */
    val rotation: Float?
}

/**
 * Common interface for Figma AST nodes declaring visual styling (fills, strokes, corner radii).
 */
sealed interface FigmaStyledNode : FigmaNode {
    val fills: List<FigmaPaint>?
    val strokes: List<FigmaPaint>?
    val strokeWeight: Float?
    // Per-side stroke widths, or `null` when all sides use [strokeWeight].
    val individualStrokeWeights: FigmaStrokeWeights?
    val cornerRadius: Float?
    val rectangleCornerRadii: List<Float?>
}

/**
 * Common interface for Figma container nodes declaring AutoLayout and nested children.
 */
sealed interface FigmaAutoLayoutNode : FigmaSizedNode, FigmaStyledNode {
    val children: List<FigmaNode>
    val layoutMode: FigmaLayoutMode?
    val itemSpacing: Float?
    val paddingLeft: Float?
    val paddingRight: Float?
    val paddingTop: Float?
    val paddingBottom: Float?
    // `true` when the frame's strokes take space inside it, in addition to its padding.
    val strokesIncludedInLayout: Boolean
    val primaryAxisAlignItems: FigmaPrimaryAxisAlign?
    val counterAxisAlignItems: FigmaCounterAxisAlign?
    val layoutWrap: FigmaLayoutWrap?

    /**
     * Gap between wrapped lines when [layoutWrap] is [FigmaLayoutWrap.WRAP]. Figma omits it when it is 0.
     */
    val counterAxisSpacing: Float?

    /**
     * Whether this container explicitly activates Figma AutoLayout ([FigmaLayoutMode.VERTICAL] or [FigmaLayoutMode.HORIZONTAL]).
     */
    val hasAutoLayout: Boolean
        get() = layoutMode == FigmaLayoutMode.VERTICAL || layoutMode == FigmaLayoutMode.HORIZONTAL
}

/**
 * Container node representing Figma FRAME, GROUP, COMPONENT, COMPONENT_SET, and SLOT elements.
 * A SLOT is the frame in a component instance that holds the content a designer inserts, e.g. the tabs in a tab row.
 * Contains AutoLayout configuration, dimensional sizing rules, styling, and nested children.
 */
@Serializable
data class FigmaFrameNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "FRAME",
    override val visible: Boolean = true,
    override val opacity: Float = 1f,
    override val children: List<FigmaNode> = emptyList(),

    // AutoLayout parameters
    override val layoutMode: FigmaLayoutMode? = null,
    override val itemSpacing: Float? = 0f,
    override val paddingLeft: Float? = 0f,
    override val paddingRight: Float? = 0f,
    override val paddingTop: Float? = 0f,
    override val paddingBottom: Float? = 0f,
    override val strokesIncludedInLayout: Boolean = false,
    override val primaryAxisAlignItems: FigmaPrimaryAxisAlign? = null,
    override val counterAxisAlignItems: FigmaCounterAxisAlign? = null,
    override val layoutWrap: FigmaLayoutWrap? = null,
    override val counterAxisSpacing: Float? = null,

    // Layout Sizing constraints
    override val layoutSizingHorizontal: FigmaLayoutSizing? = null,
    override val layoutSizingVertical: FigmaLayoutSizing? = null,
    override val layoutAlign: FigmaLayoutAlign? = null,
    override val layoutGrow: Float? = null,
    override val layoutPositioning: FigmaLayoutPositioning? = null,

    // Geometry & Visual styling
    override val absoluteBoundingBox: FigmaBoundingBox? = null,
    override val rotation: Float? = null,
    override val fills: List<FigmaPaint>? = null,
    override val strokes: List<FigmaPaint>? = emptyList(),
    override val strokeWeight: Float? = null,
    override val individualStrokeWeights: FigmaStrokeWeights? = null,
    override val cornerRadius: Float? = null,
    override val rectangleCornerRadii: List<Float?> = emptyList(),
    val clipsContent: Boolean = false,
    val effects: List<JsonElement> = emptyList()
) : FigmaAutoLayoutNode

/**
 * Text node representing typographic elements in Figma.
 */
@Serializable
data class FigmaTextNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "TEXT",
    override val visible: Boolean = true,
    override val opacity: Float = 1f,
    val characters: String = "",
    val style: FigmaTextStyle? = null,
    val characterStyleOverrides: List<Int> = emptyList(),

    // Layout Sizing constraints
    override val layoutSizingHorizontal: FigmaLayoutSizing? = null,
    override val layoutSizingVertical: FigmaLayoutSizing? = null,
    override val layoutAlign: FigmaLayoutAlign? = null,
    override val layoutGrow: Float? = null,
    override val layoutPositioning: FigmaLayoutPositioning? = null,

    // Geometry & Visual styling
    override val absoluteBoundingBox: FigmaBoundingBox? = null,
    override val rotation: Float? = null,
    val fills: List<FigmaPaint>? = null
) : FigmaSizedNode

/**
 * Graphical vector and primitive shape node (VECTOR, RECTANGLE, ELLIPSE, LINE, REGULAR_POLYGON, STAR).
 */
@Serializable
data class FigmaVectorNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "VECTOR",
    override val visible: Boolean = true,
    override val opacity: Float = 1f,

    // Layout Sizing constraints
    override val layoutSizingHorizontal: FigmaLayoutSizing? = null,
    override val layoutSizingVertical: FigmaLayoutSizing? = null,
    override val layoutAlign: FigmaLayoutAlign? = null,
    override val layoutGrow: Float? = null,
    override val layoutPositioning: FigmaLayoutPositioning? = null,

    // Geometry & Visual styling
    override val absoluteBoundingBox: FigmaBoundingBox? = null,
    override val rotation: Float? = null,
    override val fills: List<FigmaPaint>? = null,
    override val strokes: List<FigmaPaint>? = emptyList(),
    override val strokeWeight: Float? = null,
    override val individualStrokeWeights: FigmaStrokeWeights? = null,
    override val cornerRadius: Float? = null,
    override val rectangleCornerRadii: List<Float?> = emptyList(),
    val effects: List<JsonElement> = emptyList(),
    val absoluteRenderBounds: FigmaBoundingBox? = null
) : FigmaSizedNode, FigmaStyledNode

/**
 * Component instance node pointing to a reusable component master via [componentId].
 */
@Serializable
data class FigmaInstanceNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "INSTANCE",
    override val visible: Boolean = true,
    override val opacity: Float = 1f,
    val componentId: String? = null,
    override val children: List<FigmaNode> = emptyList(),
    val overrides: List<FigmaOverride> = emptyList(),

    // AutoLayout parameters
    override val layoutMode: FigmaLayoutMode? = null,
    override val itemSpacing: Float? = 0f,
    override val paddingLeft: Float? = 0f,
    override val paddingRight: Float? = 0f,
    override val paddingTop: Float? = 0f,
    override val paddingBottom: Float? = 0f,
    override val strokesIncludedInLayout: Boolean = false,
    override val primaryAxisAlignItems: FigmaPrimaryAxisAlign? = null,
    override val counterAxisAlignItems: FigmaCounterAxisAlign? = null,
    override val layoutWrap: FigmaLayoutWrap? = null,
    override val counterAxisSpacing: Float? = null,

    // Layout Sizing constraints
    override val layoutSizingHorizontal: FigmaLayoutSizing? = null,
    override val layoutSizingVertical: FigmaLayoutSizing? = null,
    override val layoutAlign: FigmaLayoutAlign? = null,
    override val layoutGrow: Float? = null,
    override val layoutPositioning: FigmaLayoutPositioning? = null,

    // Geometry & Visual styling
    override val absoluteBoundingBox: FigmaBoundingBox? = null,
    override val rotation: Float? = null,
    override val fills: List<FigmaPaint>? = null,
    override val strokes: List<FigmaPaint>? = emptyList(),
    override val strokeWeight: Float? = null,
    override val individualStrokeWeights: FigmaStrokeWeights? = null,
    override val cornerRadius: Float? = null,
    override val rectangleCornerRadii: List<Float?> = emptyList(),
    val clipsContent: Boolean = false,
    val effects: List<JsonElement> = emptyList()
) : FigmaAutoLayoutNode

/**
 * Fallback node for unhandled or future Figma node types (e.g., SECTION, BOOLEAN_OPERATION, SLICE).
 * Guarantees parser resilience against unknown node types in real-world Figma documents.
 */
@Serializable
data class FigmaUnknownNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "UNKNOWN",
    override val visible: Boolean = true,
    override val opacity: Float = 1f,
    val children: List<FigmaNode> = emptyList()
) : FigmaNode

/**
 * Polymorphic serializer for [FigmaNode] that inspects the "type" field of the incoming JSON element.
 */
object FigmaNodeSerializer : JsonContentPolymorphicSerializer<FigmaNode>(FigmaNode::class) {
    /**
     * Chooses the Figma node serializer from its JSON type, with a fallback for unrecognized nodes.
     */
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<FigmaNode> {
        val jsonObject = element.jsonObject
        val type = jsonObject["type"]?.jsonPrimitive?.contentOrNull
        return when (type) {
            "FRAME", "GROUP", "COMPONENT", "COMPONENT_SET", "SLOT", "BOOLEAN_OPERATION" -> FigmaFrameNode.serializer()
            "TEXT" -> FigmaTextNode.serializer()
            "INSTANCE" -> FigmaInstanceNode.serializer()
            "VECTOR", "RECTANGLE", "ELLIPSE", "LINE", "REGULAR_POLYGON", "STAR" -> FigmaVectorNode.serializer()
            else -> FigmaUnknownNode.serializer()
        }
    }
}
