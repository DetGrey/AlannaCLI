package alanna.compose.parser.values

import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * A colour with replaced channels, e.g. `Palette.Blue.copy(alpha = 0.5f)`. Only the alpha channel can be
 * compared, so this is the one place that decides which copies are readable.
 *
 * @property base Colour before the copy, e.g. `Palette.Blue`.
 * @property alpha New alpha in `0f..1f`, absent for `.copy()`, or unknown when it cannot be read.
 * @property changesOtherChannels Whether the copy sets more than alpha, e.g. `.copy(red = 1f)`.
 */
internal class ColorCopy private constructor(
    val base: KtExpression,
    val alpha: IrValue<Float>,
    val changesOtherChannels: Boolean
) {

    /**
     * Applies the new alpha to the value of [base].
     *
     * @param color Value read from [base], e.g. `#FF0000FF`.
     * @param withAlpha Replaces the alpha of a colour.
     * @return The changed colour, [color] itself for `.copy()`, or `null` when the copy cannot be read.
     */
    fun <T : Any> applyAlpha(color: T, withAlpha: (T, Float) -> T): T? = when (alpha) {
        is IrValue.Absent -> color
        is IrValue.Known -> withAlpha(color, alpha.value)
        is IrValue.Unknown -> null
    }

    companion object {
        /** Why a copy such as `.copy(red = 1f)` leaves the colour unknown. */
        const val OTHER_CHANNELS_REASON = "Color copy changes channels other than alpha"

        /**
         * Parses [expression] as a colour copy, e.g. `Palette.Blue.copy(alpha = 0.5f)`.
         *
         * @param expression Colour expression, with or without parentheses.
         * @param localDeclarations Named values visible at the expression, used to read the alpha.
         * @return The copy, or `null` when [expression] is no `.copy(...)` call.
         */
        fun parse(expression: KtExpression, localDeclarations: Map<String, KtExpression> = emptyMap()): ColorCopy? {
            val qualified = KtPsiUtil.deparenthesize(expression) as? KtDotQualifiedExpression ?: return null
            val call = PsiExpressionUtils.extractCallExpression(qualified.selectorExpression) ?: return null
            if (PsiExpressionUtils.extractIdentifierName(call) != "copy") return null
            val base = qualified.receiverExpression
            if (call.valueArguments.isEmpty()) return ColorCopy(base, IrValue.Absent, changesOtherChannels = false)

            // Color.copy takes alpha as its first positional argument.
            val argument = call.valueArguments.singleOrNull()
            if (argument == null || PsiExpressionUtils.extractArgumentName(argument) !in setOf(null, "alpha")) {
                return ColorCopy(base, IrValue.Unknown(OTHER_CHANNELS_REASON), changesOtherChannels = true)
            }
            val alpha = ComposeValueParser.extractFloat(argument.getArgumentExpression(), localDeclarations)
                ?.takeIf { it in 0f..1f }
            return ColorCopy(
                base, alpha.knownOrUnknown("Color alpha override could not be evaluated"), changesOtherChannels = false
            )
        }
    }
}
