package alanna.compose.parser.values

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Reads Jetpack Compose `Alignment` arguments and maps them to IR axes.
 */
object ComposeAlignmentParser {
    private const val ALIGNMENT_OWNER = "androidx.compose.ui.Alignment"

    /**
     * Parses the counter-axis alignment of a column, row, lazy list, or flow layout.
     *
     * @param call The container call expression.
     * @param argumentName The Compose parameter to look for, such as `horizontalAlignment`.
     * @param positionalIndex The zero-based argument position, if supported by the caller.
     * @param declarations Named values visible at the call, so an alignment passed as a parameter can be read.
     * @return The parsed alignment, [CounterAlignment.START] when omitted, or unknown when unreadable.
     */
    fun parseCounterAlignment(
        call: KtCallExpression,
        argumentName: String,
        positionalIndex: Int? = null,
        declarations: Map<String, KtExpression>
    ): IrValue<CounterAlignment> {
        val argument = PsiExpressionUtils.findArgument(call, argumentName, positionalIndex)
            ?: return IrValue.Known(CounterAlignment.START)
        // Column aligns items horizontally. Row aligns them vertically.
        val axis = if (argumentName.endsWith("horizontalAlignment", ignoreCase = true)) {
            LayoutDirection.HORIZONTAL
        } else {
            LayoutDirection.VERTICAL
        }
        val alignment = parseAxisAlignment(argument.getArgumentExpression(), axis, declarations)
        return alignment?.let { IrValue.Known(it) }
            ?: IrValue.Unknown("Unknown $argumentName counter alignment")
    }

    /**
     * Parses the `contentAlignment` parameter for a `Box` container.
     *
     * @param call The Box call expression.
     * @param declarations Named values visible at the call, so an alignment passed as a parameter can be read.
     * @return [Alignment] containing the vertical primary axis and horizontal counter axis.
     * An omitted argument uses `TopStart`. An unreadable argument leaves both axes unknown.
     */
    fun parseBoxContentAlignment(call: KtCallExpression, declarations: Map<String, KtExpression>): Alignment {
        val argument = PsiExpressionUtils.findArgument(call, "contentAlignment", positionalIndex = 1)
            ?: return Alignment()
        // In BottomEnd, Bottom places the child vertically and End places it horizontally.
        val name = PsiExpressionUtils.resolveConstantName(argument.getArgumentExpression(), ALIGNMENT_OWNER, declarations)
        val axes = when (name) {
            "TopStart" -> PrimaryAlignment.START to CounterAlignment.START
            "TopCenter" -> PrimaryAlignment.START to CounterAlignment.CENTER
            "TopEnd" -> PrimaryAlignment.START to CounterAlignment.END
            "CenterStart" -> PrimaryAlignment.CENTER to CounterAlignment.START
            "Center" -> PrimaryAlignment.CENTER to CounterAlignment.CENTER
            "CenterEnd" -> PrimaryAlignment.CENTER to CounterAlignment.END
            "BottomStart" -> PrimaryAlignment.END to CounterAlignment.START
            "BottomCenter" -> PrimaryAlignment.END to CounterAlignment.CENTER
            "BottomEnd" -> PrimaryAlignment.END to CounterAlignment.END
            else -> return Alignment(
                primary = IrValue.Unknown("Unknown Box primary alignment"),
                counter = IrValue.Unknown("Unknown Box counter alignment")
            )
        }
        return Alignment(primary = IrValue.Known(axes.first), counter = IrValue.Known(axes.second))
    }

    /**
     * Reads a one-axis alignment such as `Alignment.Bottom` in `Arrangement.spacedBy(8.dp, Alignment.Bottom)`.
     *
     * @param expression The alignment expression, or null if omitted.
     * @param axis The horizontal or vertical axis the value must apply to.
     * @param declarations Named values visible at the call, so an alignment passed as a parameter can be read.
     * @return The matching alignment, or null when the expression cannot be read for this axis.
     */
    internal fun parseAxisAlignment(
        expression: KtExpression?,
        axis: LayoutDirection,
        declarations: Map<String, KtExpression>
    ): CounterAlignment? {
        val name = PsiExpressionUtils.resolveConstantName(expression, ALIGNMENT_OWNER, declarations)
        return when (axis) {
            LayoutDirection.HORIZONTAL -> when (name) {
                "Start" -> CounterAlignment.START
                "CenterHorizontally" -> CounterAlignment.CENTER
                "End" -> CounterAlignment.END
                else -> null
            }
            LayoutDirection.VERTICAL -> when (name) {
                "Top" -> CounterAlignment.START
                "CenterVertically" -> CounterAlignment.CENTER
                "Bottom" -> CounterAlignment.END
                else -> null
            }
            LayoutDirection.STACK -> null
        }
    }
}
