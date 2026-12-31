package alanna.figma.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

private const val QUARTER_TURN: Double = PI / 2

/** Smallest tilt that is corrected. Figma can export a rotation of almost 0 for a layer that is not rotated. */
private const val MIN_TILT: Double = PI / 1800

/**
 * Largest tilt that is corrected. At 45 degrees every rectangle has a square box, so its size cannot be found, and
 * close to it a small rounding in the box gives a large error in the size.
 */
private const val MAX_TILT: Double = PI / 6

/**
 * Gives tilted layers the size they have before they are turned. Figma's `absoluteBoundingBox` is the upright box
 * around the turned layer, so a 32 x 32dp layer turned 2 degrees is reported as 33.1 x 33.1dp, while the code says
 * `Modifier.size(32.dp).rotate(2f)`. The corrected box keeps its centre.
 *
 * A layer turns with its parents, so their rotations are added together. A quarter turn is not a tilt: the upright
 * box then already has the size that is seen on the screen. A layer tilted more than [MAX_TILT] keeps its box.
 *
 * @param parentRotation Rotation of all the parents together, in radians.
 * @return This layer and its children with corrected boxes.
 */
internal fun FigmaNode.withUntiltedBounds(parentRotation: Double = 0.0): FigmaNode {
    val total = parentRotation + ((this as? FigmaSizedNode)?.rotation ?: 0f)
    return when (this) {
        is FigmaFrameNode -> copy(
            absoluteBoundingBox = absoluteBoundingBox?.untilted(total),
            children = children.map { it.withUntiltedBounds(total) }
        )
        is FigmaInstanceNode -> copy(
            absoluteBoundingBox = absoluteBoundingBox?.untilted(total),
            children = children.map { it.withUntiltedBounds(total) }
        )
        is FigmaTextNode -> copy(absoluteBoundingBox = absoluteBoundingBox?.untilted(total))
        is FigmaVectorNode -> copy(absoluteBoundingBox = absoluteBoundingBox?.untilted(total))
        is FigmaUnknownNode -> copy(children = children.map { it.withUntiltedBounds(total) })
    }
}

/**
 * Finds the size of a layer from the box around it. A `w` x `h` layer turned by the angle `a` has a box that is
 * `w * cos(a) + h * sin(a)` wide and `w * sin(a) + h * cos(a)` high, which is solved for `w` and `h`.
 *
 * @param rotation Rotation of the layer in radians.
 * @return The box in the layer's own size, or this box when the layer is not tilted or its size cannot be found.
 */
private fun FigmaBoundingBox.untilted(rotation: Double): FigmaBoundingBox {
    val tilt = abs(rotation - round(rotation / QUARTER_TURN) * QUARTER_TURN)
    if (tilt !in MIN_TILT..MAX_TILT) return this
    val boxWidth = width?.toDouble() ?: return this
    val boxHeight = height?.toDouble() ?: return this
    val cosine = cos(tilt)
    val sine = sin(tilt)
    val divisor = cosine * cosine - sine * sine
    val ownWidth = (boxWidth * cosine - boxHeight * sine) / divisor
    val ownHeight = (boxHeight * cosine - boxWidth * sine) / divisor
    // A box that no rectangle with this rotation can have, e.g. around a curved drawing.
    if (ownWidth < 0.0 || ownHeight < 0.0) return this
    return copy(
        x = (x + (boxWidth - ownWidth) / 2).toFloat(),
        y = y?.let { (it + (boxHeight - ownHeight) / 2).toFloat() },
        width = ownWidth.toFloat(),
        height = ownHeight.toFloat()
    )
}
