package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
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
 * legacy `layoutGrow`, `layoutAlign = "STRETCH"`, and `absoluteBoundingBox` fallbacks)
 * into canonical [SizingConstraints] (`FILL`, `HUG`, `FIXED`) and container [Alignment].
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
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = null
        )

        is FigmaInstanceNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = null
        )

        is FigmaTextNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = SizingRule.HUG
        )

        is FigmaVectorNode -> resolveConstraints(
            layoutSizingHorizontal = node.layoutSizingHorizontal,
            layoutSizingVertical = node.layoutSizingVertical,
            layoutGrow = node.layoutGrow,
            layoutAlign = node.layoutAlign,
            boundingBox = node.absoluteBoundingBox,
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = null
        )

        else -> SizingConstraints()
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
        layoutGrow: Float,
        layoutAlign: String?,
        boundingBox: FigmaBoundingBox?,
        parentLayoutMode: String?,
        defaultIfAbsent: SizingRule?
    ): SizingConstraints {
        val horizontal = resolveAxisRule(
            explicitSizing = layoutSizingHorizontal,
            axisLayoutMode = "HORIZONTAL",
            oppositeLayoutMode = "VERTICAL",
            layoutGrow = layoutGrow,
            layoutAlign = layoutAlign,
            dimensionDp = boundingBox?.width,
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = defaultIfAbsent
        )
        val vertical = resolveAxisRule(
            explicitSizing = layoutSizingVertical,
            axisLayoutMode = "VERTICAL",
            oppositeLayoutMode = "HORIZONTAL",
            layoutGrow = layoutGrow,
            layoutAlign = layoutAlign,
            dimensionDp = boundingBox?.height,
            parentLayoutMode = parentLayoutMode,
            defaultIfAbsent = defaultIfAbsent
        )
        return SizingConstraints(horizontal = horizontal, vertical = vertical)
    }

    /**
     * Resolves sizing for one axis from the explicit Figma rule or the available layout and dimension data.
     */
    private fun resolveAxisRule(
        explicitSizing: String?,
        axisLayoutMode: String,
        oppositeLayoutMode: String,
        layoutGrow: Float,
        layoutAlign: String?,
        dimensionDp: Float?,
        parentLayoutMode: String?,
        defaultIfAbsent: SizingRule?
    ): SizingRule {
        val isPrimaryAxis = parentLayoutMode == axisLayoutMode
        val isCounterAxis = parentLayoutMode == oppositeLayoutMode

        return when (explicitSizing) {
            "FILL" -> {
                val weight = if (isPrimaryAxis && layoutGrow > 0f) layoutGrow else 1f
                SizingRule.FILL(weight = weight)
            }
            "HUG" -> SizingRule.HUG
            "FIXED" -> dimensionDp?.let { SizingRule.FIXED(it) } ?: SizingRule.HUG
            else -> {
                when {
                    isPrimaryAxis && layoutGrow > 0f -> SizingRule.FILL(weight = layoutGrow)
                    isCounterAxis && layoutAlign == "STRETCH" -> SizingRule.FILL(weight = 1f)
                    defaultIfAbsent != null -> defaultIfAbsent
                    dimensionDp != null -> SizingRule.FIXED(dimensionDp)
                    else -> SizingRule.HUG
                }
            }
        }
    }
}
