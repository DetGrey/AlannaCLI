package alanna.diff.rules

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.hasPositiveWeight
import alanna.core.ir.isFullFill
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.RuleIds
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.formatDecimal
import alanna.diff.shared.formatDp
import alanna.diff.shared.isPlainLayout
import alanna.diff.shared.isWithinDesignRounding
import kotlin.math.abs

private const val VECTOR_ICON_BOX_MAX_RATIO: Float = 1.6f
private const val MIN_STANDARD_ICON_BOX_DP: Float = 16f
private const val UNREAD_FILL_REASON: String = "The part of the space that Compose fills could not be read"

/**
 * The two nodes and the axis of one size comparison.
 *
 * @property figma Design node.
 * @property compose Matched Compose node.
 * @property axis Axis being compared.
 * @property context Tolerance, measured design bounds, enclosing parent and the record of values not compared.
 */
private open class AxisPair(
    val figma: LayoutNode,
    val compose: LayoutNode,
    val axis: LayoutAxis,
    val context: ValidationContext
) {
    /** Design size on [axis] as it was read. */
    val figmaSizing: IrValue<SizingRule> = axis.sizingOf(figma)

    /** Compose size on [axis] as it is written. It is absent when the code sets no size. */
    val composeSizing: IrValue<SizingRule> = axis.sizingOf(compose)
}

/**
 * An [AxisPair] where both sizes are known.
 *
 * @property figmaRule Design size.
 * @property composeRule Compose size. A size the code leaves out is read as Compose lays it out.
 */
private class KnownAxisPair(
    pair: AxisPair,
    val figmaRule: SizingRule,
    val composeRule: SizingRule
) : AxisPair(pair.figma, pair.compose, pair.axis, pair.context)

/** Result of a check that settles the size of a pair, so the checks after it are not run. */
private sealed interface SizingOutcome {
    /** Both sizes are drawn the same, although they may be written differently. */
    data object Matches : SizingOutcome

    /**
     * Another check than the plain comparison compared the size.
     *
     * @property finding The difference, or `null` when there was none.
     */
    class Compared(val finding: LayoutDiagnostic?) : SizingOutcome

    /** The size cannot be compared. The check itself records it when the user should know. */
    data object NotCompared : SizingOutcome
}

/** Settles the size of a pair, or returns `null` when it does not apply to the pair. */
private typealias SizingCheck<T> = (T) -> SizingOutcome?

/** Accepts the size when [condition] holds, and otherwise leaves it to the next check. */
private fun <T : AxisPair> matchesWhen(condition: (T) -> Boolean): SizingCheck<T> =
    { pair -> if (condition(pair)) SizingOutcome.Matches else null }

/**
 * Checks on the sizes as they are written, in the order they are tried. The first one that applies settles the
 * size. They run before unknown sizes are recorded, so a size settled here is never recorded as not compared.
 */
private val WRITTEN_SIZE_CHECKS: List<SizingCheck<AxisPair>> = listOf(
    AxisPair::compareClampedIntrinsicIcon,
    AxisPair::compareVectorIconBounds,
    AxisPair::settleSizeFromAspectRatio,
    matchesWhen(AxisPair::isTextInSharedSlot),
    matchesWhen(AxisPair::isTextPlacedByParent),
    AxisPair::skipInferredSizeInOtherDirection,
    matchesWhen(AxisPair::isRootViewportSizingMatch)
)

/**
 * Checks on two known sizes, in the order they are tried. The first one that applies settles the size. The order
 * matters where two checks can apply to the same pair: a full-width list item is compared with the list's width
 * before a design layer is accepted for filling its parent, and a text that wraps at the same width is accepted
 * before its width bounds are compared. Add a new exception here.
 */
private val KNOWN_SIZE_CHECKS: List<SizingCheck<KnownAxisPair>> = listOf(
    KnownAxisPair::compareWithAvailableWidth,
    KnownAxisPair::skipUnreadableFillFraction,
    KnownAxisPair::compareFixedWithPartialFill,
    matchesWhen(KnownAxisPair::isScrollableViewportSizingMatch),
    matchesWhen(KnownAxisPair::isWeightInSpaceBetween),
    matchesWhen(KnownAxisPair::isImplicitHorizontalFillMatch),
    matchesWhen(KnownAxisPair::isSimulatedSpaceBetweenHugVsFill),
    matchesWhen { isPlacedByOwnAlignment(it.figma, it.compose, it.context) },
    matchesWhen(KnownAxisPair::isMeasuredHugSize),
    matchesWhen(KnownAxisPair::isFixedParentSpace),
    matchesWhen(KnownAxisPair::isWrapWidthText),
    matchesWhen(KnownAxisPair::isRemainingRowSpace),
    KnownAxisPair::compareWithBounds
)

/**
 * Compares the width and height of a matched pair for [SizingConstraintRule].
 *
 * Each axis is settled by the first check that applies: the [WRITTEN_SIZE_CHECKS], then the [KNOWN_SIZE_CHECKS],
 * and last a plain comparison of the two sizes. An unknown size is recorded as not compared.
 *
 * @param figma Design node.
 * @param compose Matched Compose node.
 * @param context Context of the pair.
 * @return Findings for both axes. They point at the modifier that sets the size when there is one.
 */
internal fun compareAxisSizes(
    figma: LayoutNode,
    compose: LayoutNode,
    context: ValidationContext
): List<LayoutDiagnostic> {
    if (noteDrawingSizedImage(figma, compose, context)) return emptyList()
    return LayoutAxis.entries.mapNotNull { axis ->
        findSizeMismatch(AxisPair(figma, compose, axis, context))
            ?.let { pointAtSizingModifier(it, compose, axis.sizeLocationOf(compose)) }
    }
}

/** Returns the difference between the sizes of [pair], or `null` when they agree or are not compared. */
private fun findSizeMismatch(pair: AxisPair): LayoutDiagnostic? {
    WRITTEN_SIZE_CHECKS.firstNotNullOfOrNull { check -> check(pair) }?.let { return it.findingOrNull() }
    val (figmaRule, composeRule) = pair.context.compareOrNote(
        "${pair.axis.label} sizing", pair.figma, pair.compose, pair.figmaSizing, pair.resolveEffectiveComposeSizing()
    ) ?: return null
    val known = KnownAxisPair(pair, figmaRule, composeRule)
    KNOWN_SIZE_CHECKS.firstNotNullOfOrNull { check -> check(known) }?.let { return it.findingOrNull() }
    return known.compareRules()
}

