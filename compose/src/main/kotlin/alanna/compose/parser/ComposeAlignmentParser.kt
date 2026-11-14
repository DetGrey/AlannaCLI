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

        return when {
            name.contains("Center") -> CounterAlignment.CENTER
            name.contains("End") || name.contains("Bottom") -> CounterAlignment.END
            name.contains("Start") || name.contains("Top") -> CounterAlignment.START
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

        // Box alignment combines vertical (primary) and horizontal (counter) axes:
        val primary = when {
            name.startsWith("Bottom") -> PrimaryAlignment.END
            name.startsWith("Center") -> PrimaryAlignment.CENTER
            name.startsWith("Top") -> PrimaryAlignment.START
            else -> defaultAlignment.primary
        }

        val counter = when {
            name.endsWith("End") -> CounterAlignment.END
            name.endsWith("Center") -> CounterAlignment.CENTER
            name.endsWith("Start") -> CounterAlignment.START
            else -> defaultAlignment.counter
        }

        return Alignment(primary = primary, counter = counter)
    }

    /**
     * Parses a primary alignment expression (e.g. within `Arrangement.spacedBy(..., alignment)`).
     *
     * @param expr The alignment expression, or null if omitted.
     * @return [PrimaryAlignment] mapped from the expression or [PrimaryAlignment.START] as default.
     */
    fun parsePrimaryAlignment(expr: KtExpression?): PrimaryAlignment {
        if (expr == null) return PrimaryAlignment.START
        val name = extractAlignmentName(expr)
        return when {
            name.contains("Center") -> PrimaryAlignment.CENTER
            name.contains("Bottom") || name.contains("End") -> PrimaryAlignment.END
            else -> PrimaryAlignment.START
        }
    }

    /**
     * Extracts the simple identifier name from an alignment expression using unified AST unpacking.
     */
    private fun extractAlignmentName(expr: KtExpression): String =
        PsiExpressionUtils.unpackName(expr).orEmpty()
}
