package alanna.compose.parser.modifiers

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.map
import alanna.core.ir.orElse

/**
 * Structured values extracted from a Jetpack Compose modifier chain (`Modifier.*`).
 * A value that no modifier sets is [IrValue.Absent].
 *
 * @property unreadableChain Reason the chain could not be fully read, or `null` when every call was read.
 * @property mayDrawPicture `true` when the chain may draw a picture that is not read, e.g. `paint(painter)`, or a
 *   `drawBehind { drawImage(...) }` in one branch of an `if`.
 */
data class ModifierValues(
    val padding: PaddingValues = PaddingValues(),
    val horizontalSizing: IrValue<SizingRule> = IrValue.Absent,
    val verticalSizing: IrValue<SizingRule> = IrValue.Absent,
    val background: IrValue<BackgroundStyle> = IrValue.Absent,
    val cornerRadius: IrValue<CornerRadius> = IrValue.Absent,
    val border: IrValue<BorderStroke> = IrValue.Absent,
    val elevationDp: IrValue<Float> = IrValue.Absent,
    val weight: IrValue<LayoutWeight> = IrValue.Absent,
    val aspectRatio: IrValue<Float> = IrValue.Absent,
    val offset: IrValue<LayoutOffset> = IrValue.Absent,
    val hasSelfAlignment: Boolean = false,
    val selfAlignment: IrValue<CounterAlignment> = IrValue.Absent,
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
    val paddingLocations: Map<PaddingEdge, List<SourceLocation>> = emptyMap(),
    val drawnBackdropImages: List<LeafNode> = emptyList(),
    val mayDrawPicture: Boolean = false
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

    /** `true` when no modifier sets anything the comparison uses. */
    val isEmpty: Boolean
        get() = padding.isZero && margin.isZero && !hasHorizontalScroll &&
            drawnBackdropImages.isEmpty() && !mayDrawPicture &&
            buildConstraints(keepWeight = true) == SizingConstraints() && buildStyle().isUnset

    /**
     * Builds the constraints from the sizes and placement the modifiers set. A field that no modifier sets is absent,
     * so `Modifier.heightIn(min = 56.dp)` on a `Button` replaces the button's own 40dp minimum and keeps the rest.
     *
     * @param keepWeight `false` leaves out the weight, because a padding wrapper around the node carries it.
     */
    private fun buildConstraints(keepWeight: Boolean): SizingConstraints = SizingConstraints(
        horizontal = horizontalSizing,
        vertical = verticalSizing,
        weight = if (keepWeight) weight else IrValue.Absent,
        aspectRatio = aspectRatio,
        offset = offset,
        hasSelfAlignment = hasSelfAlignment,
        selfAlignment = selfAlignment,
        minimumInteractiveSizeDp = minimumInteractiveSizeDp,
        minHeight = minHeight,
        maxHeight = maxHeight,
        minWidth = minWidth,
        maxWidth = maxWidth,
        widthLocation = widthLocation,
        heightLocation = heightLocation
    )

    /** Builds the style from the paint, shape and clipping the modifiers set. Other fields are absent. */
    private fun buildStyle(): StyleProperties = StyleProperties(
        background = background,
        cornerRadius = cornerRadius,
        border = border,
        elevationDp = elevationDp,
        clipsContent = clipsContent
    )

    /**
     * Applies these modifier values to an existing [LayoutNode], merging with or overriding its defaults.
     */
    fun applyTo(node: LayoutNode, keepWeight: Boolean = true): LayoutNode {
        if (isEmpty && (keepWeight || node.constraints.weight == IrValue.Absent)) return node

        // A padding wrapper can carry the weight for its inner node.
        val existingConstraints = if (keepWeight) node.constraints else node.constraints.copy(weight = IrValue.Absent)
        val mergedConstraints = buildConstraints(keepWeight).orElse(existingConstraints)
        val mergedStyle = mergeStyle(node.style)

        return when (node) {
            is ContainerNode -> node.copy(
                padding = mergePadding(node.padding),
                paddingLocations = (node.paddingLocations.keys + paddingLocations.keys).associateWith { edge ->
                    node.paddingLocations[edge].orEmpty() + paddingLocations[edge].orEmpty()
                },
                margin = if (margin.isZero) node.margin else IrValue.Known(
                    (node.margin.knownValue() ?: PaddingValues()) + margin
                ),
                scroll = node.scroll ?: if (hasHorizontalScroll) ScrollBehavior() else null,
                children = if (drawnBackdropImages.isEmpty()) node.children else drawnBackdropImages + node.children,
                constraints = mergedConstraints,
                style = mergedStyle,
                // A modifier that cannot be read may draw on the container, e.g. an image behind it.
                hasUnreadModifier = node.hasUnreadModifier || unreadableChain != null || mayDrawPicture
            )
            is LeafNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is TextNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is ChoiceNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is RepeatNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
        }
    }

    /**
     * Lays the modifiers' style over [existing]. Two backgrounds paint on top of each other, e.g.
     * `Card(Modifier.background(Color.Red))`, which one IR paint cannot describe, so the result is unknown.
     */
    private fun mergeStyle(existing: StyleProperties): StyleProperties = existing.copy(
        background = if (background != IrValue.Absent && existing.background != IrValue.Absent) {
            IrValue.Unknown(MULTIPLE_BACKGROUNDS_REASON)
        } else {
            background.orElse(existing.background)
        },
        cornerRadius = cornerRadius.orElse(existing.cornerRadius),
        border = border.orElse(existing.border),
        elevationDp = elevationDp.orElse(existing.elevationDp),
        clipsContent = clipsContent || existing.clipsContent
    )

    /**
     * Adds the modifiers' padding to a container's [existing] padding. An unread padding on either side
     * stays part of the result, so the edges are not compared as if they were known.
     */
    private fun mergePadding(existing: IrValue<PaddingValues>): IrValue<PaddingValues> = when (existing) {
        IrValue.Absent -> if (padding.isZero) unreadableChain ?: existing else IrValue.Known(padding)
        is IrValue.Unknown -> if (padding.isZero) existing else IrValue.Known(padding + onEveryEdge(existing))
        is IrValue.Known -> existing.map { known ->
            if (padding.isZero && unreadableChain != null) known + onEveryEdge(unreadableChain) else known + padding
        }
    }

    private fun onEveryEdge(value: IrValue.Unknown): PaddingValues =
        PaddingValues(contributions = PaddingEdge.entries.associateWith { listOf(value) })

    internal companion object {
        /** Reason for a background painted by more than one source, e.g. two `background(...)` calls. */
        const val MULTIPLE_BACKGROUNDS_REASON = "Multiple background paints"

        /** Reason for a value that is not the same in every branch of an `if` or `when`. */
        const val CONDITIONAL_REASON = "Value depends on a condition"

        /**
         * Joins the values a chain can have, one for each way its `if` and `when` expressions can run. A value
         * that is the same in all of them is kept, and any other is unknown. For
         * `Modifier.size(50.dp).then(if (active) Modifier.background(Color.Red) else Modifier)` the size is
         * known and the background is unknown.
         *
         * @param variants The possible values. Must not be empty.
         */
        fun merge(variants: List<ModifierValues>): ModifierValues {
            val first = variants.first()
            if (variants.all { it == first }) return first
            val images = variants.common { it.drawnBackdropImages }
            return ModifierValues(
                padding = mergePadding(variants.map { it.padding }),
                horizontalSizing = variants.commonOrUnknown { it.horizontalSizing },
                verticalSizing = variants.commonOrUnknown { it.verticalSizing },
                background = variants.commonOrUnknown { it.background },
                cornerRadius = variants.commonOrUnknown { it.cornerRadius },
                border = variants.commonOrUnknown { it.border },
                elevationDp = variants.commonOrUnknown { it.elevationDp },
                weight = variants.commonOrUnknown { it.weight },
                aspectRatio = variants.commonOrUnknown { it.aspectRatio },
                offset = variants.commonOrUnknown { it.offset },
                hasSelfAlignment = variants.any { it.hasSelfAlignment },
                selfAlignment = variants.commonOrUnknown { it.selfAlignment },
                unreadableChain = variants.firstNotNullOfOrNull { it.unreadableChain },
                hasHorizontalScroll = variants.any { it.hasHorizontalScroll },
                minimumInteractiveSizeDp = variants.commonOrUnknown { it.minimumInteractiveSizeDp },
                clipsContent = variants.any { it.clipsContent },
                minHeight = variants.commonOrUnknown { it.minHeight },
                maxHeight = variants.commonOrUnknown { it.maxHeight },
                margin = mergePadding(variants.map { it.margin }),
                minWidth = variants.commonOrUnknown { it.minWidth },
                maxWidth = variants.commonOrUnknown { it.maxWidth },
                widthLocation = variants.common { it.widthLocation },
                heightLocation = variants.common { it.heightLocation },
                paddingLocations = variants.common { it.paddingLocations }.orEmpty(),
                drawnBackdropImages = images.orEmpty(),
                mayDrawPicture = images == null || variants.any { it.mayDrawPicture }
            )
        }

        /** Returns the value [read] gives for every variant, or `null` when they differ. */
        private fun <T> List<ModifierValues>.common(read: (ModifierValues) -> T): T? = map(read).distinct().singleOrNull()

        private fun <T : Any> List<ModifierValues>.commonOrUnknown(read: (ModifierValues) -> IrValue<T>): IrValue<T> =
            common(read) ?: IrValue.Unknown(CONDITIONAL_REASON)

        /** Keeps each edge that is the same in all [paddings] and makes the others unknown. */
        private fun mergePadding(paddings: List<PaddingValues>): PaddingValues =
            PaddingEdge.entries.fold(PaddingValues()) { merged, edge ->
                val base = paddings.map { it.baseLiteralDp(edge) }.distinct().singleOrNull()
                val terms = paddings.map { it.contributions[edge].orEmpty() }.distinct().singleOrNull()
                if (base == null || terms == null) merged.withContribution(edge, IrValue.Unknown(CONDITIONAL_REASON))
                else terms.fold(merged.withEdge(edge, base)) { padding, term -> padding.withContribution(edge, term) }
            }
    }
}
