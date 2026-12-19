package alanna.compose.parser

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.map

/**
 * Structured values extracted from a Jetpack Compose modifier chain (`Modifier.*`).
 */
data class ModifierValues(
    val padding: PaddingValues = PaddingValues(),
    val horizontalSizing: IrValue<SizingRule>? = null,
    val verticalSizing: IrValue<SizingRule>? = null,
    val background: IrValue<BackgroundStyle>? = null,
    val cornerRadius: IrValue<CornerRadius>? = null,
    val border: IrValue<BorderStroke>? = null,
    val elevationDp: IrValue<Float>? = null,
    val weight: LayoutWeight? = null,
    val aspectRatio: IrValue<Float>? = null,
    val offset: IrValue<LayoutOffset>? = null,
    val hasSelfAlignment: Boolean = false,
    val unreadableChain: IrValue.Unknown? = null,
    val hasHorizontalScroll: Boolean = false,
    val minimumInteractiveSizeDp: IrValue<Float> = IrValue.Absent,
    val clipsContent: Boolean = false,
    val minHeight: IrValue<DimensionValue> = IrValue.Absent,
    val maxHeight: IrValue<DimensionValue> = IrValue.Absent,
    val margin: PaddingValues = PaddingValues(),
    val minWidth: IrValue<DimensionValue> = IrValue.Absent,
    val maxWidth: IrValue<DimensionValue> = IrValue.Absent,
    val widthLocation: SourceLocation? = null,
    val heightLocation: SourceLocation? = null,
    val paddingLocations: Map<PaddingEdge, List<SourceLocation>> = emptyMap()
) {
    val hasPadding: Boolean
        get() = !padding.isZero

    /** `true` when padding comes before the first background, border or clip, e.g. `padding(8.dp).border(...)`. */
    val hasMargin: Boolean
        get() = !margin.isZero

    /**
     * `true` when at least one padding edge has concrete padding (a non-zero literal or resolved/token
     * value), excluding modifiers that only carry unresolved runtime padding such as `innerPadding`.
     */
    val hasConcretePadding: Boolean
        get() = padding.topDp != 0f ||
            padding.startDp != 0f ||
            padding.bottomDp != 0f ||
            padding.endDp != 0f ||
            padding.contributions.values.flatten().any { it is IrValue.Known }

    val isEmpty: Boolean
        get() = padding.isZero && margin.isZero &&
            horizontalSizing == null && verticalSizing == null &&
            background == null && cornerRadius == null && border == null &&
            elevationDp == null && weight == null && aspectRatio == null &&
            offset == null && !hasSelfAlignment && !hasHorizontalScroll && minimumInteractiveSizeDp == IrValue.Absent && !clipsContent &&
            minHeight == IrValue.Absent && maxHeight == IrValue.Absent &&
            minWidth == IrValue.Absent && maxWidth == IrValue.Absent

    /**
     * Applies these modifier values to an existing [LayoutNode], merging with or overriding its defaults.
     */
    fun applyTo(node: LayoutNode, keepWeight: Boolean = true): LayoutNode {
        if (isEmpty && (keepWeight || node.constraints.weight == IrValue.Absent)) return node

        // A padding wrapper can carry the weight for its inner node.
        val mergedConstraints = SizingConstraints(
            horizontal = horizontalSizing ?: node.constraints.horizontal,
            vertical = verticalSizing ?: node.constraints.vertical,
            weight = if (keepWeight) weight?.let { IrValue.Known(it) } ?: node.constraints.weight else IrValue.Absent,
            aspectRatio = aspectRatio ?: node.constraints.aspectRatio,
            offset = offset ?: node.constraints.offset,
            hasSelfAlignment = hasSelfAlignment || node.constraints.hasSelfAlignment,
            minimumInteractiveSizeDp = if (minimumInteractiveSizeDp == IrValue.Absent) node.constraints.minimumInteractiveSizeDp
                else minimumInteractiveSizeDp,
            // `Modifier.heightIn(min = 56.dp)` on a `Button` replaces the button's own 40dp minimum.
            minHeight = if (minHeight == IrValue.Absent) node.constraints.minHeight else minHeight,
            maxHeight = if (maxHeight == IrValue.Absent) node.constraints.maxHeight else maxHeight,
            minWidth = if (minWidth == IrValue.Absent) node.constraints.minWidth else minWidth,
            maxWidth = if (maxWidth == IrValue.Absent) node.constraints.maxWidth else maxWidth,
            // Keep the line of the modifier that sets each axis, so a finding points at `.height(40.dp)`.
            widthLocation = if (horizontalSizing != null) widthLocation else node.constraints.widthLocation,
            heightLocation = if (verticalSizing != null) heightLocation else node.constraints.heightLocation
        )
        val mergedStyle = node.style.copy(
            background = when {
                background == null -> node.style.background
                node.style.background == IrValue.Absent -> background
                else -> IrValue.Unknown("Multiple background paints")
            },
            cornerRadius = cornerRadius ?: node.style.cornerRadius,
            border = border ?: node.style.border,
            elevationDp = elevationDp ?: node.style.elevationDp,
            clipsContent = clipsContent || node.style.clipsContent
        )

        return when (node) {
            is ContainerNode -> {
                val mergedPadding = when (val existing = node.padding) {
                    IrValue.Absent -> if (padding.isZero) unreadableChain ?: existing else IrValue.Known(padding)
                    is IrValue.Unknown -> if (padding.isZero) existing else IrValue.Known(
                        padding + PaddingValues(contributions = PaddingEdge.entries.associateWith { listOf(existing) })
                    )
                    is IrValue.Known -> existing.map { known ->
                        if (padding.isZero && unreadableChain != null) {
                            known + PaddingValues(contributions = PaddingEdge.entries.associateWith { listOf(unreadableChain) })
                        } else known + padding
                    }
                }
                node.copy(
                    padding = mergedPadding,
                    paddingLocations = (node.paddingLocations.keys + paddingLocations.keys).associateWith { edge ->
                        node.paddingLocations[edge].orEmpty() + paddingLocations[edge].orEmpty()
                    },
                    margin = if (margin.isZero) node.margin else IrValue.Known(
                        (node.margin.knownValue() ?: PaddingValues()) + margin
                    ),
                    isScrollable = node.isScrollable || hasHorizontalScroll,
                    constraints = mergedConstraints,
                    style = mergedStyle,
                    // A modifier that cannot be read may draw on the container, e.g. an image behind it.
                    hasUnreadModifier = node.hasUnreadModifier || unreadableChain != null
                )
            }
            is LeafNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is TextNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is ChoiceNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is RepeatNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
        }
    }
}
