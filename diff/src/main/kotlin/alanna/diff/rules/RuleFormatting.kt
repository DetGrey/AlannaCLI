package alanna.diff.rules

import java.util.Locale

/**
 * Formats a dp measurement for rule diagnostics using invariant [Locale.ROOT] decimal formatting,
 * stripping redundant trailing zeros while normalizing `-0.0` to `0dp`.
 *
 * @param value Measurement in density-independent pixels (dp).
 * @return Readable dp string (for example `"16dp"` or `"8.5dp"`).
 */
internal fun formatDp(value: Float): String {
    val normalized = if (value == 0f) 0f else value
    val formatted = String.format(Locale.ROOT, "%.2f", normalized)
        .trimEnd('0')
        .trimEnd('.')
    return "${formatted}dp"
}
