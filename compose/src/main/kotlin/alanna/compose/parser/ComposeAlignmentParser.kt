package alanna.compose.parser

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.PrimaryAlignment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Extracts and maps Jetpack Compose `Alignment` configurations from AST `KtCallExpression` nodes.
 */
object ComposeAlignmentParser {

    /**
     * Parses the counter-axis alignment argument for a `Column` (`horizontalAlignment`)
     * or a `Row` (`verticalAlignment`).
     *
     * @param call The container call expression.
     * @param argumentName Name of the parameter ("horizontalAlignment" or "verticalAlignment").
     * @return [CounterAlignment] mapped from the argument or [CounterAlignment.START] as default.
     */
    fun parseCounterAlignment(call: KtCallExpression, argumentName: String): CounterAlignment {
        val defaultAlignment = CounterAlignment.START

        val expr = PsiExpressionUtils.findArgumentExpression(call, argumentName)
            ?: return defaultAlignment
        val name = extractAlignmentName(expr)

        return when (name) {
            "Center", "CenterHorizontally", "CenterVertically" -> CounterAlignment.CENTER
            "End", "Bottom" -> CounterAlignment.END
            "Start", "Top" -> CounterAlignment.START
            else -> defaultAlignment
        }
    }

    /**
     * Parses the `contentAlignment` parameter for a `Box` container.
     *
     * @param call The Box call expression.
     * @return [Alignment] containing both primary and counter axis alignments.
     */
    fun parseBoxContentAlignment(call: KtCallExpression): Alignment {
        val defaultAlignment = Alignment(
            primary = PrimaryAlignment.START,
            counter = CounterAlignment.START
        )

        val expr = PsiExpressionUtils.findArgumentExpression(call, "contentAlignment")
            ?: return defaultAlignment
        val name = extractAlignmentName(expr)

        // Maps explicit 2D Compose Alignment constants to primary (vertical) and counter (horizontal) axes
        return when (name) {
            "TopStart" -> Alignment(primary = PrimaryAlignment.START, counter = CounterAlignment.START)
            "TopCenter" -> Alignment(primary = PrimaryAlignment.START, counter = CounterAlignment.CENTER)
            "TopEnd" -> Alignment(primary = PrimaryAlignment.START, counter = CounterAlignment.END)
            "CenterStart" -> Alignment(primary = PrimaryAlignment.CENTER, counter = CounterAlignment.START)
            "Center" -> Alignment(primary = PrimaryAlignment.CENTER, counter = CounterAlignment.CENTER)
            "CenterEnd" -> Alignment(primary = PrimaryAlignment.CENTER, counter = CounterAlignment.END)
            "BottomStart" -> Alignment(primary = PrimaryAlignment.END, counter = CounterAlignment.START)
            "BottomCenter" -> Alignment(primary = PrimaryAlignment.END, counter = CounterAlignment.CENTER)
            "BottomEnd" -> Alignment(primary = PrimaryAlignment.END, counter = CounterAlignment.END)
            else -> defaultAlignment
        }
    }

    /**
     * Parses a primary alignment expression (e.g. within `Arrangement.spacedBy(..., alignment)`).
     *
     * @param expr The alignment expression, or null if omitted.
     * @return [PrimaryAlignment] mapped from the expression or [PrimaryAlignment.START] as default.
     */
    fun parsePrimaryAlignment(expr: KtExpression?): PrimaryAlignment =
        parseKnownPrimaryAlignment(expr) ?: PrimaryAlignment.START

    internal fun parseKnownPrimaryAlignment(expr: KtExpression?): PrimaryAlignment? {
        if (expr == null) return null
        val name = extractAlignmentName(expr)
        return when (name) {
            "Center", "CenterHorizontally", "CenterVertically" -> PrimaryAlignment.CENTER
            "Bottom", "End" -> PrimaryAlignment.END
            "Top", "Start" -> PrimaryAlignment.START
            else -> null
        }
    }

    /**
     * Extracts the simple identifier name from an alignment expression using unified AST unpacking.
     */
    private fun extractAlignmentName(expr: KtExpression): String =
        PsiExpressionUtils.unpackName(expr).orEmpty()
}