private fun SizingOutcome.findingOrNull(): LayoutDiagnostic? = (this as? SizingOutcome.Compared)?.finding

/** Compares two known sizes that no exception applies to. */
private fun KnownAxisPair.compareRules(): LayoutDiagnostic? = when (figmaRule) {
    is SizingRule.FIXED if composeRule is SizingRule.FIXED -> compareFixedMeasures(figmaRule, composeRule)
    is SizingRule.FILL if composeRule is SizingRule.FILL -> comparePartialFill(composeRule)
    is SizingRule.HUG if composeRule is SizingRule.HUG ->
        if (axis == LayoutAxis.VERTICAL) compareTouchTargetHeight() else null
    else -> sizingMismatch(formatSizingRule(figmaRule), formatSizingRule(composeRule))
}

/**
 * Reports a Compose size that fills only a part of the space the design fills, e.g. `Modifier.fillMaxWidth(0.5f)`
 * for a full-width design layer. Nothing is reported when the drawn size can still be the same: the node shares
 * the space with siblings, a size limit applies, or the part is as long as the design layer.
 *
 * @param composeRule Compose size, which fills all or a part of the space.
 * @return The difference, or `null` when the size is full, not readable or can be drawn the same.
 */
private fun KnownAxisPair.comparePartialFill(composeRule: SizingRule.FILL): LayoutDiagnostic? {
    val fraction = composeRule.fraction.knownValue() ?: return null
    if (!figmaRule.isFullFill || composeRule.isFullFill) return null
    if (sharesSpaceWithSiblings() || hasSizeLimit() || isDesignLength(fraction)) return null
    return sizingMismatch(formatSizingRule(figmaRule), formatSizingRule(composeRule))
}

/**
 * Returns `true` when siblings or a weight decide how much space the node gets, e.g. two children of a `Row`
 * that both fill the width in the design and use `Modifier.fillMaxWidth(0.5f)` for the first one.
 */
private fun AxisPair.sharesSpaceWithSiblings(): Boolean =
    axis.isPrimaryIn(context.parent.direction) &&
        (context.parent.siblingCount != 1 || compose.constraints.weight != IrValue.Absent)

/** Returns `true` when a minimum or maximum on either side can change the filled size, e.g. `widthIn(min = 280.dp)`. */
private fun AxisPair.hasSizeLimit(): Boolean = listOf(figma, compose).any { node ->
    axis.minBoundOf(node) != IrValue.Absent || axis.maxBoundOf(node) != IrValue.Absent
}

/** Returns `true` when [fraction] of the width the Compose parent passes on equals the measured width of the design layer. */
private fun AxisPair.isDesignLength(fraction: Float): Boolean {
    if (axis != LayoutAxis.HORIZONTAL) return false
    val availableDp = context.parent.composeMaxWidthDp ?: return false
    val bounds = context.run.matchHints.findDesignBounds(figma) ?: return false
    return context.isWithinTolerance(axis.lengthOf(bounds), availableDp * fraction)
}

/**
 * Moves [finding] to the line of the modifier that sets the size, e.g. `.height(40.dp)` on its own line
 * below `Row(`. A finding that already points elsewhere keeps its line, and without such a modifier it
 * stays on the composable call.
 */
private fun pointAtSizingModifier(
    finding: LayoutDiagnostic,
    compose: LayoutNode,
    location: SourceLocation?
): LayoutDiagnostic =
    if (location == null || finding.sourceLocation != compose.sourceLocation) finding
    else finding.copy(sourceLocation = location)

// region Checks on the sizes as they are written

/**
 * Compares a fixed design icon size with an unsized Compose icon whose intrinsic width exceeds
 * the parent's available width, clamping width to the available space and scaling height
 * proportionally. Icons with an explicit size modifier are compared as written.
 */
private fun AxisPair.compareClampedIntrinsicIcon(): SizingOutcome? {
    val figmaRule = figmaSizing.knownValue() as? SizingRule.FIXED ?: return null
    if (compose !is LeafNode || compose.kind != LeafKind.ICON) return null
    if (axis.sizeLocationOf(compose) != null) return null
    val availableWidthDp = context.parent.composeMaxWidthDp ?: return null
    val intrinsicWidthDp = LayoutAxis.HORIZONTAL.sizingOf(compose).fixedDpOrNull() ?: return null
    if (intrinsicWidthDp <= availableWidthDp) return null
    val clampedDp = when (axis) {
        LayoutAxis.HORIZONTAL -> availableWidthDp
        LayoutAxis.VERTICAL -> {
            val intrinsicHeightDp = LayoutAxis.VERTICAL.sizingOf(compose).fixedDpOrNull() ?: return null
            intrinsicHeightDp * (availableWidthDp / intrinsicWidthDp)
        }
    }
    return SizingOutcome.Compared(compareFixedMeasures(figmaRule, SizingRule.FIXED(clampedDp)))
}

/**
 * Checks raw Figma vector icon glyphs against a standard Compose icon box size using a simple
 * bounding-box range rather than pixel rendering.
 */
private fun AxisPair.compareVectorIconBounds(): SizingOutcome? {
    if (figma !is LeafNode || compose !is LeafNode || figma.kind != LeafKind.ICON || compose.kind != LeafKind.ICON) {
        return null
    }
    val design = context.run.matchHints.findDesignSection(figma) ?: return null
    if (!design.isVectorDrawing) return null
    val designWidth = design.widthDp ?: return null
    val designHeight = design.heightDp ?: return null
    // An icon unwrapped from its Figma frame carries the frame size, for example `Icon/info` 20x20
    // around a 17dp glyph. That box is the intended icon size, so the normal exact comparison is used.
    val glyphAxisDp = if (axis == LayoutAxis.HORIZONTAL) designWidth else designHeight
    if (hasIconBoxSize(figma, axis, glyphAxisDp)) return null
    // The Compose parser gives `Icon` and the selection controls their Material size, so a leaf
    // without a fixed size has no size to compare.
    val composeDp = axis.sizingOf(compose).fixedDpOrNull() ?: return null

    val figmaMax = maxOf(designWidth, designHeight)
    val minBoxDp = (figmaMax - ValidationContext.DESIGN_ROUNDING_DP).coerceAtLeast(0f)
    val maxBoxDp = maxOf(
        figmaMax * VECTOR_ICON_BOX_MAX_RATIO + ValidationContext.DESIGN_ROUNDING_DP,
        MIN_STANDARD_ICON_BOX_DP + ValidationContext.DESIGN_ROUNDING_DP
    )
    if (composeDp in minBoxDp..maxBoxDp) return SizingOutcome.Matches
    return SizingOutcome.Compared(compareFixedMeasures(SizingRule.FIXED(glyphAxisDp), SizingRule.FIXED(composeDp)))
}

