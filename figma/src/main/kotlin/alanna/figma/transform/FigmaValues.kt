package alanna.figma.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType

/**
 * Maps a size, radius or padding from Figma to an IR value. The number must be finite and not negative.
 *
 * @param value Number from the Figma file, or `null` when Figma left it out.
 * @param label What the number is, used in the reason, e.g. `padding` in "Figma padding is missing".
 * @return The number as [IrValue.Known], or [IrValue.Unknown] with the reason it cannot be used.
 */
internal fun mapNonNegative(value: Float?, label: String): IrValue<Float> = when {
    value == null -> IrValue.Unknown("Figma $label is missing")
    !value.isFinite() -> IrValue.Unknown("Figma $label is non-finite ($value)")
    value < 0f -> IrValue.Unknown("Figma $label is negative ($value)")
    else -> IrValue.Known(value)
}

/**
 * Returns [value] when it is a finite number that is not negative, or `null` otherwise. Use
 * [mapNonNegative] when the reason matters.
 */
internal fun nonNegativeOrNull(value: Float?): Float? =
    if (value != null && value.isFinite() && value >= 0f) value else null

/**
 * Returns the edges of a layer's box when all its numbers can be used.
 *
 * @return The edges, or `null` when a coordinate is missing or not finite, or a size is negative.
 */
internal fun FigmaBoundingBox.validBounds(): DesignBounds? {
    val top = y ?: return null
    val validWidth = nonNegativeOrNull(width) ?: return null
    val validHeight = nonNegativeOrNull(height) ?: return null
    if (!x.isFinite() || !top.isFinite()) return null
    return DesignBounds(left = x, top = top, right = x + validWidth, bottom = top + validHeight)
}

/** Returns `true` when [inner] stays inside these bounds, or crosses an edge by at most [tolerancePx]. */
internal fun DesignBounds.holdsWithin(inner: DesignBounds, tolerancePx: Float): Boolean =
    inner.left >= left - tolerancePx && inner.top >= top - tolerancePx &&
        inner.right <= right + tolerancePx && inner.bottom <= bottom + tolerancePx

/** Returns `true` when the fills of a layer draw an image. A hidden image fill does not count. */
internal fun List<FigmaPaint>?.hasVisibleImage(): Boolean =
    orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
