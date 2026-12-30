package alanna.penpot.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.design.DesignValues
import alanna.penpot.model.PenpotFill
import alanna.penpot.model.PenpotShape
import alanna.penpot.model.PenpotStroke

/**
 * Shared validation helpers for Penpot numeric values, bounds, fills, and strokes,
 * delegating provider-agnostic checks to [DesignValues].
 */
internal fun mapNonNegative(value: Float?, label: String): IrValue<Float> =
    DesignValues.mapNonNegative(value, label, "Penpot")

/**
 * Returns [value] when it is finite and non-negative, or `null` otherwise.
 */
internal fun nonNegativeOrNull(value: Float?): Float? = DesignValues.nonNegativeOrNull(value)

/**
 * Converts a shape's `selrect` (or canvas coordinate fallback) into validated [DesignBounds],
 * or `null` when coordinates or dimensions are missing, non-finite, or negative.
 */
internal fun PenpotShape.validBounds(): DesignBounds? =
    DesignValues.validBounds(
        x = selrect?.x ?: x,
        y = selrect?.y ?: y,
        width = selrect?.width ?: width,
        height = selrect?.height ?: height
    )

/**
 * Returns `true` when any fill in this list carries an embedded image fill.
 */
internal fun List<PenpotFill>.hasVisibleImage(): Boolean =
    any { it.fillImage != null && (it.fillOpacity == null || it.fillOpacity > 0f) }

/**
 * Returns `true` when any fill in this list paints visible color, gradient, or image content.
 */
internal fun List<PenpotFill>.hasVisibleFill(): Boolean = any { fill ->
    val opacity = fill.fillOpacity ?: 1f
    opacity > 0f && (fill.fillColor != null || fill.fillColorGradient != null || fill.fillImage != null)
}

/**
 * Returns `true` when this stroke has a visible style, positive opacity, a color, and at least one positive width.
 */
internal fun PenpotStroke.isVisibleStroke(): Boolean {
    if (strokeStyle.equals("none", ignoreCase = true) || strokeColor == null) return false
    if ((strokeOpacity ?: 1f) <= 0f) return false
    val widths = listOf(strokeWidth, strokeWidthTop, strokeWidthRight, strokeWidthBottom, strokeWidthLeft)
    return widths.any { (nonNegativeOrNull(it) ?: 0f) > 0f }
}

/**
 * Returns `true` when this shape carries no visible fill, stroke, shadow, clipping, or (unless ignored)
 * corner radius — mirroring `FigmaIrTransformer.isUnstyledFrame`.
 */
internal fun PenpotShape.isUnstyledFrame(ignoreCornerRadius: Boolean): Boolean {
    val clips = showContent == false
    val hasShadow = shadow.any { !it.hidden }
    val hasStroke = strokes.any { it.isVisibleStroke() }
    val hasRadius = !ignoreCornerRadius && hasPositiveCornerRadius()
    return !clips && !hasShadow && !hasStroke && !fills.hasVisibleFill() && !hasRadius
}

private fun PenpotShape.hasPositiveCornerRadius(): Boolean =
    listOf(r1, r2, r3, r4).any { (nonNegativeOrNull(it) ?: 0f) > 0f }
