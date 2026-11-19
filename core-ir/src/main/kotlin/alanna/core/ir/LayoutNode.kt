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
) {
    /**
     * Formats the source location as an IDE-clickable compiler diagnostic prefix (FR-10).
     * Example: `app/src/Screen.kt:15:4: `
     */
    fun toCompilerPrefix(): String = "$file:$line:$column: "

    /**
     * Formats the source location in bracketed link format for inspection dumps.
     * Example: `[app/src/Screen.kt:15:4]`
     */
    fun toBracketedString(): String = "[$file:$line:$column]"

    override fun toString(): String = "$file:$line:$column"
}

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
    override val isOptional: Boolean = false
) : LayoutNode

/**
 * Text and typography node (FR-09).
 */
@Serializable
@SerialName("text")
data class TextNode(
    val text: String,
    val fontSizeSp: Float,
    val fontWeight: Int = 400,
    val color: ColorValue? = null,
    val textAlign: TextAlign = TextAlign.START,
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
 * Contains a list of alternative branches (subtrees).
 */
@Serializable
@SerialName("choice")
data class ChoiceNode(
    val branches: List<LayoutNode>,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false
) : LayoutNode
