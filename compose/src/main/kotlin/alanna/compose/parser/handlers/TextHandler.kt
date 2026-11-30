package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeTextStyle
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Call handler for typography and text elements: `Text` (FR-01, FR-09).
 */
class TextHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Text")

    /**
     * Reads the text preview, typography, and explicit line settings into a text node.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        // Step 1. Read the text from Text(text = ...) or from the first argument in Text(...).
        val textExpr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        val (preview, sourceKind) = extractPreview(textExpr, context)

        // Step 2. In bodyMedium.copy(...), look before .copy() to find the style name bodyMedium.
        val style = PsiExpressionUtils.findArgumentExpression(call, "style") as? KtDotQualifiedExpression
        val copyCall = (style?.selectorExpression as? KtCallExpression)
            ?.takeIf { PsiExpressionUtils.extractIdentifierName(it) == "copy" }
        val roleExpression = if (copyCall == null) style else KtPsiUtil.deparenthesize(style.receiverExpression)
        val role = extractRole(roleExpression)
        val baseStyle = context.typographyStyles[role] ?: ComposeTextStyle()

        // Step 3. Apply changes from .copy() first, then use any values set directly on Text.
        val copiedStyle = copyCall?.let {
            baseStyle.withArguments(it, context.themeTokens, localDeclarations = context.effectiveDeclarations)
        } ?: baseStyle
        val finalStyle = copiedStyle.withArguments(
            call,
            context.themeTokens,
            directTextArguments = true,
            localDeclarations = context.effectiveDeclarations
        )

        val maxLines = PsiExpressionUtils.findArgumentExpression(call, "maxLines")?.let {
            ComposeValueParser.extractIntegerLiteral(it)?.takeIf { value -> value > 0 }.knownOrUnknown()
        } ?: IrValue.Absent
        val overflow = PsiExpressionUtils.findArgumentExpression(call, "overflow")
            ?.let { extractOverflow(it).knownOrUnknown() } ?: IrValue.Absent

        return listOf(
            TextNode(
                text = preview,
                fontSizeSp = resolveFontSize(finalStyle),
                fontWeight = finalStyle.fontWeight.knownOrUnknown(),
                color = finalStyle.color.knownOrUnknown(),
                textAlign = extractTextAlignment(
                    PsiExpressionUtils.findArgumentExpression(call, "textAlign")
                        ?: copyCall?.let { PsiExpressionUtils.findArgumentExpression(it, "textAlign") }
                ),
                sourceLocation = location,
                name = "Text",
                textSourceKind = sourceKind,
                typographyRole = role,
                maxLines = maxLines,
                overflow = overflow,
                hardcodedFontSizeDp = finalStyle.hardcodedFontSizeDp
            )
        )
    }

    /**
     * Converts the resolved typography font size into an [IrValue], attaching an explicit
     * FR-13 reason when the source used hardcoded `dp` instead of scalable `sp`.
     */
    private fun resolveFontSize(style: ComposeTextStyle): IrValue<Float> {
        val sp = style.fontSizeSp
        if (sp != null) return IrValue.Known(sp)
        val hardcodedDp = style.hardcodedFontSizeDp ?: return IrValue.Unknown()
        val formattedDp = if (hardcodedDp % 1f == 0f) hardcodedDp.toInt().toString() else hardcodedDp.toString()
        return IrValue.Unknown("Font size uses hardcoded dp (${formattedDp}dp) instead of scalable sp")
    }

    /**
     * Chooses a preview for literal text, a string resource, 1-hop local immutable `val` binding,
     * or a dynamic expression. For an Elvis expression, uses the left side as the preview.
     */
    private fun extractPreview(
        expression: KtExpression?,
        context: TransformContext
    ): Pair<String, TextSourceKind?> {
        val expr = expression?.let(KtPsiUtil::deparenthesize) ?: return "" to null
        // For book?.title ?: "", show book?.title in the preview.
        val rawPreview = if (expr is KtBinaryExpression && expr.operationToken == KtTokens.ELVIS) {
            expr.left?.let(KtPsiUtil::deparenthesize) ?: expr
        } else {
            expr
        }

        // Follow one local immutable `val` initializer (e.g. val label = stringResource(R.string.ok)).
        val preview = resolveSingleHopLocalText(rawPreview, context.effectiveDeclarations)

        // For Text("Cancel"), show the words inside the quotes.
        if (preview is KtStringTemplateExpression && !preview.hasInterpolation()) {
            return preview.entries.joinToString("") { it.text } to TextSourceKind.LITERAL
        }

        // For stringResource(R.string.cancel) or CoreR.string.cancel, look up static strings.xml first.
        val resourceCall = PsiExpressionUtils.extractCallExpression(preview)
        if (resourceCall != null && PsiExpressionUtils.extractIdentifierName(resourceCall) == "stringResource") {
            val id = PsiExpressionUtils.findArgumentExpression(resourceCall, "id", positionalIndex = 0)
            if (id != null && resourceKey.matches(id.text)) {
                val resolvedText = resolveStaticStringResource(id.text, resourceCall, context.stringResources)
                if (resolvedText != null) {
                    return resolvedText to TextSourceKind.LITERAL
                }
                return id.text to TextSourceKind.RESOURCE_REFERENCE
            }
        }
        // For other expressions, show the code as written.
        return preview.text to TextSourceKind.EXPRESSION
    }

    /**
     * Resolves a single immutable local `val` reference to its initializer expression while leaving
     * parameters, mutable `var`s, and arbitrary expressions unchanged.
     */
    private fun resolveSingleHopLocalText(
        expression: KtExpression,
        localDeclarations: Map<String, KtExpression>
    ): KtExpression {
        val ref = expression as? KtNameReferenceExpression ?: return expression
        val declared = localDeclarations[ref.getReferencedName()]
        if (declared != null && declared != ref) {
            return KtPsiUtil.deparenthesize(declared) ?: declared
        }
        return PsiExpressionUtils.resolveLocalValInitializer(ref) ?: ref
    }

    /**
     * Resolves a static Android string resource when it has no format arguments or format placeholders.
     */
    private fun resolveStaticStringResource(
        resourceIdText: String,
        call: KtCallExpression,
        stringResources: Map<String, String>
    ): String? {
        if (stringResources.isEmpty() || call.valueArguments.size > 1) return null
        val key = resourceIdText.substringAfterLast('.')
        val resolved = stringResources[key] ?: return null
        if (formatPlaceholder.containsMatchIn(resolved)) return null
        return resolved
    }

    /**
     * Reads one of the explicit Compose text alignments. A missing value may be inherited.
     */
    private fun extractTextAlignment(expression: KtExpression?): IrValue<TextAlign> {
        val name = PsiExpressionUtils.readConstantName(expression, "androidx.compose.ui.text.style.TextAlign")
        return when (name) {
            "Start" -> TextAlign.START
            "Center" -> TextAlign.CENTER
            "End" -> TextAlign.END
            "Left" -> TextAlign.LEFT
            "Right" -> TextAlign.RIGHT
            "Justify" -> TextAlign.JUSTIFY
            else -> null
        }.knownOrUnknown("Text alignment is inherited or could not be read")
    }

    private fun extractRole(expression: KtExpression?): String? {
        // Keep the name displaySmall even if we cannot find its size or weight.
        val reference = expression as? KtDotQualifiedExpression ?: return null
        if (reference.receiverExpression.text !in typographyReceivers) return null
        return (reference.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
    }

    private fun extractOverflow(expression: KtExpression?): TextOverflow? {
        // Read settings such as TextOverflow.Ellipsis directly from the code.
        val reference = expression as? KtDotQualifiedExpression ?: return null
        if (reference.receiverExpression.text !in overflowReceivers) return null
        return TextOverflow.entries.firstOrNull { it.name == reference.selectorExpression?.text }
    }

    private companion object {
        val resourceKey = Regex("(?:[\\w]+\\.)*[A-Za-z0-9_]*R\\.string\\.[\\w]+")
        val formatPlaceholder = Regex("%(?:\\d+\\$)?[-#+ 0,(]*(?:\\d+)?(?:\\.\\d+)?[a-zA-Z%]")
        val typographyReceivers = setOf("MaterialTheme.typography", "androidx.compose.material3.MaterialTheme.typography")
        val overflowReceivers = setOf("TextOverflow", "androidx.compose.ui.text.style.TextOverflow")
    }
}
