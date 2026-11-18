package alanna.compose.parser

import alanna.core.ir.DimensionValue
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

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
        val expr = PsiExpressionUtils.findArgumentExpression(call, argumentName)
            ?: return ParsedArrangement()
        return parseArrangementExpression(expr)
    }

    private fun parseArrangementExpression(expr: KtExpression): ParsedArrangement {
        // Case 1: spacedBy(...) call (either direct or dot-qualified like Arrangement.spacedBy(...))
        val call = PsiExpressionUtils.unpackCall(expr)
        if (call != null && PsiExpressionUtils.unpackName(call) == "spacedBy") {
            return parseSpacedByCall(call)
        }

        // Case 2: Alignment property constant (e.g. Center, Arrangement.Center, or fully-qualified)
        return when (PsiExpressionUtils.unpackName(expr)) {
            "Center" -> ParsedArrangement(alignment = PrimaryAlignment.CENTER)
            "SpaceBetween" -> ParsedArrangement(alignment = PrimaryAlignment.SPACE_BETWEEN)
            "Bottom", "End" -> ParsedArrangement(alignment = PrimaryAlignment.END)
            "Top", "Start" -> ParsedArrangement(alignment = PrimaryAlignment.START)
            else -> ParsedArrangement()
        }
    }

    private fun parseSpacedByCall(call: KtCallExpression): ParsedArrangement {
        // 1. Spacing resolution: check named parameter "space" first, then positional first argument
        val spacingExpr = PsiExpressionUtils.findArgumentExpression(call, "space", positionalIndex = 0)
        val spacing = when (val dimension = ComposeValueParser.extractDimension(spacingExpr)) {
            is DimensionValue.Literal -> Spacing.Uniform(dimension.dp)
            is DimensionValue.TokenRef -> Spacing.Token(dimension)
            null -> Spacing.Uniform(0f)
        }

        // 2. Alignment resolution: check optional named parameter "alignment" first, then positional second argument
        val alignmentExpr = PsiExpressionUtils.findArgumentExpression(call, "alignment", positionalIndex = 1)
        val primaryAlignment = ComposeAlignmentParser.parsePrimaryAlignment(alignmentExpr)

        return ParsedArrangement(
            spacing = spacing,
            alignment = primaryAlignment
        )
    }
}
