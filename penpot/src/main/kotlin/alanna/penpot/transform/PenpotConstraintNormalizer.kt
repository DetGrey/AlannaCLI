package alanna.penpot.transform

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutWeight
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.map
import alanna.penpot.model.PenpotAlignItems
import alanna.penpot.model.PenpotFlexDir
import alanna.penpot.model.PenpotGrowType
import alanna.penpot.model.PenpotItemSizing
import alanna.penpot.model.PenpotJustifyContent
import alanna.penpot.model.PenpotShape
import alanna.penpot.model.PenpotShapeType

/**
 * Translates Penpot Flex sizing (`layoutItemHSizing`, `layoutItemVSizing`, min/max bounds)
 * and container alignment (`layoutJustifyContent`, `layoutAlignItems`) into canonical IR.
 */
object PenpotConstraintNormalizer {

    private const val TOKEN_KEY_WIDTH: String = "width"
    private const val TOKEN_KEY_HEIGHT: String = "height"

    /**
     * Resolves canonical [SizingConstraints] for [shape] inside a parent with [parentFlexDir].
     *
     * @param shape Penpot shape carrying item sizing, min/max bounds, and `selrect` dimensions.
     * @param parentFlexDir Flex direction of the enclosing parent container, or `null` at root/non-Flex.
     * @return Normalized [SizingConstraints] for horizontal, vertical, weight, and min/max bounds.
     */
    fun normalizeConstraints(
        shape: PenpotShape,
        parentFlexDir: PenpotFlexDir? = null
    ): SizingConstraints {
        val bounds = shape.validBounds()
        val effectiveHSizing = shape.itemHSizing ?: defaultTextSizing(shape, isHorizontal = true)
        val effectiveVSizing = shape.itemVSizing ?: defaultTextSizing(shape, isHorizontal = false)
        val horizontal = resolveAxisRule(effectiveHSizing, bounds?.width, shape.appliedTokens[TOKEN_KEY_WIDTH])
        val vertical = resolveAxisRule(effectiveVSizing, bounds?.height, shape.appliedTokens[TOKEN_KEY_HEIGHT])
        val weight = resolveLayoutWeight(shape.itemHSizing, shape.itemVSizing, parentFlexDir)
        return SizingConstraints(
            horizontal = horizontal,
            vertical = vertical,
            weight = weight,
            minWidth = mapOptionalBound(shape.layoutItemMinW),
            maxWidth = mapOptionalBound(shape.layoutItemMaxW),
            minHeight = mapOptionalBound(shape.layoutItemMinH),
            maxHeight = mapOptionalBound(shape.layoutItemMaxH)
        )
    }

    /**
     * Maps Penpot Flex alignment tokens (`layoutJustifyContent` and `layoutAlignItems`) to canonical [Alignment].
     *
     * @param justifyContent Main-axis alignment token, or `null` when omitted.
     * @param alignItems Cross-axis alignment token, or `null` when omitted.
     * @param hasFlexLayout Whether the enclosing container has an active Flex layout direction.
     * @return Canonical [Alignment] with independent [IrValue] entries per axis.
     */
    fun normalizeAlignment(
        justifyContent: PenpotJustifyContent?,
        alignItems: PenpotAlignItems?,
        hasFlexLayout: Boolean
    ): Alignment {
        if (!hasFlexLayout && justifyContent == null && alignItems == null) {
            return Alignment(IrValue.Absent, IrValue.Absent)
        }
        val primaryToken = justifyContent ?: if (hasFlexLayout) PenpotJustifyContent.START else null
        val counterToken = alignItems ?: if (hasFlexLayout) PenpotAlignItems.START else null

        val primary = when (primaryToken) {
            PenpotJustifyContent.START -> PrimaryAlignment.START
            PenpotJustifyContent.CENTER -> PrimaryAlignment.CENTER
            PenpotJustifyContent.END -> PrimaryAlignment.END
            PenpotJustifyContent.SPACE_BETWEEN -> PrimaryAlignment.SPACE_BETWEEN
            PenpotJustifyContent.SPACE_AROUND -> PrimaryAlignment.SPACE_AROUND
            PenpotJustifyContent.SPACE_EVENLY -> PrimaryAlignment.SPACE_EVENLY
            PenpotJustifyContent.STRETCH, PenpotJustifyContent.UNKNOWN, null -> null
        }
        val counter = when (counterToken) {
            PenpotAlignItems.START -> CounterAlignment.START
            PenpotAlignItems.CENTER -> CounterAlignment.CENTER
            PenpotAlignItems.END -> CounterAlignment.END
            PenpotAlignItems.STRETCH, PenpotAlignItems.UNKNOWN, null -> null
        }
        return Alignment(
            primary = primary.knownOrUnknown("Penpot primary alignment could not be established"),
            counter = counter.knownOrUnknown("Penpot counter alignment could not be established")
        )
    }

    private fun defaultTextSizing(shape: PenpotShape, isHorizontal: Boolean): PenpotItemSizing? {
        if (shape.shapeType != PenpotShapeType.TEXT) return null
        return when (shape.textGrowType) {
            PenpotGrowType.AUTO_WIDTH -> PenpotItemSizing.AUTO
            PenpotGrowType.AUTO_HEIGHT -> if (isHorizontal) null else PenpotItemSizing.AUTO
            PenpotGrowType.FIXED, PenpotGrowType.UNKNOWN, null -> null
        }
    }

    private fun resolveAxisRule(
        sizing: PenpotItemSizing?,
        dimensionDp: Float?,
        dimensionTokenName: String? = null
    ): IrValue<SizingRule> {
        val fixedMeasure = mapNonNegative(dimensionDp, "fixed dimension").map { dp ->
            buildDimensionValue(dp, dimensionTokenName)
        }
        val rule = when (sizing) {
            PenpotItemSizing.FILL -> SizingRule.FILL()
            PenpotItemSizing.AUTO -> SizingRule.HUG
            PenpotItemSizing.FIX -> SizingRule.FIXED(fixedMeasure)
            // Shapes outside Flex containers omit layoutItemHSizing/VSizing and carry fixed canvas bounds.
            null -> if (dimensionDp != null) SizingRule.FIXED(fixedMeasure) else null
            PenpotItemSizing.UNKNOWN -> null
        }
        return rule.knownOrUnknown("Penpot sizing rule could not be established")
    }

    private fun buildDimensionValue(dp: Float, tokenName: String?): DimensionValue {
        val trimmed = tokenName?.trim()
        return if (!trimmed.isNullOrEmpty()) {
            DimensionValue.TokenRef(name = trimmed, resolvedDp = IrValue.Known(dp))
        } else {
            DimensionValue.Literal(dp)
        }
    }

    private fun resolveLayoutWeight(
        hSizing: PenpotItemSizing?,
        vSizing: PenpotItemSizing?,
        parentFlexDir: PenpotFlexDir?
    ): IrValue<LayoutWeight> {
        if (parentFlexDir == null) return IrValue.Absent
        val isPrimaryFill = (parentFlexDir.isHorizontal && hSizing == PenpotItemSizing.FILL) ||
            (parentFlexDir.isVertical && vSizing == PenpotItemSizing.FILL)
        return if (isPrimaryFill) {
            IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
        } else {
            IrValue.Absent
        }
    }

    private fun mapOptionalBound(value: Float?): IrValue<DimensionValue> {
        val valid = nonNegativeOrNull(value) ?: return IrValue.Absent
        return IrValue.Known(DimensionValue.Literal(valid))
    }
}