/**
 * Settles a size that `Modifier.aspectRatio(...)` gives, e.g. the height of
 * `Modifier.fillMaxWidth().aspectRatio(1.5f)`. Such a size does not follow the content, so it is not read as `HUG`.
 * [SizingConstraintRule] compares the ratio itself with the design.
 *
 * With a ratio and no size, as in `Modifier.aspectRatio(1f)`, the element takes the space its parent gives. That
 * agrees with a design layer that fills its parent. Any other design size is recorded as not compared.
 *
 * @return The result, or `null` when the ratio does not decide the size on [axis].
 */
private fun AxisPair.settleSizeFromAspectRatio(): SizingOutcome? {
    if (!followsAspectRatio(compose, axis, context)) return null
    val otherSizeIsSet = !followsAspectRatio(compose, axis.opposite, context)
    if (otherSizeIsSet || LayoutAxis.entries.any { it.sizingOf(figma).knownValue() is SizingRule.FILL }) {
        return SizingOutcome.Matches
    }
    context.noteNotCompared(
        "${axis.label} sizing",
        "The code only sets an aspect ratio, so the ${axis.sizeName} depends on the space around the element",
        figma,
        compose
    )
    return SizingOutcome.NotCompared
}

/**
 * Returns `true` when an aspect ratio decides the size of [compose] on [axis]: the code sets a ratio, and neither
 * a size nor a weight on that axis, e.g. the height in `Modifier.weight(1f).aspectRatio(1f)` inside a `Row`.
 *
 * @param compose Compose node.
 * @param axis Axis to check.
 * @param context Context of the pair, with the direction of the parent.
 */
internal fun followsAspectRatio(compose: LayoutNode, axis: LayoutAxis, context: ValidationContext): Boolean =
    compose.constraints.aspectRatio != IrValue.Absent &&
        axis.sizingOf(compose) == IrValue.Absent &&
        !(axis.isPrimaryIn(context.parent.direction) && compose.constraints.weight is IrValue.Known)

/**
 * Checks whether a Figma icon leaf carries a fixed icon-box size on [axis] that is larger than its
 * own glyph bounds. This happens when the leaf was unwrapped from an icon frame and took over the
 * frame size (for example a 20dp `Icon/info` frame around a 17dp vector). A size smaller than the
 * glyph comes from a layout wrapper rather than an icon frame, so the glyph range is kept.
 *
 * @param figma Figma icon leaf being compared.
 * @param axis Axis to inspect.
 * @param glyphAxisDp Glyph bounds of the vector on [axis], from the design section hints.
 * @return `true` when the leaf has a known fixed size larger than the glyph bounds plus
 *   [ValidationContext.DESIGN_ROUNDING_DP].
 */
private fun hasIconBoxSize(
    figma: LeafNode,
    axis: LayoutAxis,
    glyphAxisDp: Float
): Boolean {
    val boxDp = axis.sizingOf(figma).fixedDpOrNull() ?: return false
    return boxDp > glyphAxisDp + ValidationContext.DESIGN_ROUNDING_DP
}

/**
 * Returns `true` for a filling design text and a Compose text without a width inside a slot that centres its
 * text on both sides. The slot places both texts the same.
 */
private fun AxisPair.isTextInSharedSlot(): Boolean =
    context.pair.compareTextInSharedSlot && axis == LayoutAxis.HORIZONTAL &&
        figma is TextNode && compose is TextNode &&
        figmaSizing.knownValue() is SizingRule.FILL && composeSizing == IrValue.Absent

/**
 * Returns `true` when a filling design text and a hugging Compose text are drawn at the same place.
 * `Box(contentAlignment = Alignment.Center) { Text("Title", maxLines = 1) }` places its one-line text
 * in the middle of the box, as a design text that fills the frame with CENTER alignment does. A column with
 * `horizontalAlignment = Alignment.CenterHorizontally` does the same for each of its texts.
 *
 * @return `true` when the FILL vs HUG difference does not move the text.
 */
private fun AxisPair.isTextPlacedByParent(): Boolean {
    if (axis != LayoutAxis.HORIZONTAL) return false
    val placement = context.parent.composeTextPlacement ?: return false
    if (figma !is TextNode || compose !is TextNode) return false
    if (figma.constraints.horizontal.knownValue() !is SizingRule.FILL) return false
    val composeWidth = compose.constraints.horizontal
    if (composeWidth != IrValue.Absent && composeWidth.knownValue() != SizingRule.HUG) return false
    // A text that can wrap uses its own alignment, so it must agree with the parent.
    if (compose.maxLines.knownValue() != 1 && compose.textAlign.knownValue() != placement) return false
    val designAlign = figma.textAlign.knownValue() ?: return false
    // Alanna compares left-to-right layouts, so a design text aligned left sits at `Alignment.Start`.
    return designAlign == placement || (placement == TextAlign.START && designAlign == TextAlign.LEFT)
}

/**
 * Does not compare a size that the code leaves out when the containers place their children in different
 * directions, because the size Compose would give then follows from the wrong direction. The direction itself is
 * reported by [TopologyRule]. A size written in the code stays comparable.
 */
private fun AxisPair.skipInferredSizeInOtherDirection(): SizingOutcome? =
    if (composeSizing == IrValue.Absent && hasDifferentFlowDirection()) SizingOutcome.NotCompared else null

/** Checks whether both containers use known horizontal or vertical flows that disagree. */
private fun AxisPair.hasDifferentFlowDirection(): Boolean {
    if (figma !is ContainerNode || compose !is ContainerNode) return false
    val expected = figma.direction.knownValue() ?: return false
    val actual = compose.direction.knownValue() ?: return false
    return expected != actual && expected != LayoutDirection.STACK && actual != LayoutDirection.STACK
}

/**
 * Allows screen-root Compose containers to conform to root viewport artboards:
 * - Figma `FIXED` viewport bounds accept Compose `FILL` or omitted axis sizing.
 * - Figma `HUG` artboards accept Compose `FILL` only when Compose explicitly fills both
 *   horizontal and vertical viewport axes, e.g. `Scaffold` or `Modifier.fillMaxSize()`.
 *
 * @return `true` when the root axis difference represents valid viewport sizing.
 */
