package alanna.figma.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.design.DesignValues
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
internal fun mapNonNegative(value: Float?, label: String): IrValue<Float> =
    DesignValues.mapNonNegative(value, label, "Figma")

/**
 * Returns the edges of a layer's box when all its numbers can be used.
 *
 * @return The edges, or `null` when a coordinate is missing or not finite, or a size is negative.
 */
internal fun FigmaBoundingBox.validBounds(): DesignBounds? =
    DesignValues.validBounds(x = x, y = y, width = width, height = height)

/** Returns `true` when [inner] stays inside these bounds, or crosses an edge by at most [tolerancePx]. */
internal fun DesignBounds.holdsWithin(inner: DesignBounds, tolerancePx: Float): Boolean =
    inner.left >= left - tolerancePx && inner.top >= top - tolerancePx &&
        inner.right <= right + tolerancePx && inner.bottom <= bottom + tolerancePx

/** Returns `true` when the fills of a layer draw an image. A hidden image fill does not count. */
internal fun List<FigmaPaint>?.hasVisibleImage(): Boolean =
    orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
