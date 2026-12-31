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
    val isOverlay: Boolean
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
 *
 * @property scroll How the container scrolls its content, e.g. a scrollable list. `null` when it does not scroll.
 * @property role What the container is for, set by the source adapter. `null` when the adapter knows no
 * role, which is always the case for design layers. The diff engine reads this field instead of source names.
 * @property margin Space outside the container's painted area, e.g. the `8.dp` in
 * `Modifier.padding(8.dp).border(...)`, where the padding comes before the first background, border or clip.
 * [padding] holds only the space inside that area. The margin is never negative and, unlike CSS margins,
 * never collapses with a neighbour's margin. Design layers have no margin. The diff engine
 * only subtracts it from the space a filling container gets, and does not compare it on its own.
 * @property hasUnreadModifier `true` when the container's modifier chain holds a call the source adapter
 * could not read, which may draw on the container, e.g. a project modifier such as
 * `Modifier.artworkLayer(R.drawable.bike, ...)` that paints an image with `drawBehind`. Design layers
 * never set it.
 * @property isModal `true` for a dialog or bottom sheet that covers the screen until it is closed, unlike a menu or a
 * tooltip. Design layers never set it, because the source does not say which layer is a dialog.
 */
@Serializable
@SerialName("container")
data class ContainerNode(
    val direction: IrValue<LayoutDirection>,
    val spacing: IrValue<Spacing> = IrValue.Known(Spacing.Uniform(0f)),
    val padding: IrValue<PaddingValues> = IrValue.Known(PaddingValues()),
    val alignment: Alignment = Alignment(),
    val children: List<LayoutNode> = emptyList(),
    val spacingLocations: List<SourceLocation> = emptyList(),
    val paddingLocations: Map<PaddingEdge, List<SourceLocation>> = emptyMap(),
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false,
    override val isOverlay: Boolean = false,
    val flow: FlowLayout? = null,
    val grid: GridLayout? = null,
    val scroll: ScrollBehavior? = null,
    val role: ContainerRole? = null,
    val margin: IrValue<PaddingValues> = IrValue.Absent,
    val hasUnreadModifier: Boolean = false,
    val isModal: Boolean = false
) : LayoutNode {

    /** `true` when the container scrolls its content. */
    val isScrollable: Boolean
        get() = scroll != null

    /**
     * `true` for a lazy list or grid with dynamic item templates, unlike a regular scrollable `Column` or `Row`
     * whose fixed spacers represent spacing or padding.
     */
    val isLazyContainer: Boolean
        get() = role == ContainerRole.LAZY_LIST || role == ContainerRole.LAZY_GRID

    /** Padding that scrolls with the content, see [ScrollBehavior.contentInsets]. Absent when the container does not scroll. */
    val scrollContentInsets: IrValue<PaddingValues>
        get() = scroll?.contentInsets ?: IrValue.Absent
}

/**
 * How a container scrolls its content.
 *
 * @property contentInsets Padding inside the scrolling area, e.g. `contentPadding = PaddingValues(16.dp)` on a
 * `LazyColumn`. Absent means that none is set.
 * @property insetsLocation Where [contentInsets] is written, e.g. the line of the `contentPadding` argument.
 * `null` when it is not written in the container's own file.
 */
@Serializable
data class ScrollBehavior(
    val contentInsets: IrValue<PaddingValues> = IrValue.Absent,
    val insetsLocation: SourceLocation? = null
)

/**
 * Source-neutral purpose of a [ContainerNode] (ADR-05).
 *
 * A source adapter sets the role when it knows what kind of component built the container, so the
 * diff engine does not need to know source component names. For example, the Compose adapter gives
 * `Card { ... }` the role [SURFACE] and `Row { ... }` the role [LAYOUT].
 */
@Serializable
enum class ContainerRole {
    /** A plain layout container that only places its children, such as a column, row, box or flow. */
    LAYOUT,

    /** A lazy list that builds its items on demand, such as a vertical or horizontal lazy list. */
    LAZY_LIST,

    /** A lazy grid or staggered grid that builds its items on demand. */
    LAZY_GRID,

    /** A surface or card that draws a background, shape or elevation around its content. */
    SURFACE,