private fun AxisPair.isRootViewportSizingMatch(): Boolean {
    if (figma !is ContainerNode || compose !is ContainerNode) return false
    if (context.parent.direction != IrValue.Absent) return false
    return when (figmaSizing.knownValue()) {
        is SizingRule.FIXED -> composeSizing == IrValue.Absent || composeSizing.knownValue() is SizingRule.FILL
        SizingRule.HUG -> isFullViewportComposeRoot(compose)
        else -> false
    }
}

/**
 * Returns `true` when [compose] explicitly fills the device viewport on both axes
 * (such as `Scaffold` or a root container with `Modifier.fillMaxSize()`).
 *
 * @param compose Root Compose container node.
 * @return `true` if both horizontal and vertical constraints are `SizingRule.FILL`.
 */
private fun isFullViewportComposeRoot(compose: ContainerNode): Boolean =
    compose.constraints.horizontal.knownValue() is SizingRule.FILL &&
        compose.constraints.vertical.knownValue() is SizingRule.FILL

// endregion

// region Checks on two known sizes

/**
 * Compares a fixed design width with the width that a full-width Compose node gets in a vertical lazy list or a
 * bottom bar, e.g. 358dp for `Modifier.fillMaxWidth()` in a list with 16dp side padding on a 390dp screen.
 */
private fun KnownAxisPair.compareWithAvailableWidth(): SizingOutcome? {
    if (axis != LayoutAxis.HORIZONTAL || figmaRule !is SizingRule.FIXED || !composeRule.isFullFill) return null
    if (!context.parent.isVerticalLazyList && !context.run.matchHints.compose.isBottomBar(compose)) return null
    val availableDp = context.parent.composeMaxWidthDp ?: return null
    return SizingOutcome.Compared(compareFixedMeasures(figmaRule, SizingRule.FIXED(availableDp)))
}

/**
 * Records a fixed design size as not compared when the code fills a part that cannot be read, e.g.
 * `Modifier.fillMaxWidth(if (isEditing) 1f else 0.45f)`. The drawn size is then not known.
 */
private fun KnownAxisPair.skipUnreadableFillFraction(): SizingOutcome? {
    val fraction = (composeRule as? SizingRule.FILL)?.fraction as? IrValue.Unknown ?: return null
    if (figmaRule !is SizingRule.FIXED) return null
    context.noteNotCompared("${axis.label} sizing", fraction.reason ?: UNREAD_FILL_REASON, figma, compose)
    return SizingOutcome.NotCompared
}

/**
 * Compares a fixed design width with the width a partial Compose fill receives from its parent
 * (`availableDp * fraction`).
 */
private fun KnownAxisPair.compareFixedWithPartialFill(): SizingOutcome? {
    if (axis != LayoutAxis.HORIZONTAL || figmaRule !is SizingRule.FIXED || composeRule !is SizingRule.FILL) {
        return null
    }
    val fraction = composeRule.fraction.knownValue() ?: return null
    if (composeRule.isFullFill || sharesSpaceWithSiblings() || hasSizeLimit()) return null
    val availableDp = context.parent.composeMaxWidthDp ?: return null
    return SizingOutcome.Compared(compareFixedMeasures(figmaRule, SizingRule.FIXED(availableDp * fraction)))
}

/**
 * Allows a full-viewport (`FILL` with fraction absent or >= 1) scrollable or lazy Compose container
 * to match Figma's content-sized `HUG` on the scroll axis and Figma's screen-width/height `FIXED`
 * viewport dimension on the cross-axis within `ValidationContext.toleranceDp`.
 *
 * @return `true` when the difference represents standard scrollable viewport sizing.
 */
private fun KnownAxisPair.isScrollableViewportSizingMatch(): Boolean {
    if (compose !is ContainerNode || (!compose.isScrollable && !compose.isLazyContainer)) return false
    if (!canBeFullFill(composeRule)) return false
    val scrollAxis = LayoutAxis.of(compose.direction.knownValue()) ?: return false

    if (axis == scrollAxis) {
        return figmaRule == SizingRule.HUG
    }
    val fixedDp = figmaRule.fixedDpOrNull() ?: return false
    val viewportDp = axis.viewportDp(context) ?: return false
    return isWithinDesignRounding(viewportDp, fixedDp)
}

/**
 * Returns `true` when a hugging design child of a `SPACE_BETWEEN` parent is a weighted child in Compose, e.g.
 * `Text(Modifier.weight(1f))` before an icon. Both push the next sibling to the end.
 */
private fun KnownAxisPair.isWeightInSpaceBetween(): Boolean =
    figmaRule == SizingRule.HUG &&
        composeRule is SizingRule.FILL &&
        axis.isPrimaryIn(context.parent.direction) &&
        compose.constraints.weight is IrValue.Known &&
        context.parent.figmaPrimaryAlignment.knownValue() == PrimaryAlignment.SPACE_BETWEEN

/**
 * Allows undecorated `HUG` Compose containers and `START`-aligned texts, columns, and rows to match Figma
 * `FILL` when their width is visually identical: an undecorated `Column` stretched by a full-width child,
 * `START`-aligned on both sides or centred like its parent, an undecorated `START`-aligned `Text`, or an undecorated `START`-aligned
 * or weighted `Row`.
 */
private fun KnownAxisPair.isImplicitHorizontalFillMatch(): Boolean {
    if (axis != LayoutAxis.HORIZONTAL || figmaRule !is SizingRule.FILL || composeRule != SizingRule.HUG) return false
    val hints = context.run.matchHints
    if (!hasNoVisibleDecoration(compose, hints)) return false
    return when (compose) {
        is TextNode -> figma is TextNode && hasNoVisibleDecoration(figma, hints) && compose.startsAtStartEdge
        is ContainerNode -> !compose.isScrollable && drawsLikeFilling(figma, compose, context)
        else -> false
    }
}

/**
 * Returns `true` when the hugging, undecorated container [compose] draws its content where a filling [figma]
 * container draws it. See [isImplicitHorizontalFillMatch].
 */
private fun drawsLikeFilling(figma: LayoutNode, compose: ContainerNode, context: ValidationContext): Boolean {
    val hints = context.run.matchHints
    val direction = compose.direction.knownValue()
    // A `Column` or `Box` is as wide as its widest child, e.g. a `Text(Modifier.fillMaxWidth())`.
    val takesWidthOfWidestChild = direction == LayoutDirection.VERTICAL || direction == LayoutDirection.STACK
    if (takesWidthOfWidestChild && hasFullWidthChild(compose.children)) return true
    if (figma !is ContainerNode || !hasNoVisibleDecoration(figma, hints)) return false
    return when (direction) {
        LayoutDirection.STACK -> {
            val text = compose.children.singleOrNull() as? TextNode
            text != null && hasNoVisibleDecoration(text, hints) && text.startsAtStartEdge
        }
        LayoutDirection.VERTICAL -> drawsColumnLikeFilling(figma, compose, context)
        LayoutDirection.HORIZONTAL -> drawsRowLikeFilling(figma, compose, context)
        else -> false
    }
}

