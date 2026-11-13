package alanna.compose.parser

import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * Result of parsing arrangement arguments from a Compose container call (`Column` or `Row`).
 *
 * @property spacing Spacing between container children (e.g. from `Arrangement.spacedBy(...)`).
 * @property alignment Primary axis alignment (e.g. from `Arrangement.Center`, `Arrangement.SpaceBetween`).
 */
data class ParsedArrangement(
    val spacing: Spacing = Spacing.Uniform(0f),
    val alignment: PrimaryAlignment = PrimaryAlignment.START
)

/**
 * Extracts and maps Jetpack Compose `Arrangement` configurations from AST `KtCallExpression` nodes.
 */
object ComposeArrangementParser {

    /**
     * Parses the arrangement argument for a `Column` (`verticalArrangement`) or `Row` (`horizontalArrangement`).
     *
     * @param call The call expression representing the container (e.g. `Column(...)`).
     * @param argumentName Name of the arrangement parameter to look for ("verticalArrangement" or "horizontalArrangement").
     * @return [ParsedArrangement] with extracted spacing and primary alignment.
     */
    fun parse(call: KtCallExpression, argumentName: String): ParsedArrangement {
        // Find the argument in parentheses matching the parameter name (e.g. verticalArrangement = ...)
        val argument = call.valueArguments.find { arg ->
            // arg.getArgumentName() is the AST node before '=', asName?.asString() gives the clean parameter name
            arg.getArgumentName()?.asName?.asString() == argumentName
        } ?: return ParsedArrangement() // Fallback to default (0 dp, START) if parameter was omitted

        // getArgumentExpression() retrieves the value on the right-hand side of '='
        val expr = argument.getArgumentExpression() ?: return ParsedArrangement()
        return parseArrangementExpression(expr)
    }

    private fun parseArrangementExpression(expr: KtExpression): ParsedArrangement {
        // Case 1: Direct function call like spacedBy(16.dp) when statically imported
        if (expr is KtCallExpression) {
            // calleeExpression is the function identifier being invoked (e.g. "spacedBy")
            val calleeName = expr.calleeExpression?.text
            if (calleeName == "spacedBy") {
                return parseSpacedByCall(expr)
            }
        }

        // Case 2: Dot-qualified expression like Arrangement.spacedBy(...) or Arrangement.Center
        // A KtDotQualifiedExpression has receiverExpression (left) and selectorExpression (right)
        if (expr is KtDotQualifiedExpression) {
            val selector = expr.selectorExpression

            // Subcase 2A: The selector on the right is a function call: Arrangement.spacedBy(16.dp)
            if (selector is KtCallExpression && selector.calleeExpression?.text == "spacedBy") {
                return parseSpacedByCall(selector)
            }

            // Subcase 2B: The selector on the right is an alignment property constant: Arrangement.Center
            val selectorName = selector?.text
            return when (selectorName) {
                "Center" -> ParsedArrangement(alignment = PrimaryAlignment.CENTER)
                "SpaceBetween" -> ParsedArrangement(alignment = PrimaryAlignment.SPACE_BETWEEN)
                "Bottom", "End" -> ParsedArrangement(alignment = PrimaryAlignment.END)
                "Top", "Start" -> ParsedArrangement(alignment = PrimaryAlignment.START)
                else -> ParsedArrangement()
            }
        }

        // Case 3: Simple variable/constant reference when statically imported: Center or SpaceBetween
        // KtNameReferenceExpression represents an identifier used as a variable or constant reference
        if (expr is KtNameReferenceExpression) {
            return when (expr.getReferencedName()) {
                "Center" -> ParsedArrangement(alignment = PrimaryAlignment.CENTER)
                "SpaceBetween" -> ParsedArrangement(alignment = PrimaryAlignment.SPACE_BETWEEN)
                "Bottom", "End" -> ParsedArrangement(alignment = PrimaryAlignment.END)
                "Top", "Start" -> ParsedArrangement(alignment = PrimaryAlignment.START)
                else -> ParsedArrangement()
            }
        }

        return ParsedArrangement()
    }

    private fun parseSpacedByCall(call: KtCallExpression): ParsedArrangement {
        // valueArguments contains the list of arguments passed inside spacedBy(...)
        val args = call.valueArguments
        if (args.isEmpty()) return ParsedArrangement()

        // 1. Spacing resolution: check named parameter "space = ..." first
        val namedSpace = args.find { it.getArgumentName()?.asName?.asString() == "space" }
        val spacingExpr = if (namedSpace != null) {
            namedSpace.getArgumentExpression()
        } else {
            // Positional fallback: use first argument ONLY if it is unnamed (true positional argument)
            val firstArg = args.firstOrNull()
            if (firstArg != null && firstArg.getArgumentName() == null) firstArg.getArgumentExpression() else null
        }
        val spacingValueDp = extractDpValue(spacingExpr)

        // 2. Alignment resolution: check optional named parameter "alignment = ..." first
        val namedAlignment = args.find { it.getArgumentName()?.asName?.asString() == "alignment" }
        val alignmentExpr = if (namedAlignment != null) {
            namedAlignment.getArgumentExpression()
        } else {
            // Positional fallback: use second argument ONLY if it is unnamed (e.g. spacedBy(16.dp, Alignment.Center))
            val secondArg = if (args.size > 1) args[1] else null
            if (secondArg != null && secondArg.getArgumentName() == null) secondArg.getArgumentExpression() else null
        }
        // Delegate alignment parsing directly to ComposeAlignmentParser
        val primaryAlignment = ComposeAlignmentParser.parsePrimaryAlignment(alignmentExpr)

        return ParsedArrangement(
            spacing = Spacing.Uniform(spacingValueDp),
            alignment = primaryAlignment
        )
    }

    /**
     * Extracts numeric dp literal from expressions like `16.dp` or `16.5.dp`.
     */
    private fun extractDpValue(expr: KtExpression?): Float {
        if (expr == null) return 0f

        // In Kotlin, '16.dp' is an extension property call: receiver (16) + dot + selector (dp)
        // In the AST it is represented as a KtDotQualifiedExpression
        if (expr is KtDotQualifiedExpression) {
            val selectorText = expr.selectorExpression?.text
            if (selectorText == "dp") {
                // receiverExpression is the number before '.dp' (e.g. 16 or 16.5)
                val receiver = expr.receiverExpression
                return receiver.text.toFloatOrNull() ?: 0f
            }
        }

        // Direct numeric literal without .dp extension (e.g. 16 or 16f)
        if (expr is KtConstantExpression) {
            return expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull() ?: 0f
        }

        return 0f
    }
}
