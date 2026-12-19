package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutWeight
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.knownOrUnknown
import alanna.figma.model.FigmaCounterAxisAlign
import alanna.figma.model.FigmaLayoutAlign
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutSizing
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPrimaryAxisAlign
import alanna.figma.model.FigmaSizedNode

/**
 * Constraint Normalization Pass (FR-07).
 *
 * Translates Figma sizing semantics (`layoutSizingHorizontal`, `layoutSizingVertical`,
 * legacy `layoutGrow`, and [FigmaLayoutAlign.STRETCH])
 * into canonical [SizingConstraints] (`FILL`, `HUG`, `FIXED`) and container [Alignment].
 * Bounds supply a measure once a rule establishes fixed sizing.
 */
object FigmaConstraintNormalizer {

    /**
     * Resolves canonical [SizingConstraints] for any [FigmaNode] given its parent's [parentLayoutMode].
     *
     * @param node The target Figma AST node.
     * @param parentLayoutMode The [FigmaLayoutMode] of the enclosing parent container, or `null` at the root.
     * @return Normalized horizontal, vertical, and optional weight [SizingConstraints].
     */
    fun normalizeConstraints(
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode? = null
    ): SizingConstraints = when (node) {
        is FigmaSizedNode -> resolveConstraints(node, parentLayoutMode)
        else -> SizingConstraints(horizontal = IrValue.Unknown(), vertical = IrValue.Unknown())
    }

    /**
     * Maps Figma Auto Layout axis alignment tokens to canonical [Alignment].
     * Figma leaves an axis out when it uses the default `MIN`, so a missing axis on an Auto Layout
     * frame is read as start. Unknown axis values stay independent; missing values on a
     * non-Auto Layout node are marked absent when neither axis is supplied.
     *
     * @param primaryAxisAlignItems Figma main-axis alignment token, or `null` if omitted.
     * @param counterAxisAlignItems Figma cross-axis alignment token, or `null` if omitted.
     * @param hasLayout Whether the enclosing container has an active Auto Layout direction.
     * @return Canonical [Alignment] with independent [IrValue] entries per axis.
     */
    fun normalizeAlignment(
        primaryAxisAlignItems: FigmaPrimaryAxisAlign?,
        counterAxisAlignItems: FigmaCounterAxisAlign?,
        hasLayout: Boolean = true
    ): Alignment {
        // Without Auto Layout, the Auto Layout axes do not apply.
        if (!hasLayout && primaryAxisAlignItems == null && counterAxisAlignItems == null) {
            return Alignment(IrValue.Absent, IrValue.Absent)
        }
        // A missing axis on an Auto Layout frame is Figma's default, MIN.
        val primaryToken = primaryAxisAlignItems ?: FigmaPrimaryAxisAlign.MIN.takeIf { hasLayout }
        val counterToken = counterAxisAlignItems ?: FigmaCounterAxisAlign.MIN.takeIf { hasLayout }
        val primary = when (primaryToken) {
            FigmaPrimaryAxisAlign.MIN -> PrimaryAlignment.START
            FigmaPrimaryAxisAlign.CENTER -> PrimaryAlignment.CENTER
            FigmaPrimaryAxisAlign.MAX -> PrimaryAlignment.END
            FigmaPrimaryAxisAlign.SPACE_BETWEEN -> PrimaryAlignment.SPACE_BETWEEN
            FigmaPrimaryAxisAlign.UNKNOWN, null -> null
        }
        val counter = when (counterToken) {
            FigmaCounterAxisAlign.MIN -> CounterAlignment.START
            FigmaCounterAxisAlign.CENTER -> CounterAlignment.CENTER
            FigmaCounterAxisAlign.MAX -> CounterAlignment.END
            FigmaCounterAxisAlign.BASELINE, FigmaCounterAxisAlign.UNKNOWN, null -> null
        }
        return Alignment(primary = primary.knownOrUnknown(), counter = counter.knownOrUnknown())
    }

    /**
     * Reads horizontal and vertical sizing using explicit rules, available dimensions, and the parent layout direction.
     *
     * @param node Sized Figma node carrying layout sizing, growth, alignment, and bounding box data.
     * @param parentLayoutMode Auto Layout mode of the enclosing parent container, if any.
     * @return Combined [SizingConstraints] for both axes and optional main-axis flex weight.
     */
    private fun resolveConstraints(
        node: FigmaSizedNode,
        parentLayoutMode: FigmaLayoutMode?
    ): SizingConstraints {
        val horizontal = resolveAxisRule(
            explicitSizing = node.layoutSizingHorizontal,
            axisLayoutMode = FigmaLayoutMode.HORIZONTAL,
            oppositeLayoutMode = FigmaLayoutMode.VERTICAL,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            dimensionDp = node.absoluteBoundingBox?.width,
            parentLayoutMode = parentLayoutMode
        )
        val vertical = resolveAxisRule(
            explicitSizing = node.layoutSizingVertical,
            axisLayoutMode = FigmaLayoutMode.VERTICAL,
            oppositeLayoutMode = FigmaLayoutMode.HORIZONTAL,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            dimensionDp = node.absoluteBoundingBox?.height,
            parentLayoutMode = parentLayoutMode
        )
        val weight = resolveLayoutWeight(
            node.layoutGrow,
            node.layoutSizingHorizontal,
            node.layoutSizingVertical,
            parentLayoutMode
        )
        return SizingConstraints(horizontal = horizontal, vertical = vertical, weight = weight)
    }