/**
 * Returns `true` when an undecorated hugging `Column` draws like a filling design column: both are `START`-aligned,
 * or both centre their children and the Compose parent centres the column itself, e.g.
 * `LazyColumn(horizontalAlignment = Alignment.CenterHorizontally) { item { Column(horizontalAlignment = ...) } }`.
 */
private fun drawsColumnLikeFilling(figma: ContainerNode, compose: ContainerNode, context: ValidationContext): Boolean {
    val alignments = listOf(figma, compose).map { it.alignment.counter.knownValue() }
    if (alignments.all { it == null || it == CounterAlignment.START }) return true
    return context.parent.composeCentersHorizontally &&
        !compose.constraints.hasSelfAlignment &&
        alignments.all { it == CounterAlignment.CENTER }
}

/**
 * Returns `true` when an undecorated hugging `Row` draws like a filling design row: either it has
 * a mandatory filling weight inside a non-horizontal parent, or it has no weights and both rows are
 * `START`-aligned.
 */
private fun drawsRowLikeFilling(
    figma: ContainerNode,
    compose: ContainerNode,
    context: ValidationContext
): Boolean {
    val parentDirection = context.parent.direction.knownValue()
    val inVerticalOrStackParent = parentDirection == LayoutDirection.VERTICAL || parentDirection == LayoutDirection.STACK
    if (inVerticalOrStackParent && hasMandatoryFillingWeights(compose)) {
        return true
    }
    if (compose.children.any { it.constraints.weight != IrValue.Absent }) return false
    return listOf(figma, compose).all { row ->
        row.alignment.primary.knownValue().let { it == null || it == PrimaryAlignment.START }
    }
}

/** `true` when the text starts at the left edge of a left-to-right layout. An alignment that is not known counts too. */
private val TextNode.startsAtStartEdge: Boolean
    get() = textAlign.knownValue().let { it == null || it == TextAlign.START || it == TextAlign.LEFT }

/**
 * Returns `true` when [node] carries no visual surface decoration (using `DesignSectionHints`
 * for Figma frames when available, and otherwise checking for absent background and border and
 * no rounded corners). Square corners, e.g. a Figma frame without `cornerRadius`, are no decoration.
 * Clipping and elevation are ignored, unlike in `StyleProperties.isUnset`.
 */
private fun hasNoVisibleDecoration(node: LayoutNode, matchHints: LayoutMatchHints): Boolean {
    val hint = matchHints.findDesignSection(node)
    if (hint != null) return hint.isUndecoratedFrame
    // An unknown or absent radius counts as square, like a known radius of 0.
    val radius = node.style.cornerRadius.knownValue()
    val hasRoundedCorners = radius != null && !radius.isZero
    return node.style.background == IrValue.Absent &&
        node.style.border == IrValue.Absent &&
        !hasRoundedCorners
}

/**
 * Returns `true` when [children] (including nested `RepeatNode` templates, required `ChoiceNode` branches,
 * and unfixed `VERTICAL`/`STACK` containers) includes a full-width `FILL` descendant that stretches an
 * undecorated `Column` or `Box`.
 */
private fun hasFullWidthChild(children: List<LayoutNode>): Boolean = children.any { child ->
    when (child) {
        is RepeatNode -> hasFullWidthChild(child.nodes)
        is ChoiceNode -> !child.isOptional && child.branches.isNotEmpty() &&
            child.branches.all { hasFullWidthChild(it.nodes) }
        is ContainerNode -> {
            val horizontal = child.constraints.horizontal
            when {
                horizontal is IrValue.Unknown -> true
                horizontal.knownValue()?.isFullFill == true -> true
                horizontal.knownValue() is SizingRule.FIXED -> false
                else -> {
                    val dir = child.direction.knownValue()
                    (dir == LayoutDirection.VERTICAL || dir == LayoutDirection.STACK) &&
                        !child.isScrollable &&
                        hasFullWidthChild(child.children)
                }
            }
        }
        else -> {
            val horizontal = child.constraints.horizontal
            if (horizontal is IrValue.Unknown) {
                true
            } else {
                horizontal.knownValue()?.isFullFill == true
            }
        }
    }
}

/**
 * Allows a Compose container with `FILL` and `SPACE_BETWEEN` (or a weighted push child) to
 * match a Figma `HUG` container that simulates `SPACE_BETWEEN` using a large uniform `itemSpacing`,
 * see [isSimulatedSpaceBetween].
 */
private fun KnownAxisPair.isSimulatedSpaceBetweenHugVsFill(): Boolean =
    figma is ContainerNode && compose is ContainerNode &&
        axis.isPrimaryIn(figma.direction) &&
        figmaRule == SizingRule.HUG && composeRule is SizingRule.FILL &&
        isSimulatedSpaceBetween(figma.spacing.knownValue(), compose)

/**
 * Returns `true` when a design layer that hugs its content measures the size that Compose fixes.
 * A design row that hugs a 44dp tall child is 44dp tall, the same as `Row(Modifier.height(44.dp))`.
 * The measured size comes from the layer's bounds in the design file.
 *
 * @return `true` when HUG and the fixed size describe the same measured size.
 */
private fun KnownAxisPair.isMeasuredHugSize(): Boolean {
    if (figmaRule != SizingRule.HUG || composeRule !is SizingRule.FIXED) return false
    val fixedDp = composeRule.fixedDpOrNull() ?: return false
    val bounds = context.run.matchHints.findDesignBounds(figma) ?: return false
    return context.isWithinTolerance(axis.lengthOf(bounds), fixedDp)
}

/**
 * Returns `true` when a fixed design size equals the measured space of its parent, so the design
 * layer fills that space as `Modifier.fillMaxWidth()` does. A 327dp wide layer in a 327dp wide list
 * frame is drawn the same as a filling Compose row. When the design parent has no bounds of its
 * own, e.g. a section of loose layers, a fixed width is compared with the width that the Compose
 * parent passes on to its children instead. A Compose margin is subtracted first, e.g. a filling bar with an 8dp
 * margin on a 412dp wide screen is 396dp wide.
 *
 * @return `true` when FIXED and a full FILL describe the same size.
 */
