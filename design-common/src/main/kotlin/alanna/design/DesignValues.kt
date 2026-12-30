package alanna.design

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.StyleProperties
import kotlin.math.abs

/**
 * Shared numeric validation, geometry, and icon-tint helpers reused across design providers
 * (`:figma`, `:penpot`, etc.) so provider-agnostic normalization rules live in one place.
 */
object DesignValues {

    /** Maximum width/height delta (in dp/px) for treating an ellipse/circle shape as circular. */
    const val CIRCLE_TOLERANCE_DP: Float = 0.9f

    /**
     * Maps a size, radius, or padding from [providerName] to an IR value.
     * The number must be finite and non-negative.
     *
     * @param value Raw numeric measurement, or `null` when omitted.
     * @param label Human-readable field label (for example `"padding"` or `"font size"`).
     * @param providerName Design provider display name (for example `"Figma"` or `"Penpot"`).
     * @return [IrValue.Known] when valid, or [IrValue.Unknown] with an actionable reason.
     */
    fun mapNonNegative(value: Float?, label: String, providerName: String): IrValue<Float> = when {
        value == null -> IrValue.Unknown("$providerName $label is missing")
        !value.isFinite() -> IrValue.Unknown("$providerName $label is non-finite ($value)")
        value < 0f -> IrValue.Unknown("$providerName $label is negative ($value)")
        else -> IrValue.Known(value)
    }

    /**
     * Returns [value] when it is finite and non-negative, or `null` otherwise.
     */
    fun nonNegativeOrNull(value: Float?): Float? =
        if (value != null && value.isFinite() && value >= 0f) value else null

    /**
     * Returns [value] when it is finite, or `null` otherwise.
     */
    fun finiteOrNull(value: Float?): Float? =
        if (value != null && value.isFinite()) value else null

    /**
     * Builds validated [DesignBounds] from raw canvas coordinates and dimensions,
     * returning `null` if any coordinate is missing/non-finite or any dimension is negative.
     */
    fun validBounds(x: Float?, y: Float?, width: Float?, height: Float?): DesignBounds? {
        val left = finiteOrNull(x) ?: return null
        val top = finiteOrNull(y) ?: return null
        val validWidth = nonNegativeOrNull(width) ?: return null
        val validHeight = nonNegativeOrNull(height) ?: return null
        return DesignBounds(left = left, top = top, right = left + validWidth, bottom = top + validHeight)
    }

    /**
     * Returns `true` when [width] and [height] are valid and equal within [toleranceDp],
     * indicating a circular shape (corresponding to Compose `CircleShape`).
     */
    fun isCircularSize(width: Float?, height: Float?, toleranceDp: Float = CIRCLE_TOLERANCE_DP): Boolean {
        val w = nonNegativeOrNull(width) ?: return false
        val h = nonNegativeOrNull(height) ?: return false
        return abs(w - h) <= toleranceDp
    }

    /**
     * Promotes an icon leaf's solid fill from [StyleProperties.background] into `LeafNode.tint`
     * so design icon colors align 1:1 with Compose `Icon(..., tint = ...)`.
     *
     * @param kind Semantic leaf kind of the node.
     * @param style Extracted style properties for the node.
     * @param providerName Design provider display name used in unknown-reason messages.
     * @return Pair of resolved icon tint and remaining container [StyleProperties].
     */
    fun extractLeafTintAndStyle(
        kind: LeafKind,
        style: StyleProperties,
        providerName: String
    ): Pair<IrValue<ColorValue>, StyleProperties> {
        if (kind != LeafKind.ICON) {
            return IrValue.Absent to style
        }
        val tint: IrValue<ColorValue> = when (val bg = style.background) {
            is IrValue.Known -> when (val paint = bg.value) {
                is BackgroundStyle.Solid -> IrValue.Known(paint.color)
                is BackgroundStyle.Gradient -> IrValue.Unknown("$providerName icon fill is not a readable solid color")
            }
            is IrValue.Unknown -> bg
            IrValue.Absent -> IrValue.Absent
        }
        return tint to style.copy(background = IrValue.Absent)
    }
}
