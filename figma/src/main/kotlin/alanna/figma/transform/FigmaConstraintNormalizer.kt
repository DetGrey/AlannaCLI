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
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaVectorNode

/**
 * Constraint Normalization Pass (FR-07).
 *
 * Translates Figma sizing semantics (`layoutSizingHorizontal`, `layoutSizingVertical`,
 * legacy `layoutGrow`, and `layoutAlign = "STRETCH"`)
 * into canonical [SizingConstraints] (`FILL`, `HUG`, `FIXED`) and container [Alignment].
 * Bounds supply a measure once a rule establishes fixed sizing.
 */
object FigmaConstraintNormalizer {

    /**
     * Resolves canonical [SizingConstraints] for any [FigmaNode] given its parent's `layoutMode`.
     *
     * @param node The target Figma AST node.
     * @param parentLayoutMode The `layoutMode` of the enclosing parent container ("HORIZONTAL", "VERTICAL", or null).
     * @return Normalized horizontal and vertical [SizingConstraints].
     */
    fun normalizeConstraints(
        node: FigmaNode,
        parentLayoutMode: String? = null
    ): SizingConstraints = when (node) {
        is FigmaFrameNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode
        )

        is FigmaInstanceNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode
        )

        is FigmaTextNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode
        )

        is FigmaVectorNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode
        )

        else -> SizingConstraints(horizontal = IrValue.Unknown(), vertical = IrValue.Unknown())
    }

    /**
     * Maps Figma Auto Layout values to the two axes of [Alignment].
     * Unknown axis values stay independent. Missing values on a non-Auto Layout node
     * are absent when neither axis is supplied.
     */
    fun normalizeAlignment(
        primaryAxisAlignItems: String?,
        counterAxisAlignItems: String?,
        hasLayout: Boolean = true
    ): Alignment {
        // Without Auto Layout, the Auto Layout axes do not apply.
        if (!hasLayout && primaryAxisAlignItems == null && counterAxisAlignItems == null) {
            return Alignment(IrValue.Absent, IrValue.Absent)
        }
        val primary = when (primaryAxisAlignItems) {
            "MIN" -> PrimaryAlignment.START
            "CENTER" -> PrimaryAlignment.CENTER
            "MAX" -> PrimaryAlignment.END
            "SPACE_BETWEEN" -> PrimaryAlignment.SPACE_BETWEEN
            else -> null
        }
        val counter = when (counterAxisAlignItems) {
            "MIN" -> CounterAlignment.START
            "CENTER" -> CounterAlignment.CENTER
            "MAX" -> CounterAlignment.END
            else -> null
        }
        return Alignment(primary = primary.knownOrUnknown(), counter = counter.knownOrUnknown())
    }

    /**
     * Reads horizontal and vertical sizing using explicit rules, available dimensions, and the parent layout direction.
     */
    private fun resolveConstraints(
        layoutSizingHorizontal: String?,
        layoutSizingVertical: String?,
        layoutGrow: Float?,
        layoutAlign: String?,
        boundingBox: FigmaBoundingBox?,
        parentLayoutMode: String?
    ): SizingConstraints {
        val horizontal = resolveAxisRule(
            explicitSizing = layoutSizingHorizontal,
            axisLayoutMode = "HORIZONTAL",
            oppositeLayoutMode = "VERTICAL",
            layoutGrow = layoutGrow,
            layoutAlign = layoutAlign,
            dimensionDp = boundingBox?.width,
            parentLayoutMode = parentLayoutMode
        )
        val vertical = resolveAxisRule(
            explicitSizing = layoutSizingVertical,
            axisLayoutMode = "VERTICAL",
            oppositeLayoutMode = "HORIZONTAL",
            layoutGrow = layoutGrow,
            layoutAlign = layoutAlign,
            dimensionDp = boundingBox?.height,
            parentLayoutMode = parentLayoutMode
        )
        val weight = resolveLayoutWeight(layoutGrow, layoutSizingHorizontal, layoutSizingVertical, parentLayoutMode)
        return SizingConstraints(horizontal = horizontal, vertical = vertical, weight = weight)
    }

    private fun resolveLayoutWeight(
        layoutGrow: Float?,
        layoutSizingHorizontal: String?,
        layoutSizingVertical: String?,
        parentLayoutMode: String?
    ): IrValue<LayoutWeight> {
        if (parentLayoutMode == null || parentLayoutMode == "NONE") return IrValue.Absent

        val growth = getGrowth(layoutGrow)
        val isHorizontalParent = parentLayoutMode == "HORIZONTAL"
        val isVerticalParent = parentLayoutMode == "VERTICAL"

        if (growth != null && growth > 0f) {
            return IrValue.Known(LayoutWeight(IrValue.Known(growth), IrValue.Known(true)))
        }

        val isPrimaryFill = (isHorizontalParent && layoutSizingHorizontal == "FILL") ||
            (isVerticalParent && layoutSizingVertical == "FILL")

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
     * Resolves sizing for one axis from the explicit Figma rule or the available layout and dimension data.
     */
    private fun resolveAxisRule(
        explicitSizing: String?,
        axisLayoutMode: String,
        oppositeLayoutMode: String,
        layoutGrow: Float?,
        layoutAlign: String?,
        dimensionDp: Float?,
        parentLayoutMode: String?
    ): IrValue<SizingRule> {
        val isPrimaryAxis = parentLayoutMode == axisLayoutMode
        val isCounterAxis = parentLayoutMode == oppositeLayoutMode

        val growth = getGrowth(layoutGrow)
        // Bounds provide a measurement only after the rule has established fixed sizing.
        val fixedMeasure = when {
            dimensionDp == null -> IrValue.Unknown("Figma fixed dimension is missing")
            !dimensionDp.isFinite() -> IrValue.Unknown("Figma fixed dimension is non-finite ($dimensionDp)")
            dimensionDp < 0f -> IrValue.Unknown("Figma fixed dimension is negative ($dimensionDp)")
            else -> IrValue.Known(DimensionValue.Literal(dimensionDp))
        }
        val rule = when (explicitSizing) {
            "FILL" -> SizingRule.FILL()
            "HUG" -> SizingRule.HUG
            "FIXED" -> SizingRule.FIXED(fixedMeasure)
            null -> when {
                isPrimaryAxis && growth != null && growth > 0f -> SizingRule.FILL()
                isPrimaryAxis && growth == 0f -> SizingRule.FIXED(fixedMeasure)
                isCounterAxis && layoutAlign == "STRETCH" -> SizingRule.FILL()
                else -> null
            }
            else -> null
        }
        return rule.knownOrUnknown("Figma sizing rule could not be established")
    }
}

private fun getGrowth(layoutGrow: Float?) = if (layoutGrow != null && layoutGrow.isFinite() && layoutGrow >= 0f) layoutGrow else null