    /** An icon button without its own container colour, whose only visible part is the icon. */
    ICON_BUTTON,

    /** A floating action button, which a design often draws as a frame around one icon. */
    FLOATING_ACTION_BUTTON,

    /** A top app bar whose direct children fill the navigation, title and action slots. */
    TOP_APP_BAR,

    /** A screen scaffold that places the top bar, content and bottom bar. */
    SCAFFOLD,

    /** A horizontal tab bar that draws its own indicator and bottom divider. */
    TAB_ROW,

    /** A text button without a painted container surface by default. */
    TEXT_BUTTON,

    /**
     * The input box of a text field. A field that can be filled or empty is a [ChoiceNode] between two
     * containers with this role, where the filled one comes first.
     */
    TEXT_FIELD
}

/**
 * A flow wraps its children into rows or columns when they run out of room.
 *
 * @property maxItemsPerLine The declared limit per line. Absent means no limit was declared.
 * @property maxLines The declared line limit. An explicit limit that cannot be read is unknown.
 */
@Serializable
data class FlowLayout(
    val lineSpacing: IrValue<Spacing> = IrValue.Absent,
    val lineArrangement: IrValue<PrimaryAlignment> = IrValue.Known(PrimaryAlignment.START),
    val maxItemsPerLine: IrValue<Int> = IrValue.Absent,
    val maxLines: IrValue<Int> = IrValue.Absent
)

/**
 * Grid layout metadata for lazy grids (columns on vertical grids, rows on horizontal grids).
 *
 * @property spanCount Fixed number of columns or rows, or [IrValue.Unknown] for adaptive/dynamic grids.
 * @property crossAxisSpacing Spacing between items within each row or column (e.g. `horizontalArrangement`
 *   on `LazyVerticalGrid`).
 * @property spanLocation Source location of the `columns` or `rows` argument in Compose.
 */
@Serializable
data class GridLayout(
    val spanCount: IrValue<Int> = IrValue.Absent,
    val crossAxisSpacing: IrValue<Spacing> = IrValue.Absent,
    val spanLocation: SourceLocation? = null
)

/**
 * Text and typography node (FR-09, FR-13).
 * @property possibleFontWeights Exhaustive weights when a runtime branch determines the value.
 * @property possibleFontSizesSp Exhaustive sizes when a runtime branch determines the style.
 * @property fontFamily Statically resolved typeface family.
 * @property lineHeightSp Nominal line height in scalable units at the design baseline.
*/
@Serializable
@SerialName("text")
data class TextNode(
    val text: String,
    val fontSizeSp: IrValue<Float>,
    val fontWeight: IrValue<Int> = IrValue.Known(400),
    val color: IrValue<ColorValue> = IrValue.Absent,
    val textAlign: IrValue<TextAlign> = IrValue.Unknown(),
    val textSourceKind: TextSourceKind? = null,
    val typographyRole: String? = null,
    val maxLines: IrValue<Int> = IrValue.Absent,
    val overflow: IrValue<TextOverflow> = IrValue.Absent,
    val hardcodedFontSizeDp: Float? = null,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false,
    override val isOverlay: Boolean = false,
    val possibleFontWeights: Set<Int> = emptySet(),
    val possibleFontSizesSp: Set<Float> = emptySet(),
    val fontFamily: IrValue<String> = IrValue.Absent,
    val lineHeightSp: IrValue<Float> = IrValue.Absent
) : LayoutNode

/**
 * Where a text's content comes from: a literal, a string resource or another expression.
 */
@Serializable
enum class TextSourceKind {
    LITERAL,
    RESOURCE_REFERENCE,
    EXPRESSION
}

/**
 * How a text that does not fit is cut off, as in Compose `TextOverflow`.
 */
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
    CONTROL,
    GENERIC
}

/**
 * Leaf node representing non-textual graphical elements such as spacers, icons, dividers, and images.
 *
 * @property isFreeDrawing Whether the source code draws the content itself, e.g. `Canvas { drawCircle(...) }`.
 *   Such a leaf can stand for a whole group of shapes in the design.
 * @property isCompositeControl Whether the leaf represents a multi-section native control (such as a
 *   date or time picker) that designs typically lay out as multiple sibling layers.
 * @property isDragHandle Whether the leaf is the handle that a bottom sheet draws and centres above its content.
 */
