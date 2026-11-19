package alanna.compose.parser

import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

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
        return parseArrangementExpression(PsiExpressionUtils.findArgumentExpression(call, argumentName))
    }

    internal fun parseArrangementExpression(expr: KtExpression?): ParsedArrangement {
        if (expr == null) return ParsedArrangement()
        // Case 1: spacedBy(...) call (either direct or dot-qualified like Arrangement.spacedBy(...))
        val call = PsiExpressionUtils.unpackCall(expr)
        if (call != null && PsiExpressionUtils.unpackName(call) == "spacedBy") {
            return parseSpacedByCall(call)
        }

        // Case 2: Alignment property constant (e.g. Center, Arrangement.Center, or fully-qualified)
        return ParsedArrangement(alignment = parseArrangementName(expr) ?: PrimaryAlignment.START)
    }

    internal fun parseFlowLines(expression: KtExpression?): FlowLayout {
        if (expression == null) return FlowLayout()
        val expr = KtPsiUtil.deparenthesize(expression) ?: return FlowLayout(lineArrangement = null)
        val call = PsiExpressionUtils.unpackCall(expr)
        if (call != null && PsiExpressionUtils.unpackName(call) == "spacedBy" &&
            (expr !is KtDotQualifiedExpression || isArrangement(expr.receiverExpression))
        ) {
            val (space, alignment) = readSpacedByArguments(call)
            // A gap from a call such as getGap() is unknown.
            val gap = space?.let(KtPsiUtil::deparenthesize)?.takeUnless { PsiExpressionUtils.unpackCall(it) != null }
            return FlowLayout(
                lineSpacing = readSpacing(gap),
                lineArrangement = if (alignment == null) PrimaryAlignment.START else knownLineAlignment(alignment)
            )
        }

        // Arrangement.Center places the lines as a group. A call such as getArrangement() stays unknown.
        return FlowLayout(lineArrangement = if (isArrangementReference(expr)) parseArrangementName(expr) else null)
    }

    private fun knownLineAlignment(expression: KtExpression): PrimaryAlignment? {
        val alignment = KtPsiUtil.deparenthesize(expression) ?: return null
        val isKnownReference = when (alignment) {
            is KtNameReferenceExpression -> true
            is KtDotQualifiedExpression -> alignment.selectorExpression is KtNameReferenceExpression &&
                alignment.receiverExpression.text in setOf("Alignment", "androidx.compose.ui.Alignment")
            else -> false
        }
        return if (isKnownReference) ComposeAlignmentParser.parseKnownPrimaryAlignment(alignment) else null
    }

    private fun isArrangementReference(expr: KtExpression): Boolean = when (expr) {
        is KtNameReferenceExpression -> true
        is KtDotQualifiedExpression -> expr.selectorExpression is KtNameReferenceExpression &&
            isArrangement(expr.receiverExpression)
        else -> false
    }

    private fun isArrangement(expr: KtExpression): Boolean =
        expr.text in setOf("Arrangement", "androidx.compose.foundation.layout.Arrangement")

    private fun parseArrangementName(expr: KtExpression): PrimaryAlignment? = when (PsiExpressionUtils.unpackName(expr)) {
        "Center" -> PrimaryAlignment.CENTER
        "SpaceBetween" -> PrimaryAlignment.SPACE_BETWEEN
        "Bottom", "End" -> PrimaryAlignment.END
        "Top", "Start" -> PrimaryAlignment.START
        else -> null
    }

    private fun parseSpacedByCall(call: KtCallExpression): ParsedArrangement {
        val (space, alignment) = readSpacedByArguments(call)
        // Row and Column keep 0dp and START when spacing or alignment cannot be read.
        return ParsedArrangement(
            spacing = readSpacing(space) ?: Spacing.Uniform(0f),
            alignment = ComposeAlignmentParser.parsePrimaryAlignment(alignment)
        )
    }

    private fun readSpacedByArguments(call: KtCallExpression): Pair<KtExpression?, KtExpression?> {
        // In spacedBy(4.dp, Alignment.Bottom), the gap comes first and placement comes second.
        val space = PsiExpressionUtils.findArgumentExpression(call, "space", positionalIndex = 0)
        val alignment = PsiExpressionUtils.findArgumentExpression(call, "alignment", positionalIndex = 1)
        return space to alignment
    }

    private fun readSpacing(expression: KtExpression?): Spacing? =
        when (val dimension = ComposeValueParser.extractDimension(expression)) {
            is DimensionValue.Literal -> Spacing.Uniform(dimension.dp)
            is DimensionValue.TokenRef -> Spacing.Token(dimension)
            null -> null
        }
}
