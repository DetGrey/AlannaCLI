package alanna.diff.rules

import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.compareKnown

/**
 * Pair of concrete dp measurements whose absolute delta exceeded [ValidationContext.toleranceDp].
 *
 * @property expectedDp Expected measurement in dp from Figma.
 * @property actualDp Observed measurement in dp from Compose.
 */
internal data class DpMismatch(
    val expectedDp: Float,
    val actualDp: Float
)

/**
 * Compares [expected] and [actual] dp [IrValue]s against [context]'s numerical dp tolerance.
 *
 * Returns `null` when either side is `Unknown` or `Absent` (NFR-07) or when the measurements
 * are within [ValidationContext.toleranceDp] (FR-08).
 *
 * @param expected Expected dp measurement from Figma.
 * @param actual Observed dp measurement from Compose.
 * @param context Active validation context providing the dp tolerance threshold.
 * @return A [DpMismatch] if both sides are known and exceed tolerance, or `null` otherwise.
 */
internal fun findDpMismatch(
    expected: IrValue<Float>,
    actual: IrValue<Float>,
    context: ValidationContext
): DpMismatch? {
    val (expectedDp, actualDp) = compareKnown(expected, actual) ?: return null
    if (context.isWithinTolerance(expectedDp, actualDp)) {
        return null
    }
    return DpMismatch(expectedDp = expectedDp, actualDp = actualDp)
}

/**
 * Unwraps this [DimensionValue] IR value into its underlying dp [IrValue], preserving
 * [IrValue.Unknown] and [IrValue.Absent] states cleanly.
 */
internal fun IrValue<DimensionValue>.resolveDp(): IrValue<Float> = when (this) {
    is IrValue.Known -> value.valueDp
    is IrValue.Unknown -> this
    IrValue.Absent -> IrValue.Absent
}