private fun KnownAxisPair.isFixedParentSpace(): Boolean {
    if (figmaRule !is SizingRule.FIXED || !canBeFullFill(composeRule)) return false
    val fixedDp = figmaRule.fixedDpOrNull() ?: return false
    val parent = context.parent.designBounds
    val spaceDp = when {
        parent != null -> axis.lengthOf(parent)
        // A section of loose layers has no frame of its own. A full-width Compose child in a
        // `Column` or `Box` is as wide as the width the column passes on, e.g. 375 - 2 * 16 = 343.
        axis == LayoutAxis.HORIZONTAL -> context.parent.composeMaxWidthDp ?: return false
        else -> return false
    }
    return isWithinDesignRounding(spaceDp - marginDp(compose, axis), fixedDp)
}

/** Returns the known margin of [node] on both edges of [axis] together, or 0 when it has none. */
private fun marginDp(node: LayoutNode, axis: LayoutAxis): Float {
    val margin = (node as? ContainerNode)?.margin?.knownOrZero() ?: return 0f
    return axis.edges.fold(0f) { sum, edge -> sum + (margin.effectiveDp(edge).knownValue() ?: 0f) }
}

/**
 * Returns `true` when a design text box with a fixed width and a hugging Compose text wrap at the
 * same width and start at the same edge. A hugging `Text` can grow up to the width its parent
 * passes on, so a long heading wraps there, as a 318dp design box does when the parent passes
 * 318dp. A start-aligned text then draws the same in both. With `Modifier.widthIn(max = 200.dp)` the
 * text wraps at 200dp instead, also when its parent passes on more.
 *
 * @return `true` when the fixed width equals the wrap width and both texts start at the same edge.
 */
private fun KnownAxisPair.isWrapWidthText(): Boolean {
    if (axis != LayoutAxis.HORIZONTAL || figma !is TextNode || compose !is TextNode) return false
    if (figmaRule !is SizingRule.FIXED || composeRule != SizingRule.HUG) return false
    val fixedDp = figmaRule.fixedDpOrNull() ?: return false
    val availableDp = context.parent.composeMaxWidthDp ?: return false
    val maxBound = axis.maxBoundOf(compose).resolveDp()
    // The wrap width is not known either, so the check of the bounds records the size as not compared.
    if (maxBound is IrValue.Unknown) return false
    val wrapDp = minOf(availableDp, maxBound.knownValue() ?: availableDp)
    if (!isWithinDesignRounding(wrapDp, fixedDp)) return false
    return figma.startsAtStartEdge && compose.startsAtStartEdge
}

/**
 * Returns `true` when a design child with a fixed width ends at the inner end edge of its row, and
 * the Compose child takes the rest of the row with `Modifier.weight(...)`. Both then fill the space
 * left after the siblings, e.g. a 242dp answer text after a 25dp indicator in a padded row.
 *
 * @return `true` when the fixed child reaches the row's inner end edge and the Compose child is weighted.
 */
private fun KnownAxisPair.isRemainingRowSpace(): Boolean {
    if (axis != LayoutAxis.HORIZONTAL || context.parent.direction.knownValue() != LayoutDirection.HORIZONTAL) return false
    if (figmaRule !is SizingRule.FIXED || composeRule !is SizingRule.FILL) return false
    if (compose.constraints.weight !is IrValue.Known) return false
    val parent = context.parent.designBounds ?: return false
    val own = context.run.matchHints.findDesignBounds(figma) ?: return false
    // In a left-to-right layout the row ends at its right edge.
    val endGap = parent.right - own.right
    return isWithinDesignRounding(endGap, 0f)
}

/**
 * Compares a fixed design size with a Compose size that follows its content within bounds, e.g.
 * `Modifier.widthIn(max = 80.dp)`, `Modifier.heightIn(min = 48.dp)` or the 40dp minimum height of a `Button`.
 * - A design size outside the bounds is reported: a 100dp design width against `widthIn(max = 80.dp)` gives
 *   `Expected FIXED(100dp), found HUG(max 80dp)`, and a 40dp design button against `heightIn(min = 48.dp)`
 *   gives `Expected FIXED(40dp), found HUG(min 48dp)`.
 * - A design height inside the bounds is compared with the height computed from the content, e.g.
 *   a `Button` with 8dp vertical padding and a 20sp line height is 40dp tall, so a 44dp design button
 *   gives `Expected FIXED(44dp), found HUG(40dp)`. This needs every design text to be on one line.
 * - A design width inside the bounds depends on the content, such as the width of a text, so it is not compared.
 * - When a bound or the content height cannot be read, the size is not compared.
 *
 * A size that is not compared is recorded in [context].
 *
 * @return The result, or `null` when the design size is not fixed or the Compose size has no bounds.
 */
private fun KnownAxisPair.compareWithBounds(): SizingOutcome? {
    if (figmaRule !is SizingRule.FIXED || composeRule != SizingRule.HUG) return null
    if (axis.minBoundOf(compose) == IrValue.Absent && axis.maxBoundOf(compose) == IrValue.Absent) return null
    // A token that the theme pass could not resolve, e.g. `sizing.touchTarget`, has no dp value.
    val minBound = axis.minBoundOf(compose).resolveDp()
    val maxBound = axis.maxBoundOf(compose).resolveDp()
    val unknownBound = (minBound as? IrValue.Unknown) ?: (maxBound as? IrValue.Unknown)
    if (unknownBound != null) {
        val reason = unknownBound.reason ?: "A ${axis.sizeName} bound is unknown"
        context.noteNotCompared("${axis.label} sizing", reason, figma, compose)
        return SizingOutcome.NotCompared
    }
    val designDp = figmaRule.fixedDpOrNull() ?: return SizingOutcome.NotCompared
    val minDp = minBound.knownValue()
    val maxDp = maxBound.knownValue()
    if (!isOutsideBounds(designDp, minDp, maxDp, context)) return compareWithContentSize(designDp)
    val bounds = listOfNotNull(minDp?.let { "min ${formatDp(it)}" }, maxDp?.let { "max ${formatDp(it)}" })
    return SizingOutcome.Compared(sizingMismatch(formatSizingRule(figmaRule), "HUG(${bounds.joinToString(", ")})"))
}

/**
 * Compares a fixed design size inside the Compose bounds with the size of the content. Only a height can be
 * computed. Any other size is recorded as not compared. See [compareWithBounds].
 *
 * @param designDp Fixed design size, which lies inside the bounds.
 */
