package alanna.core.ir

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Common root interface for the normalized heterogeneous AST (Parr, 2010 - Pattern 10).
 * Every node in the IR implements this interface, providing uniform access to
 * identification, metadata, source location, dimensional constraints, styling, and optionality.
 */
@Serializable
sealed interface LayoutNode {
    val id: String?
    val name: String?
    val sourceLocation: SourceLocation?
    val constraints: SizingConstraints
    val style: StyleProperties
    val isOptional: Boolean
}

/**
 * Precise source code reference used for clickable IDE hyperlinks (FR-10, NFR-03).
 */
@Serializable
data class SourceLocation(
    val file: String,
    val line: Int,
    val column: Int
)

/**
 * Container node corresponding to Column, Row, or Box in Jetpack Compose and AutoLayout in Figma.
 */
@Serializable
@SerialName("container")
data class ContainerNode(
    val direction: LayoutDirection,
    val spacing: Spacing = Spacing.Uniform(0f),
    val padding: PaddingValues = PaddingValues(),
    val alignment: Alignment = Alignment(),
    val children: List<LayoutNode> = emptyList(),
    val spacingLocations: List<SourceLocation> = emptyList(),
    val paddingLocations: Map<String, List<SourceLocation>> = emptyMap(),
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false,
    val flow: FlowLayout? = null
) : LayoutNode

/**
 * A flow wraps its children into rows or columns when they run out of room.
 */
@Serializable
data class FlowLayout(
    val lineSpacing: Spacing? = null,
    val lineArrangement: PrimaryAlignment? = PrimaryAlignment.START,
    val maxItemsPerLine: FlowLimit? = null,
    val maxLines: FlowLimit? = null
)

/**
 * The outer field is absent when no limit was set. A null value means we could not read the limit.
 */
@Serializable
data class FlowLimit(val value: Int?)

/**
 * Text and typography node (FR-09).
 */
@Serializable
@SerialName("text")
data class TextNode(
    val text: String,
    // Use null for unknown size or weight. If old JSON leaves out weight, read it as 400.
    val fontSizeSp: Float?,
    val fontWeight: Int? = 400,
    val color: ColorValue? = null,
    val textAlign: TextAlign = TextAlign.START,
    // Keep track of where the preview came from and which text settings were written in the code.
    val textSourceKind: TextSourceKind? = null,
    val typographyRole: String? = null,
    val maxLines: Int? = null,
    val overflow: TextOverflow? = null,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(
        horizontal = SizingRule.HUG,
        vertical = SizingRule.HUG
    ),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false
) : LayoutNode

@Serializable
enum class TextSourceKind {
    LITERAL,
    RESOURCE_REFERENCE,
    EXPRESSION
}

@Serializable
enum class TextOverflow {
    Clip,
    Ellipsis,
    StartEllipsis,
    MiddleEllipsis,
    Visible
}

/**
 * Distinct semantic kinds for leaf nodes in the IR hierarchy.
 */
@Serializable
enum class LeafKind {
    SPACER,
    ICON,
    DIVIDER,
    IMAGE,
    GENERIC
}

/**
 * Leaf node representing non-textual graphical elements such as spacers, icons, dividers, and images.
 */
@Serializable
@SerialName("leaf")
data class LeafNode(
    val kind: LeafKind = LeafKind.GENERIC,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false
) : LayoutNode {
    val isIcon: Boolean get() = kind == LeafKind.ICON
    val isDivider: Boolean get() = kind == LeafKind.DIVIDER
    val isSpacer: Boolean get() = kind == LeafKind.SPACER
    val isImage: Boolean get() = kind == LeafKind.IMAGE
}

/**
 * Choice node representing conditional branching in layout trees (e.g., if-else and when expressions in Compose).
 * Contains an ordered list of alternatives.
 */
@Serializable
@SerialName("choice")
data class ChoiceNode(
    val branches: List<ChoiceBranch>,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false
) : LayoutNode

/**
 * Ordered UI nodes emitted by one alternative. An empty list means that this branch emits no UI.
 */
@Serializable
data class ChoiceBranch(val nodes: List<LayoutNode>)
