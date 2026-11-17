package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for typography and text elements: `Text` (FR-01, FR-09).
 */
class TextHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Text")

    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        // Resolve text argument by named parameter ("text = ...") or positional first argument ("...")
        val textExpr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        val rawText = PsiExpressionUtils.extractStringLiteral(textExpr).orEmpty()

        // Resolve optional color styling parameter
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color")
        val color = ComposeValueParser.extractColor(colorExpr)

        return listOf(
            TextNode(
                text = rawText,
                fontSizeSp = 14f, // TODO Temporary default fallback until typography token resolution is implemented
                color = color,
                sourceLocation = location,
                name = "Text"
            )
        )
    }
}