private fun KnownAxisPair.compareWithContentSize(designDp: Float): SizingOutcome {
    // Inside the bounds the content sets the height, e.g. 8 + 20 + 8 = 36dp, raised to 40dp.
    val contentDp = if (axis == LayoutAxis.VERTICAL) singleLineContentHeightDp(figma, compose, context) else null
    if (contentDp == null) {
        context.noteNotCompared(
            "${axis.label} sizing",
            "The Compose ${axis.sizeName} follows its content within the ${axis.sizeName} bounds, " +
                "so the drawn ${axis.sizeName} is not known",
            figma,
            compose
        )
        return SizingOutcome.NotCompared
    }
    if (context.isWithinTolerance(designDp, contentDp)) return SizingOutcome.Matches
    return SizingOutcome.Compared(sizingMismatch(formatSizingRule(figmaRule), "HUG(${formatDp(contentDp)})"))
}

/**
 * Returns `true` when [designDp] is below [minDp] or above [maxDp] by more than the tolerance.
 */
private fun isOutsideBounds(designDp: Float, minDp: Float?, maxDp: Float?, context: ValidationContext): Boolean {
    val belowMin = minDp != null && designDp < minDp && !context.isWithinTolerance(designDp, minDp)
    val aboveMax = maxDp != null && designDp > maxDp && !context.isWithinTolerance(designDp, maxDp)
    return belowMin || aboveMax
}

// endregion

// region Reading and comparing sizes

/**
 * Interprets omitted Compose axis sizing (`Absent`) using canonical IR semantics: `FILL` when
 * `constraints.weight` applies along the parent's primary axis, and implicit `HUG` otherwise.
 */
private fun AxisPair.resolveEffectiveComposeSizing(): IrValue<SizingRule> {
    if (composeSizing != IrValue.Absent) {
        return composeSizing
    }
    if (axis == LayoutAxis.HORIZONTAL && compose is ContainerNode &&
        (hasFillingRowWeights(compose, context) || hasFullWidthFooterChild(compose, context))
    ) {
        return IrValue.Known(SizingRule.FILL())
    }
    return if (axis.isPrimaryIn(context.parent.direction) && compose.constraints.weight is IrValue.Known) {
        IrValue.Known(SizingRule.FILL())
    } else {
        IrValue.Known(SizingRule.HUG)
    }
}

/** A bounded Row fills when all participating weights require their allocated width. */
private fun hasFillingRowWeights(row: ContainerNode, context: ValidationContext): Boolean =
    context.parent.composeMaxWidthDp != null && hasMandatoryFillingWeights(row)

/**
 * Returns `true` when [row] is a plain, non-scrollable horizontal container with at least one required
 * child using `Modifier.weight(..., fill = true)` and no loops or non-filling weights. A branch counts as such a
 * child when every alternative has one, e.g. a text field with weight that can be filled or empty.
 */
private fun hasMandatoryFillingWeights(row: ContainerNode): Boolean {
    if (!row.isPlainLayout || row.isScrollable || row.direction.knownValue() != LayoutDirection.HORIZONTAL) return false
    if (row.children.any { it is RepeatNode || (it is ChoiceNode && !alwaysFillsFreeWidth(it)) }) return false
    val weighted = row.children.filter { it.constraints.weight != IrValue.Absent }
    return weighted.all(::hasFillingWeight) && row.children.any(::alwaysFillsFreeWidth)
}

private fun hasFillingWeight(node: LayoutNode): Boolean =
    node.hasPositiveWeight && node.constraints.weight.knownValue()?.fill?.knownValue() == true

/** Returns `true` for a required child with a filling weight, or a branch where every alternative is one such child. */
private fun alwaysFillsFreeWidth(node: LayoutNode): Boolean = when {
    node.isOptional -> false
    node is ChoiceNode -> node.branches.isNotEmpty() &&
        node.branches.all { branch -> branch.nodes.singleOrNull()?.let(::hasFillingWeight) == true }
    else -> hasFillingWeight(node)
}

/** A required full-width child gives a bounded footer the viewport width, including its insets. */
private fun hasFullWidthFooterChild(footer: ContainerNode, context: ValidationContext): Boolean {
    if (context.parent.composeMaxWidthDp == null || footer.direction.knownValue() != LayoutDirection.VERTICAL ||
        footer.isScrollable || !context.run.matchHints.compose.isBottomBar(footer)
    ) return false
    return footer.children.any { child ->
        if (child.isOptional) return@any false
        child.constraints.horizontal.knownValue()?.isFullFill == true
    }
}

/**
 * Compares fixed dp measurements on both sides within `ValidationContext.toleranceDp`,
 * skipping unresolved [IrValue.Unknown] measures or tokens (FR-08, NFR-07).
 */
private fun AxisPair.compareFixedMeasures(figmaRule: SizingRule.FIXED, composeRule: SizingRule.FIXED): LayoutDiagnostic? {
    if (composeRule.possibleDp.isNotEmpty()) {
        val expectedValue = figmaRule.measure.resolveDp()
        if (expectedValue is IrValue.Unknown) {
            context.noteNotCompared("${axis.label} size", expectedValue.reason ?: "Design size is unknown", figma, compose)
            return null
        }
        val expected = expectedValue.knownValue() ?: return null
        val values = composeRule.possibleDp.sorted()
        if (values.any { abs(expected - it) <= context.run.toleranceDp }) return null
        val alternatives = values.joinToString(" or ", transform = ::formatDp)
        return fixedSizeMismatch(formatDp(expected), alternatives)
    }
    val mismatch = findDpMismatch(
        expected = figmaRule.measure.resolveDp(),
        actual = composeRule.measure.resolveDp(),
        context = context,
        property = "${axis.label} size",
        figma = figma,
        compose = compose
    ) ?: return null

    return fixedSizeMismatch(formatDp(mismatch.expectedDp), formatDp(mismatch.actualDp))
}

/**
 * Compares the height of a design layer and a Compose container that both follow their content,
 * when a child's touch target makes the Compose container taller than its drawn content. A row
 * holding a `TextButton` drawn 40dp tall takes up 48dp, so it is reported against a 40dp design row:
 * `Expected vertical sizing HUG(40dp), found HUG(48dp)`. The button itself is still compared on its
 * drawn height. Containers without such a child are not compared on height.
 *
 * A height that cannot be computed is recorded in [context] as not compared.
 *
 * @return A finding, or `null` when the heights agree or are not compared.
 */
