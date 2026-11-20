package alanna.figma.model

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
}

/**
 * Container node representing Figma FRAME, GROUP, COMPONENT, and COMPONENT_SET elements.
 * Contains AutoLayout configuration, dimensional sizing rules, styling, and nested children.
 */
@Serializable
data class FigmaFrameNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "FRAME",
    override val visible: Boolean = true,
    val children: List<FigmaNode> = emptyList(),

    // AutoLayout parameters
    val layoutMode: String? = null,
    val itemSpacing: Float? = 0f,
    val paddingLeft: Float? = 0f,
    val paddingRight: Float? = 0f,
    val paddingTop: Float? = 0f,
    val paddingBottom: Float? = 0f,
    val primaryAxisAlignItems: String? = null,
    val counterAxisAlignItems: String? = null,
    val layoutWrap: String? = null,

    // Layout Sizing constraints
    val layoutSizingHorizontal: String? = null,
    val layoutSizingVertical: String? = null,
    val layoutAlign: String? = null,
    val layoutGrow: Float? = null,

    // Geometry & Visual styling
    val absoluteBoundingBox: FigmaBoundingBox? = null,
    val fills: List<FigmaPaint>? = null,
    val strokes: List<FigmaPaint>? = emptyList(),
    val strokeWeight: Float? = null,
    val cornerRadius: Float? = null,
    val rectangleCornerRadii: List<Float?> = emptyList(),
    val clipsContent: Boolean = false
) : FigmaNode {
    /**
     * Whether this container explicitly activates Figma AutoLayout (VERTICAL or HORIZONTAL).
     */
    val hasAutoLayout: Boolean
        get() = layoutMode == "VERTICAL" || layoutMode == "HORIZONTAL"
}

/**
 * Text node representing typographic elements in Figma.
 */
@Serializable
data class FigmaTextNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "TEXT",
    override val visible: Boolean = true,
    val characters: String = "",
    val style: FigmaTextStyle? = null,

    // Layout Sizing constraints
    val layoutSizingHorizontal: String? = null,
    val layoutSizingVertical: String? = null,
    val layoutAlign: String? = null,
    val layoutGrow: Float? = null,

    // Geometry & Visual styling
    val absoluteBoundingBox: FigmaBoundingBox? = null,
    val fills: List<FigmaPaint>? = null
) : FigmaNode

/**
 * Graphical vector and primitive shape node (VECTOR, RECTANGLE, ELLIPSE, LINE, REGULAR_POLYGON, STAR).
 */
@Serializable
data class FigmaVectorNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "VECTOR",
    override val visible: Boolean = true,

    // Layout Sizing constraints
    val layoutSizingHorizontal: String? = null,
    val layoutSizingVertical: String? = null,
    val layoutAlign: String? = null,
    val layoutGrow: Float? = null,

    // Geometry & Visual styling
    val absoluteBoundingBox: FigmaBoundingBox? = null,
    val fills: List<FigmaPaint>? = null,
    val strokes: List<FigmaPaint>? = emptyList(),
    val strokeWeight: Float? = null,
    val cornerRadius: Float? = null,
    val rectangleCornerRadii: List<Float?> = emptyList()
) : FigmaNode

/**
 * Component instance node pointing to a reusable component master via [componentId].
 */
@Serializable
data class FigmaInstanceNode(
    override val id: String = "",
    override val name: String = "",
    override val type: String = "INSTANCE",
    override val visible: Boolean = true,
    val componentId: String? = null,
    val children: List<FigmaNode> = emptyList(),
    val overrides: List<FigmaOverride> = emptyList(),

    // AutoLayout parameters
    val layoutMode: String? = null,
    val itemSpacing: Float? = 0f,
    val paddingLeft: Float? = 0f,
    val paddingRight: Float? = 0f,
    val paddingTop: Float? = 0f,
    val paddingBottom: Float? = 0f,
    val primaryAxisAlignItems: String? = null,
    val counterAxisAlignItems: String? = null,
    val layoutWrap: String? = null,

    // Layout Sizing constraints
    val layoutSizingHorizontal: String? = null,
    val layoutSizingVertical: String? = null,
    val layoutAlign: String? = null,
    val layoutGrow: Float? = null,

    // Geometry & Visual styling
    val absoluteBoundingBox: FigmaBoundingBox? = null,
    val fills: List<FigmaPaint>? = null,
    val strokes: List<FigmaPaint>? = emptyList(),
    val strokeWeight: Float? = null,
    val cornerRadius: Float? = null,
    val rectangleCornerRadii: List<Float?> = emptyList()
) : FigmaNode {
    /**
     * Whether this instance explicitly activates Figma AutoLayout.
     */
    val hasAutoLayout: Boolean
        get() = layoutMode == "VERTICAL" || layoutMode == "HORIZONTAL"
}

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
            "FRAME", "GROUP", "COMPONENT", "COMPONENT_SET", "BOOLEAN_OPERATION" -> FigmaFrameNode.serializer()
            "TEXT" -> FigmaTextNode.serializer()
            "INSTANCE" -> FigmaInstanceNode.serializer()
            "VECTOR", "RECTANGLE", "ELLIPSE", "LINE", "REGULAR_POLYGON", "STAR" -> FigmaVectorNode.serializer()
            else -> FigmaUnknownNode.serializer()
        }
    }
}