    /**
     * Resolves proportional main-axis [LayoutWeight] from `layoutGrow` or modern `FILL` sizing
     * inside an Auto Layout parent container.
     *
     * @param layoutGrow Raw Figma `layoutGrow` weight along the parent's main axis.
     * @param layoutSizingHorizontal Explicit horizontal sizing rule on the child node.
     * @param layoutSizingVertical Explicit vertical sizing rule on the child node.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @return [IrValue.Known] weight when weighted/filling along main axis, [IrValue.Unknown] if unreadable, or [IrValue.Absent].
     */
    private fun resolveLayoutWeight(
        layoutGrow: Float?,
        layoutSizingHorizontal: FigmaLayoutSizing?,
        layoutSizingVertical: FigmaLayoutSizing?,
        parentLayoutMode: FigmaLayoutMode?
    ): IrValue<LayoutWeight> {
        // Non-Auto-Layout or unknown parent containers do not distribute main-axis weight.
        if (parentLayoutMode == null ||
            parentLayoutMode == FigmaLayoutMode.NONE ||
            parentLayoutMode == FigmaLayoutMode.UNKNOWN
        ) {
            return IrValue.Absent
        }

        val growth = validGrowthOrNull(layoutGrow)
        val isHorizontalParent = parentLayoutMode == FigmaLayoutMode.HORIZONTAL
        val isVerticalParent = parentLayoutMode == FigmaLayoutMode.VERTICAL

        if (growth != null && growth > 0f) {
            return IrValue.Known(LayoutWeight(IrValue.Known(growth), IrValue.Known(true)))
        }

        val isPrimaryFill = (isHorizontalParent && layoutSizingHorizontal == FigmaLayoutSizing.FILL) ||
            (isVerticalParent && layoutSizingVertical == FigmaLayoutSizing.FILL)

        if (isPrimaryFill) {
            val weightVal = if (layoutGrow == null) 1f else null
            return if (weightVal != null) {
                IrValue.Known(LayoutWeight(IrValue.Known(weightVal), IrValue.Known(true)))
            } else {
                IrValue.Unknown("Figma growth weight could not be read")
            }
        }

        return IrValue.Absent
    }

    /**
     * Resolves sizing for a single axis from the explicit Figma rule or legacy `layoutGrow`/`layoutAlign` hints.
     *
     * @param explicitSizing Explicit Figma sizing token for this axis.
     * @param axisLayoutMode Parent layout mode matching this axis (main axis).
     * @param oppositeLayoutMode Parent layout mode perpendicular to this axis (counter axis).
     * @param layoutGrow Raw `layoutGrow` factor from Figma.
     * @param layoutAlign Legacy cross-axis `layoutAlign` rule from Figma.
     * @param dimensionDp Bounding-box measurement along this axis, used only for `FIXED` sizing.
     * @param parentLayoutMode Active layout mode of the enclosing parent container.
     * @return [IrValue.Known] holding the resolved [SizingRule], or [IrValue.Unknown] when unestablished.
     */
    private fun resolveAxisRule(
        explicitSizing: FigmaLayoutSizing?,
        axisLayoutMode: FigmaLayoutMode,
        oppositeLayoutMode: FigmaLayoutMode,
        layoutGrow: Float?,
        layoutAlign: FigmaLayoutAlign?,
        dimensionDp: Float?,
        parentLayoutMode: FigmaLayoutMode?
    ): IrValue<SizingRule> {
        val isPrimaryAxis = parentLayoutMode == axisLayoutMode
        val isCounterAxis = parentLayoutMode == oppositeLayoutMode

        val growth = validGrowthOrNull(layoutGrow)
        // Bounds provide a measurement only after the rule has established fixed sizing.
        val fixedMeasure = when {
            dimensionDp == null -> IrValue.Unknown("Figma fixed dimension is missing")
            !dimensionDp.isFinite() -> IrValue.Unknown("Figma fixed dimension is non-finite ($dimensionDp)")
            dimensionDp < 0f -> IrValue.Unknown("Figma fixed dimension is negative ($dimensionDp)")
            else -> IrValue.Known(DimensionValue.Literal(dimensionDp))
        }
        val rule = when (explicitSizing) {
            FigmaLayoutSizing.FILL -> SizingRule.FILL()
            FigmaLayoutSizing.HUG -> SizingRule.HUG
            FigmaLayoutSizing.FIXED -> SizingRule.FIXED(fixedMeasure)
            FigmaLayoutSizing.UNKNOWN -> null
            null -> when {
                isPrimaryAxis && growth != null && growth > 0f -> SizingRule.FILL()
                isPrimaryAxis && growth == 0f -> SizingRule.FIXED(fixedMeasure)
                isCounterAxis && layoutAlign == FigmaLayoutAlign.STRETCH -> SizingRule.FILL()
                else -> null
            }
        }
        return rule.knownOrUnknown("Figma sizing rule could not be established")
    }
}

/**
 * Validates that [layoutGrow] is a finite non-negative float, returning `null` otherwise.
 *
 * @param layoutGrow Raw `layoutGrow` value from Figma.
 * @return Finite non-negative float, or `null` if absent or invalid.
 */
private fun validGrowthOrNull(layoutGrow: Float?) = if (layoutGrow != null && layoutGrow.isFinite() && layoutGrow >= 0f) layoutGrow else null