private fun AxisPair.compareTouchTargetHeight(): LayoutDiagnostic? {
    if (compose !is ContainerNode || !ContentHeight.hasTallerTouchTarget(compose)) return null
    val bounds = context.run.matchHints.findDesignBounds(figma)
    val contentDp = singleLineContentHeightDp(figma, compose, context)
    if (bounds == null || contentDp == null) {
        context.noteNotCompared(
            "vertical sizing",
            "A child's touch target adds height, but the height of the content could not be computed",
            figma,
            compose
        )
        return null
    }
    val designDp = bounds.height
    if (context.isWithinTolerance(designDp, contentDp)) return null
    return sizingMismatch("HUG(${formatDp(designDp)})", "HUG(${formatDp(contentDp)})")
}

/**
 * Returns the drawn height computed from the content of [compose], or `null` when it cannot be computed or a
 * design text wraps onto more lines.
 */
private fun singleLineContentHeightDp(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Float? =
    ContentHeight.drawnHeightDp(compose)?.takeIf { ContentHeight.isSingleLineDesign(figma, context.run.matchHints) }

/**
 * Records the size as not compared when an `Image` has the size of the drawing inside the design's
 * icon frame. For example, "Home" is drawn 19x20dp in a 24x24dp frame, and the code is
 * `Image(painterResource(R.drawable.tab_home), null, Modifier.size(19.dp, 20.dp))`.
 *
 * The size is right when the image file is cropped to the drawing, but too small when the file holds
 * the whole frame, because the frame is then scaled down. The file is not read, so this cannot be
 * decided. An `Icon`, and an `Image` in any other size, is compared with the frame as usual.
 *
 * @param figma Design node, an icon that carries the size of its frame.
 * @param compose Compose node.
 * @param context Context with the design bounds, the tolerance and the record of values not compared.
 * @return `true` when the size was recorded as not compared.
 */
private fun noteDrawingSizedImage(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Boolean {
    if ((figma as? LeafNode)?.kind != LeafKind.ICON || (compose as? LeafNode)?.kind != LeafKind.IMAGE) return false
    val drawing = context.run.matchHints.findDesignBounds(figma) ?: return false
    val drawingDp = listOf(drawing.width, drawing.height)
    val frameDp = LayoutAxis.entries.map { fixedDp(figma, it) ?: return false }
    val imageDp = LayoutAxis.entries.map { fixedDp(compose, it) ?: return false }
    fun isImageSize(size: List<Float>) = size.zip(imageDp).all { (expected, actual) -> abs(expected - actual) <= context.run.toleranceDp }

    if (isImageSize(frameDp) || !isImageSize(drawingDp)) return false
    val drawingLabel = drawingDp.joinToString(" x ", transform = ::formatDp)
    val frameLabel = frameDp.joinToString(" x ", transform = ::formatDp)
    context.noteNotCompared(
        "size",
        "The image has the size of the $drawingLabel drawing inside the $frameLabel icon frame, " +
            "but the image file was not read and may include the empty space of the frame",
        figma,
        compose
    )
    return true
}

/** Returns the single fixed dp size of [node] on [axis], or `null` when it has none. */
private fun fixedDp(node: LayoutNode, axis: LayoutAxis): Float? {
    val fixed = axis.sizingOf(node).knownValue() as? SizingRule.FIXED ?: return null
    return if (fixed.possibleDp.isEmpty()) fixed.fixedDpOrNull() else null
}

/**
 * Returns `true` when [rule] requests the full available space on its axis, or fills a fraction that
 * could not be read, e.g. `Modifier.fillMaxWidth(progress)`. Use [isFullFill] when the fraction must be known.
 */
internal fun canBeFullFill(rule: SizingRule): Boolean =
    rule.isFullFill || rule is SizingRule.FILL && rule.fraction is IrValue.Unknown

/**
 * Formats a sizing rule for a message, e.g. `FILL`, `HUG` or `FIXED(48dp)`.
 */
internal fun formatSizingRule(rule: SizingRule): String = when (rule) {
    is SizingRule.FILL -> {
        val fraction = rule.fraction.knownValue()
        if (fraction != null) "FILL(${formatDecimal(fraction)})" else "FILL"
    }
    SizingRule.HUG -> "HUG"
    is SizingRule.FIXED -> {
        val dp = rule.fixedDpOrNull()
        if (dp != null) "FIXED(${formatDp(dp)})" else "FIXED"
    }
}

/** Name of the axis in a message, e.g. `Expected horizontal sizing FILL, found HUG.` */
private val LayoutAxis.label: String
    get() = when (this) {
        LayoutAxis.HORIZONTAL -> "horizontal"
        LayoutAxis.VERTICAL -> "vertical"
    }

/** Name of the size along the axis, used when a value is not compared. */
private val LayoutAxis.sizeName: String
    get() = when (this) {
        LayoutAxis.HORIZONTAL -> "width"
        LayoutAxis.VERTICAL -> "height"
    }

private val LayoutAxis.ruleId: String
    get() = when (this) {
        LayoutAxis.HORIZONTAL -> RuleIds.SIZING_HORIZONTAL_MISMATCH
        LayoutAxis.VERTICAL -> RuleIds.SIZING_VERTICAL_MISMATCH
    }

/**
 * Returns the screen root's known fixed viewport dimension in dp along this axis, if available.
 *
 * @param context Active validation context.
 * @return Root width or height in dp, or `null` when unavailable.
 */
private fun LayoutAxis.viewportDp(context: ValidationContext): Float? = when (this) {
    LayoutAxis.HORIZONTAL -> context.run.rootWidthDp
    LayoutAxis.VERTICAL -> context.run.rootHeightDp
}

/**
 * Builds the error for two different sizing rules, e.g. `Expected vertical sizing HUG, found FILL.`
 */
private fun AxisPair.sizingMismatch(expected: String, actual: String): LayoutDiagnostic =
    valueMismatch(axis.ruleId, "${axis.label} sizing", expected, actual, figma, compose)

/**
 * Builds the error for two different fixed sizes, e.g. `Expected vertical size 48dp, found 40dp.` with
 * `FIXED(48dp)` and `FIXED(40dp)` as the expected and actual values.
 */
private fun AxisPair.fixedSizeMismatch(expected: String, actual: String): LayoutDiagnostic =
    valueMismatch(axis.ruleId, "${axis.label} size", expected, actual, figma, compose)
        .copy(expected = "FIXED($expected)", actual = "FIXED($actual)")

// endregion