@Serializable
@SerialName("leaf")
data class LeafNode(
    val kind: LeafKind = LeafKind.GENERIC,
    val tint: IrValue<ColorValue> = IrValue.Absent,
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false,
    override val isOverlay: Boolean = false,
    val isFreeDrawing: Boolean = false,
    val isCompositeControl: Boolean = false,
    val isDragHandle: Boolean = false
) : LayoutNode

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
    override val isOptional: Boolean = false,
    override val isOverlay: Boolean = false
) : LayoutNode {
    /**
     * True when this choice can legally emit zero UI nodes (either via an explicit empty branch
     * or via [isOptional]).
     */
    val hasEmptyAlternative: Boolean
        get() = isOptional || branches.any { it.nodes.isEmpty() }
}

/**
 * Ordered UI nodes emitted by one alternative. An empty list means that this branch emits no UI.
 */
/**
 * One branch inside a [ChoiceNode].
 *
 * @property nodes Ordered UI nodes emitted when this branch is taken.
 * @property isLoading True when the branch comes from a loading condition (e.g. `if (isLoading)`),
 *   so diffing prefers the content branch when Figma shows populated UI.
 */
@Serializable
data class ChoiceBranch(
    val nodes: List<LayoutNode>,
    val isLoading: Boolean = false
)

/**
 * Repeat node representing repeated UI elements from loops (e.g., for, forEach, repeat, and LazyList items).
 * Contains an ordered list of template nodes for one iteration and a repetition count.
 *
 * @property nodes The template child nodes emitted for a single iteration.
 * @property count The number of repetitions, or unknown when dynamic.
 */
@Serializable
@SerialName("repeat")
data class RepeatNode(
    val nodes: List<LayoutNode>,
    val count: IrValue<Int> = IrValue.Unknown(),
    override val id: String? = null,
    override val name: String? = null,
    override val sourceLocation: SourceLocation? = null,
    override val constraints: SizingConstraints = SizingConstraints(),
    override val style: StyleProperties = StyleProperties(),
    override val isOptional: Boolean = false,
    override val isOverlay: Boolean = false
) : LayoutNode

/**
 * Returns a copy of this [LayoutNode] marked as optional (`isOptional = true`).
 */
fun LayoutNode.markOptional(): LayoutNode = when (this) {
    is ContainerNode -> copy(isOptional = true)
    is LeafNode -> copy(isOptional = true)
    is TextNode -> copy(isOptional = true)
    is ChoiceNode -> copy(isOptional = true)
    is RepeatNode -> copy(isOptional = true)
}

/**
 * Returns a copy of this [LayoutNode] marked as an optional overlay (`isOptional = true, isOverlay = true`
 * for concrete visual nodes, and `isOptional = true` for control-flow wrappers).
 */
fun LayoutNode.markOptionalOverlay(): LayoutNode = when (this) {
    is ContainerNode -> copy(isOptional = true, isOverlay = true)
    is LeafNode -> copy(isOptional = true, isOverlay = true)
    is TextNode -> copy(isOptional = true, isOverlay = true)
    is ChoiceNode -> copy(isOptional = true)
    is RepeatNode -> copy(isOptional = true)
}

/**
 * `true` for a `Spacer`, which takes up space but draws nothing.
 */
val LayoutNode.isSpacer: Boolean
    get() = this is LeafNode && kind == LeafKind.SPACER

/**
 * `true` when the node takes a share of its parent's free space, e.g. `Modifier.weight(1f)`. A weight that could
 * not be read does not count.
 */
val LayoutNode.hasPositiveWeight: Boolean
    get() {
        val weight = constraints.weight.knownValue()?.value?.knownValue() ?: return false
        return weight.isFinite() && weight > 0f
    }

/**
 * `true` when the container floats above its siblings or scrolls. Such a container is never just a wrapper, so it
 * is not folded away.
 */
val ContainerNode.isOverlayOrScrollable: Boolean
    get() = isOverlay || isScrollable
