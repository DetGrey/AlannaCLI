package alanna.diff.rules

import java.util.Locale

/**
 * Formats a floating-point number using invariant [Locale.ROOT] decimal formatting,
 * stripping redundant trailing zeros while normalizing `-0.0` to `0`.
 *
 * @param value Numeric value to format.
 * @return Formatted decimal string without unit suffix (for example `"16"` or `"1.78"`).
 */
internal fun formatDecimal(value: Float): String {
    val normalized = if (value == 0f) 0f else value
    return String.format(Locale.ROOT, "%.2f", normalized)
        .trimEnd('0')
        .trimEnd('.')
}

/**
 * Formats a dp measurement for rule diagnostics using invariant [Locale.ROOT] decimal formatting,
 * stripping redundant trailing zeros while normalizing `-0.0` to `0dp`.
 *
 * @param value Measurement in density-independent pixels (dp).
 * @return Readable dp string (for example `"16dp"` or `"8.5dp"`).
 */
internal fun formatDp(value: Float): String = "${formatDecimal(value)}dp"
