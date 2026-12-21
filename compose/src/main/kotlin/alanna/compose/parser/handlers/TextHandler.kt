package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeTextStyle
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.StaticValues
import alanna.compose.parser.TransformContext
import alanna.compose.parser.resolveTextStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownOrUnknown
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenExpression
import java.util.IllegalFormatException
import java.util.Locale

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

        // Step 1. Read the text argument (supporting conditional if/when static branches as ChoiceNode).
        val textExpr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)

        // Step 2. In bodyMedium.copy(...), look before .copy() to find the style name bodyMedium.
        val styleArgument = PsiExpressionUtils.findArgumentExpression(call, "style")
        val style = styleArgument as? KtDotQualifiedExpression
        val copyCall = (style?.selectorExpression as? KtCallExpression)
            ?.takeIf { PsiExpressionUtils.extractIdentifierName(it) == "copy" }
        val roleExpression = if (copyCall == null) style else KtPsiUtil.deparenthesize(style.receiverExpression)
        val role = extractRole(roleExpression)
        val styleExpression = if (copyCall == null) styleArgument else style.receiverExpression
        val baseStyle = context.typographyStyles[role] ?: resolveTextStyle(styleExpression, context) ?: ComposeTextStyle()

        // Step 3. Apply changes from .copy() first, then use any values set directly on Text.
        val copiedStyle = copyCall?.let {
            baseStyle.withArguments(
                it, context.themeTokens, localDeclarations = context.effectiveDeclarations, themeFiles = context.themeFiles
            )
        } ?: baseStyle
        val finalStyle = copiedStyle.withArguments(
            call,
            context.themeTokens,
            directTextArguments = true,
            localDeclarations = context.effectiveDeclarations,
            themeFiles = context.themeFiles
        )
        val fontFamily = finalStyle.fontResources?.let { context.fontResources?.resolveFamily(it) }

        val maxLinesExpression = PsiExpressionUtils.findArgumentExpression(call, "maxLines")
        val maxLines = if (maxLinesExpression == null) {
            IrValue.Absent
        } else {
            mapMaxLines(ComposeValueParser.extractIntegerLiteral(maxLinesExpression))
        }
        val overflow = PsiExpressionUtils.findArgumentExpression(call, "overflow")
            ?.let { extractOverflow(it).knownOrUnknown("Text overflow could not be read") } ?: IrValue.Absent
        val textAlign = extractTextAlignment(
            PsiExpressionUtils.findArgumentExpression(call, "textAlign")
                ?: copyCall?.let { PsiExpressionUtils.findArgumentExpression(it, "textAlign") }
        )

        return extractConditionalOrSingleText(
            textExpr = textExpr,
            finalStyle = finalStyle,
            role = role,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            location = location,
            fontFamily = fontFamily,
            context = context
        )
    }

    /**
     * Emits a [ChoiceNode] when [textExpr] (or a 1-hop `val`/bound parameter reference) evaluates
     * a conditional `if`/`when` expression whose branches yield at least one static literal text,
     * or a single [TextNode] otherwise.
     *
     * @param textExpr Argument expression passed to `Text(...)`.
     * @param finalStyle Resolved typography and color styling applied to emitted text nodes.
     * @param role Typography role name when resolved from `MaterialTheme.typography`.
     * @param maxLines Extracted `maxLines` constraint.
     * @param overflow Extracted text overflow mode.
     * @param textAlign Extracted text alignment.
     * @param location Source location of the `Text(...)` call.
     * @param fontFamily Resolved Android font family name.
     * @param context Active transformation context with local and bound parameter declarations.
     * @return List containing either a single [TextNode] or a [ChoiceNode] over conditional text alternatives.
     */
    private fun extractConditionalOrSingleText(
        textExpr: KtExpression?,
        finalStyle: ComposeTextStyle,
        role: String?,
        maxLines: IrValue<Int>,
        overflow: IrValue<TextOverflow>,
        textAlign: IrValue<TextAlign>,
        location: SourceLocation,
        fontFamily: String?,
        context: TransformContext
    ): List<LayoutNode> {
        val conditionalPreviews = extractConditionalPreviews(textExpr, context)
        if (conditionalPreviews != null) {
            if (conditionalPreviews.size == 1) {
                val (preview, sourceKind) = conditionalPreviews.single()
                return listOf(buildTextNode(preview, sourceKind, finalStyle, role, maxLines, overflow, textAlign, location, fontFamily))
            }
            val branches = conditionalPreviews.map { (preview, sourceKind) ->
                ChoiceBranch(listOf(buildTextNode(preview, sourceKind, finalStyle, role, maxLines, overflow, textAlign, location, fontFamily)))
            }
            return listOf(ChoiceNode(branches = branches, sourceLocation = location))
        }

        val (preview, sourceKind) = extractPreview(textExpr, context)
        return listOf(buildTextNode(preview, sourceKind, finalStyle, role, maxLines, overflow, textAlign, location, fontFamily))
    }

    /**
     * Builds a canonical [TextNode] with shared typography, color, line settings, and source location.
     *
     * @param preview Extracted text string or source snippet.
     * @param sourceKind Classification of how [preview] was derived.
     * @param finalStyle Resolved styling for the text node.
     * @param role Optional typography role name.
     * @param maxLines Extracted `maxLines` value.
     * @param overflow Extracted `overflow` mode.
     * @param textAlign Extracted text alignment.
     * @param location Source location of the `Text` call.
     * @param fontFamily Resolved Android font family name.
     * @return Canonical [TextNode] instance.
     */
    private fun buildTextNode(
        preview: String,
        sourceKind: TextSourceKind?,
        finalStyle: ComposeTextStyle,
        role: String?,
        maxLines: IrValue<Int>,
        overflow: IrValue<TextOverflow>,
        textAlign: IrValue<TextAlign>,
        location: SourceLocation,
        fontFamily: String?
    ): TextNode {
        val effectivePossibleWeights = finalStyle.possibleFontWeights
            .map(finalStyle::effectiveFontWeight)
            .toSortedSet()
        val effectiveWeight = effectivePossibleWeights.singleOrNull()
            ?: finalStyle.fontWeight?.let(finalStyle::effectiveFontWeight)
        return TextNode(
            text = preview,
            fontSizeSp = resolveFontSize(finalStyle),
            fontWeight = effectiveWeight.knownOrUnknown("Font weight could not be read"),
            color = finalStyle.color.knownOrUnknown("Text color could not be read"),
            textAlign = textAlign,
            sourceLocation = location,
            name = "Text",
            textSourceKind = sourceKind,
            typographyRole = role,
            maxLines = maxLines,
            overflow = overflow,
            hardcodedFontSizeDp = finalStyle.hardcodedFontSizeDp,
            possibleFontWeights = if (effectivePossibleWeights.size > 1) effectivePossibleWeights else emptySet(),
            possibleFontSizesSp = finalStyle.possibleFontSizesSp,
            fontFamily = fontFamily?.let { IrValue.Known(it) } ?: IrValue.Absent,
            lineHeightSp = finalStyle.lineHeightSp?.let { IrValue.Known(it) } ?: IrValue.Absent
        )
    }

    /**
     * Extracts deduplicated branch `(preview, TextSourceKind)` pairs when [expression] resolves to an
     * `if` or `when` expression and at least one branch resolves to a static literal string.
     *
     * @param expression Text argument expression before unwrapping.
     * @param context Active transformation context.
     * @return Deduplicated branch previews when static conditional text is present, or `null` otherwise.
     */
    private fun extractConditionalPreviews(
        expression: KtExpression?,
        context: TransformContext
    ): List<Pair<String, TextSourceKind?>>? {
        val unwrapped = unwrapPreviewExpression(expression) ?: return null
        val resolved = resolveSingleHopLocalText(unwrapped, context.effectiveDeclarations)
        if (resolved !is KtIfExpression && resolved !is KtWhenExpression) return null

        val branchExprs = collectConditionalBranchExpressions(resolved, depth = 0) ?: return null
        val previews = branchExprs.map { extractPreview(it, context) }.distinct()
        if (previews.none { it.second == TextSourceKind.LITERAL }) return null
        return previews
    }

    /**
     * Collects leaf value expressions from an `if`/`else if`/`else` chain or `when` expression,
     * unwrapping single-statement blocks and bounding recursion depth.
     *
     * @param expression Conditional expression to inspect.
     * @param depth Current nesting depth across chained conditionals.
     * @return Ordered list of branch leaf expressions, or `null` if incomplete or unsupported.
     */
    private fun collectConditionalBranchExpressions(
        expression: KtExpression,
        depth: Int
    ): List<KtExpression>? {
        if (depth >= MAX_CONDITIONAL_BRANCH_DEPTH) return null
        val target = KtPsiUtil.deparenthesize(expression) ?: return null
        return when (target) {
            is KtIfExpression -> {
                val thenExpr = target.then ?: return null
                val elseExpr = target.`else` ?: return null
                val thenLeaves = collectConditionalBranchExpressions(thenExpr, depth + 1) ?: return null
                val elseLeaves = collectConditionalBranchExpressions(elseExpr, depth + 1) ?: return null
                thenLeaves + elseLeaves
            }
            is KtWhenExpression -> {
                if (target.entries.isEmpty()) return null
                val collected = mutableListOf<KtExpression>()
                for (entry in target.entries) {
                    val body = entry.expression ?: return null
                    val leaves = collectConditionalBranchExpressions(body, depth + 1) ?: return null
                    collected.addAll(leaves)
                }
                collected
            }
            is KtBlockExpression -> {
                val singleExpr = target.statements.singleOrNull() ?: return null
                collectConditionalBranchExpressions(singleExpr, depth + 1)
            }
            else -> listOf(target)
        }
    }

    /**
     * Deparenthesizes [expression] and unwraps an Elvis operator to its left operand when present.
     *
     * @param expression Raw text argument expression.
     * @return Unwrapped expression, or `null` if [expression] is null.
     */
    private fun unwrapPreviewExpression(expression: KtExpression?): KtExpression? {
        val expr = expression?.let(KtPsiUtil::deparenthesize) ?: return null
        return if (expr is KtBinaryExpression && expr.operationToken == KtTokens.ELVIS) {
            expr.left?.let(KtPsiUtil::deparenthesize) ?: expr
        } else {
            expr
        }
    }

    /**
     * Maps a `maxLines` argument to IR. A value that cannot be read or is not positive stays unknown.
     *
     * @param value Integer read from the argument, or null when it is not a literal.
     */
    private fun mapMaxLines(value: Int?): IrValue<Int> = when {
        value == null -> IrValue.Unknown("maxLines could not be read")
        value <= 0 -> IrValue.Unknown("maxLines is not positive ($value)")
        else -> IrValue.Known(value)
    }

    /**
     * Converts the resolved typography font size into an [IrValue], attaching an explicit
     * FR-13 reason when the source used hardcoded `dp` instead of scalable `sp`.
     */
    private fun resolveFontSize(style: ComposeTextStyle): IrValue<Float> {
        val sp = style.fontSizeSp
        if (sp != null) return IrValue.Known(sp)
        val hardcodedDp = style.hardcodedFontSizeDp ?: return IrValue.Unknown("Font size could not be read")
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
        // For book?.title ?: "", show book?.title in the preview.
        val rawPreview = unwrapPreviewExpression(expression) ?: return "" to null

        // Follow one local immutable `val` initializer (e.g. val label = stringResource(R.string.ok)).
        val preview = resolveSingleHopLocalText(rawPreview, context.effectiveDeclarations)

        // For Text("Cancel"), show the words inside the quotes.
        if (preview is KtStringTemplateExpression) {
            if (!preview.hasInterpolation()) {
                return preview.entries.joinToString("") { it.text } to TextSourceKind.LITERAL
            }
            // In "Total: ${price()}", only "Total: " is known before running the app.
            val prefix = preview.entries.firstOrNull() as? KtLiteralStringTemplateEntry
            if (prefix != null) context.matchHints?.recordTextPrefix(preview.text, prefix.text)
            val suffix = preview.entries.lastOrNull() as? KtLiteralStringTemplateEntry
            if (suffix != null) context.matchHints?.recordTextSuffix(preview.text, suffix.text)
            return preview.text to TextSourceKind.EXPRESSION
        }

        // For stringResource(R.string.cancel) or CoreR.string.cancel, look up static strings.xml first.
        val resourceCall = PsiExpressionUtils.extractCallExpression(preview)
        if (resourceCall != null && PsiExpressionUtils.extractIdentifierName(resourceCall) == "stringResource") {
            val id = resolveResourceId(PsiExpressionUtils.findArgumentExpression(resourceCall, "id", positionalIndex = 0), context)
            if (id != null) {
                val resolvedText = resolveStaticStringResource(id.text, resourceCall, context)
                if (resolvedText != null) {
                    return resolvedText to TextSourceKind.LITERAL
                }
                return id.text to TextSourceKind.RESOURCE_REFERENCE
            }
        }
        val value = StaticValues.resolve(preview, context) as? JsonPrimitive
        if (value?.isString == true) return value.content to TextSourceKind.LITERAL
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
     * Reads a string resource key, also when a condition with a known value picks it, e.g.
     * `if (passed) R.string.passed else R.string.failed` after `passed = true`.
     *
     * @param expression The `id` argument of `stringResource(...)`.
     * @param context Context holding the values known in the code.
     * @return The key expression, or `null` when it is not a resource key or the condition is not known.
     */
    private fun resolveResourceId(expression: KtExpression?, context: TransformContext): KtExpression? {
        var current = expression?.let(KtPsiUtil::deparenthesize)
        repeat(MAX_CONDITIONAL_BRANCH_DEPTH) {
            val condition = current as? KtIfExpression
                ?: return current?.takeIf { resourceKey.matches(it.text) }
            current = when (StaticValues.resolveCondition(condition.condition, context)) {
                true -> condition.then
                false -> condition.`else`
                null -> return null
            }
        }
        return null
    }

    /**
     * Reads the text of a default string resource. Format arguments are filled in when their values
     * are known in the code, e.g. `stringResource(R.string.items, 3)` with `Items %1$d` gives
     * `Items 3`. A call without arguments gives the text as written, as on Android.
     *
     * @param resourceIdText Resource key as written, e.g. `R.string.items`.
     * @param call The `stringResource(...)` call.
     * @param context Context holding the string resources and the values known in the code.
     * @return The text, or `null` when the key, an argument or the format cannot be read.
     */
    private fun resolveStaticStringResource(
        resourceIdText: String,
        call: KtCallExpression,
        context: TransformContext
    ): String? {
        val key = resourceIdText.substringAfterLast('.')
        val resolved = context.stringResources[key] ?: return null
        val arguments = call.valueArguments.drop(1)
        // Without format arguments, Android returns the text as written and fills in nothing, so
        // `30% Off` stays `30% Off`, also when `%` looks like the start of a placeholder.
        if (arguments.isEmpty()) return resolved
        val values = arguments.map<KtValueArgument, Any> { argument ->
            val value = StaticValues.resolve(argument.getArgumentExpression(), context) as? JsonPrimitive ?: return null
            if (value.isString) value.content
            else value.intOrNull ?: value.longOrNull ?: value.doubleOrNull ?: value.booleanOrNull ?: return null
        }
        return try {
            String.format(Locale.ROOT, resolved, *values.toTypedArray())
        } catch (_: IllegalFormatException) {
            null
        }
    }

    /**
     * Reads one of the explicit Compose text alignments. A missing value may be inherited.
     */
    private fun extractTextAlignment(expression: KtExpression?): IrValue<TextAlign> {
        val name = PsiExpressionUtils.resolveConstantName(expression, "androidx.compose.ui.text.style.TextAlign")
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
        val typographyReceivers = setOf("MaterialTheme.typography", "androidx.compose.material3.MaterialTheme.typography")
        val overflowReceivers = setOf("TextOverflow", "androidx.compose.ui.text.style.TextOverflow")
        private const val MAX_CONDITIONAL_BRANCH_DEPTH: Int = 8
    }
}
