package alanna.diff.shared

import alanna.core.ir.IrValue

/**
 * Explicit outcome of comparing a Figma [IrValue] against a Compose [IrValue] (NFR-07).
 *
 * Guarantees that any [IrValue.Unknown] on either side (including Figma containers without
 * Auto Layout) produces [Skipped] rather than a false-positive mismatch.
 */
sealed interface IrValueComparison<out T : Any> {

    /**
     * Both Figma and Compose provide concrete known values ready for symbolic or tolerance comparison.
     */
    data class BothKnown<T : Any>(
        val figma: T,
        val compose: T
    ) : IrValueComparison<T>

    /**
     * Neither side specifies the property; no discrepancy exists.
     */
    data object BothAbsent : IrValueComparison<Nothing>

    /**
     * One side has a concrete [IrValue.Known] value while the other side is confirmed [IrValue.Absent].
     * Individual validation rules decide whether absence represents an implicit default or a violation.
     */
    data class PresenceMismatch<T : Any>(
        val figma: IrValue<T>,
        val compose: IrValue<T>
    ) : IrValueComparison<T>

    /**
     * Comparison is silently skipped because at least one side is [IrValue.Unknown] (NFR-07).
     *
     * @property reason Diagnostic explanation of why the value could not be compared.
     */
    data class Skipped(
        val reason: String
    ) : IrValueComparison<Nothing>
}

/**
 * Compares two 3-state [IrValue] instances according to Alanna's zero-false-positive policy (NFR-07).
 *
 * - If either [figma] or [compose] is [IrValue.Unknown], returns [IrValueComparison.Skipped].
 * - If both are [IrValue.Known], returns [IrValueComparison.BothKnown].
 * - If both are [IrValue.Absent], returns [IrValueComparison.BothAbsent].
 * - If one is [IrValue.Known] and the other is [IrValue.Absent], returns [IrValueComparison.PresenceMismatch].
 *
 * @param figma Value extracted from the Figma IR node.
 * @param compose Value extracted from the Compose IR node.
 * @return A typed [IrValueComparison] representing the exact comparison state.
 */
fun <T : Any> compareIrValue(
    figma: IrValue<T>,
    compose: IrValue<T>
): IrValueComparison<T> {
    if (figma is IrValue.Unknown) {
        return IrValueComparison.Skipped(figma.reason ?: "Design value is unknown")
    }
    if (compose is IrValue.Unknown) {
        return IrValueComparison.Skipped(compose.reason ?: "Compose value is unknown")
    }

    return when (figma) {
        is IrValue.Known if compose is IrValue.Known ->
            IrValueComparison.BothKnown(figma = figma.value, compose = compose.value)

        is IrValue.Absent if compose is IrValue.Absent ->
            IrValueComparison.BothAbsent

        else -> IrValueComparison.PresenceMismatch(figma = figma, compose = compose)
    }
}

/**
 * Compares [figma] and [compose], returning [IrValueComparison.BothKnown] only when both sides
 * carry known values and `null` otherwise (silently skipping `Unknown` and `Absent` states per NFR-07).
 *
 * @param figma Value extracted from the Figma IR node.
 * @param compose Value extracted from the Compose IR node.
 * @return [IrValueComparison.BothKnown] pair if both values are known, or `null` otherwise.
 */
fun <T : Any> compareKnown(
    figma: IrValue<T>,
    compose: IrValue<T>
): IrValueComparison.BothKnown<T>? =
    compareIrValue(figma, compose) as? IrValueComparison.BothKnown
