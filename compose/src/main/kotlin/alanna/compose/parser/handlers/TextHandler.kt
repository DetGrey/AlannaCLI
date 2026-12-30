package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.theme.ComposeTextStyle
import alanna.compose.parser.theme.resolveTextStyle
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.StaticValues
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
 * Call handler for typography and text elements: `Text` and `BasicText` (FR-01, FR-09). Both take the same `text`,
 * `style`, `maxLines` and `overflow` arguments.
 */
class TextHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Text", "BasicText")

    /**
     * Reads the text preview, typography, and explicit line settings into a text node.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val textExpr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        return extractConditionalOrSingleText(textExpr, buildTextNode(call, location, context), context)
    }

    /**
     * The style of a `Text` call after `style`, `.copy(...)` and the arguments set directly on `Text`.
     *
     * @property role Name of the theme style, e.g. `bodyMedium`, when the style comes from the theme.
     * @property style Resolved values.
     * @property copyCalls The `.copy(...)` calls on the style, in the order they apply.
     */
    private data class ResolvedTextStyle(
        val role: String?,
        val style: ComposeTextStyle,
        val copyCalls: List<KtCallExpression>
    )

    /**
     * Resolves the style of a `Text` call, e.g. `style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp)`.
     * A style kept in a `val`, e.g. `val label = MaterialTheme.typography.labelSmall`, is read from its declaration.
     */
    private fun resolveStyle(call: KtCallExpression, context: TransformContext): ResolvedTextStyle {
        // Step 1. In bodyMedium.copy(...), look before .copy() to find the style name bodyMedium.
        val (baseExpression, copyCalls) = splitStyleCopies(PsiExpressionUtils.findArgumentExpression(call, "style"), context)
        val role = extractRole(baseExpression as? KtDotQualifiedExpression)
        val baseStyle = context.typographyStyles[role] ?: resolveTextStyle(baseExpression, context) ?: ComposeTextStyle()

        // Step 2. Apply changes from .copy() first, then use any values set directly on Text.
        val copiedStyle = copyCalls.fold(baseStyle) { style, copyCall ->
            style.withArguments(
                copyCall, context.themeTokens, localDeclarations = context.effectiveDeclarations, themeFiles = context.themeFiles
            )
        }
        val finalStyle = copiedStyle.withArguments(
            call,
            context.themeTokens,
            directTextArguments = true,
            localDeclarations = context.effectiveDeclarations,
            themeFiles = context.themeFiles
        )
        return ResolvedTextStyle(role, finalStyle, copyCalls)
    }

    /**
     * Splits a style into the style it starts from and its `.copy(...)` calls in the order they apply. Names are
     * followed to their `val`, so `label.copy(fontSize = 15.sp)` with `val label = bodyMedium.copy(...)` gives
     * `bodyMedium` and both calls. A name that leads back to itself is not followed again.
     *
     * @param styleArgument The `style` argument, or `null` when it is left out.
     */
    private fun splitStyleCopies(
        styleArgument: KtExpression?,
        context: TransformContext
    ): Pair<KtExpression?, List<KtCallExpression>> {
        val copyCalls = ArrayDeque<KtCallExpression>()
        var expression = styleArgument?.let { PsiExpressionUtils.resolveValue(it, context.effectiveDeclarations) }
        while (true) {
            val style = expression as? KtDotQualifiedExpression
            val copyCall = (style?.selectorExpression as? KtCallExpression)
                ?.takeIf { PsiExpressionUtils.extractIdentifierName(it) == "copy" && it !in copyCalls }
                ?: return expression to copyCalls
            copyCalls.addFirst(copyCall)
            expression = PsiExpressionUtils.resolveValue(style.receiverExpression, context.effectiveDeclarations)
        }
    }

    /**
     * Builds the [TextNode] of a `Text` or `BasicText` call with typography, color, line settings, and source location.
     * Its wording is empty and is filled in by [extractConditionalOrSingleText], because
     * `Text(if (open) "Hide" else "Show")` gives one node for each branch.
     *
     * @param call The `Text(...)` or `BasicText(...)` call.
     * @param location Source location of [call].
     * @param context Active transformation context.
     * @return Node with every property except its wording.
     */
    private fun buildTextNode(call: KtCallExpression, location: SourceLocation, context: TransformContext): TextNode {
        val (role, style, copyCalls) = resolveStyle(call, context)
        val possibleWeights = style.possibleFontWeights.map(style::effectiveFontWeight).toSortedSet()
        val weight = possibleWeights.singleOrNull() ?: style.fontWeight?.let(style::effectiveFontWeight)
        val textAlign = PsiExpressionUtils.findArgumentExpression(call, "textAlign")
            ?: copyCalls.asReversed().firstNotNullOfOrNull { PsiExpressionUtils.findArgumentExpression(it, "textAlign") }
        val fontFamily = style.fontResources?.let { context.fontResources?.resolveFamily(it) }
        return TextNode(
            text = "",
            fontSizeSp = resolveFontSize(style),
            fontWeight = weight.knownOrUnknown("Font weight could not be read"),
            color = style.color.knownOrUnknown("Text color could not be read"),
            textAlign = extractTextAlignment(textAlign, context.effectiveDeclarations),
            sourceLocation = location,
            name = PsiExpressionUtils.extractIdentifierName(call),
            typographyRole = role,
            maxLines = extractMaxLines(call, context),
            overflow = extractTextOverflow(call, context),
            hardcodedFontSizeDp = style.hardcodedFontSizeDp,
            possibleFontWeights = if (possibleWeights.size > 1) possibleWeights else emptySet(),
            possibleFontSizesSp = style.possibleFontSizesSp,
            fontFamily = fontFamily?.let { IrValue.Known(it) } ?: IrValue.Absent,
            lineHeightSp = style.lineHeightSp?.let { IrValue.Known(it) } ?: IrValue.Absent
        )
    }

    private fun extractMaxLines(call: KtCallExpression, context: TransformContext): IrValue<Int> {
        val expression = PsiExpressionUtils.findArgumentExpression(call, "maxLines") ?: return IrValue.Absent
        return mapMaxLines(ComposeValueParser.extractIntegerLiteral(expression, context.effectiveDeclarations))
    }

    private fun extractTextOverflow(call: KtCallExpression, context: TransformContext): IrValue<TextOverflow> {
        val expression = PsiExpressionUtils.findArgumentExpression(call, "overflow") ?: return IrValue.Absent
        return extractOverflow(PsiExpressionUtils.resolveValue(expression, context.effectiveDeclarations))
            .knownOrUnknown("Text overflow could not be read")
    }

    /**
     * Emits a [ChoiceNode] when [textExpr] (or a 1-hop `val`/bound parameter reference) evaluates
     * a conditional `if`/`when` expression whose branches yield at least one static literal text,
     * or a single [TextNode] otherwise.
     *
     * @param textExpr Argument expression passed to `Text(...)`.
     * @param node The text node without its wording, copied for each alternative.
     * @param context Active transformation context with local and bound parameter declarations.
     * @return List containing either a single [TextNode] or a [ChoiceNode] over conditional text alternatives.
     */
    private fun extractConditionalOrSingleText(
        textExpr: KtExpression?,
        node: TextNode,
        context: TransformContext
    ): List<LayoutNode> {
        val previews = extractConditionalPreviews(textExpr, context) ?: listOf(extractPreview(textExpr, context))
        val alternatives = previews.map { (preview, sourceKind) -> node.copy(text = preview, textSourceKind = sourceKind) }
        if (alternatives.size == 1) return alternatives
        return listOf(ChoiceNode(branches = alternatives.map { ChoiceBranch(listOf(it)) }, sourceLocation = node.sourceLocation))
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
        val resolved = PsiExpressionUtils.resolveValue(unwrapped, context.effectiveDeclarations)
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
        val preview = PsiExpressionUtils.resolveValue(rawPreview, context.effectiveDeclarations)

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
    private fun extractTextAlignment(expression: KtExpression?, declarations: Map<String, KtExpression>): IrValue<TextAlign> {
        val name = PsiExpressionUtils.resolveConstantName(expression, "androidx.compose.ui.text.style.TextAlign", declarations)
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
