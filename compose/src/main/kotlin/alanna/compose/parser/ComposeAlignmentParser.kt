package alanna.compose.parser

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.PrimaryAlignment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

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

        // Search call arguments in parentheses for the specified parameter (e.g. horizontalAlignment = ...)
        val argument = call.valueArguments.find { arg ->
            // arg.getArgumentName() is the AST node before '=', asName?.asString() extracts the clean parameter name
            arg.getArgumentName()?.asName?.asString() == argumentName
        } ?: return defaultAlignment // Fallback to START alignment if parameter was omitted

        // getArgumentExpression() returns the value on the right-hand side of '='
        val expr = argument.getArgumentExpression() ?: return defaultAlignment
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

        val argument = call.valueArguments.find { arg ->
            arg.getArgumentName()?.asName?.asString() == "contentAlignment"
        } ?: return defaultAlignment

        // Retrieve the alignment expression assigned to contentAlignment (e.g. Alignment.Center)
        val expr = argument.getArgumentExpression() ?: return defaultAlignment
        val name = extractAlignmentName(expr)

        // Box alignment combines vertical (primary) and horizontal (counter) axes:
        // Primary axis (vertical) is determined by the alignment name prefix (Top / Center / Bottom)
        val primary = when {
            name.startsWith("Bottom") -> PrimaryAlignment.END
            name.startsWith("Center") -> PrimaryAlignment.CENTER
            name.startsWith("Top") -> PrimaryAlignment.START
            else -> defaultAlignment.primary
        }

        // Counter axis (horizontal) is determined by the alignment name suffix (Start / Center / End)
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
     * Extracts the simple identifier name from an alignment expression.
     */
    private fun extractAlignmentName(expr: KtExpression): String {
        // Dot-qualified expression: receiverExpression.selectorExpression (e.g. Alignment.CenterHorizontally)
        // selectorExpression is the identifier on the right-hand side of the dot
        if (expr is KtDotQualifiedExpression) {
            return expr.selectorExpression?.text.orEmpty()
        }
        // Identifier reference when statically imported: e.g. CenterHorizontally or Top
        // KtNameReferenceExpression represents a simple variable, property, or enum constant reference
        if (expr is KtNameReferenceExpression) {
            return expr.getReferencedName()
        }
        // Fallback to the raw AST text representation
        return expr.text
    }
}
