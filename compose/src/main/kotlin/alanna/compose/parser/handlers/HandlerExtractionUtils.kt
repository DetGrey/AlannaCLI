package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeModifierParser
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.LambdaSlot
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Utility functions for composable call handlers: extracting child [LayoutNode] declarations,
 * layout padding, and common styling properties (shapes, borders, container colors) from AST expressions.
 */
object HandlerExtractionUtils {

    /**
     * Resolves and parses child declarations from a standard trailing lambda `Container { ... }`,
     * a named inline content lambda `Container(content = { ... })`, or a forwarded composable slot
     * identifier `Container(content = content)`.
     *
     * @param call The container call expression.
     * @param context Active transformation context.
     * @return List of parsed child [LayoutNode] instances.
     */
    fun extractChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val block = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        if (block != null) {
            return context.extractNodesFromBlock(block, context)
        }
        val slot = resolveForwardedSlot(call, "content", context)
            ?: resolveForwardedSlot(call, "itemContent", context)
            ?: return emptyList()
        slot.markConsumed()
        return context.extractNodesFromBlock(slot.body, slot.callerContext)
    }

    /**
     * Resolves and parses child declarations from an explicitly named slot lambda (e.g. `topBar = { ... }`)
     * or a forwarded composable slot reference (e.g. `title = titleContent`).
     *
     * @param call The caller expression.
     * @param paramName The named parameter holding the slot lambda or forwarded slot reference.
     * @param context Active transformation context.
     * @param positionalIndex Position of the slot when it is passed without a name, e.g. `0` for the
     *   text in `DropdownMenuItem({ Text("Home") }, onClick)`, or `null` to require the name.
     * @return List of parsed child [LayoutNode] instances from the slot.
     */
    fun extractSlot(
        call: KtCallExpression,
        paramName: String,
        context: TransformContext,
        positionalIndex: Int? = null
    ): List<LayoutNode> {
        val argument = PsiExpressionUtils.findArgument(call, paramName, positionalIndex)
        val argExpr = argument?.getArgumentExpression()
        val block = unwrapSlotLambda(argExpr)?.bodyExpression
        if (block != null) {
            return context.extractNodesFromBlock(block, context)
        }
        val slot = resolveForwardedSlot(call, paramName, context) ?: return emptyList()
        slot.markConsumed()
        return context.extractNodesFromBlock(slot.body, slot.callerContext)
    }

    /**
     * Unwraps a direct slot lambda or a conditional slot where one branch supplies a lambda and
     * the other is `null`, e.g. `label = if (label != null) { { Text(label) } } else null`.
     */
    private fun unwrapSlotLambda(expr: KtExpression?): KtLambdaExpression? {
        PsiExpressionUtils.unwrapLambda(expr)?.let { return it }
        val ifExpr = (expr?.let(KtPsiUtil::deparenthesize) ?: expr) as? KtIfExpression ?: return null
        val thenLambda = unwrapBranchLambda(ifExpr.then)
        val elseLambda = unwrapBranchLambda(ifExpr.`else`)
        return when {
            thenLambda != null && isNullBranch(ifExpr.`else`) -> thenLambda
            elseLambda != null && isNullBranch(ifExpr.then) -> elseLambda
            else -> null
        }
    }

    private fun unwrapBranchLambda(branch: KtExpression?): KtLambdaExpression? {
        if (branch == null) return null
        PsiExpressionUtils.unwrapLambda(branch)?.let { return it }
        if (branch is KtBlockExpression) {
            return PsiExpressionUtils.unwrapLambda(branch.statements.singleOrNull())
        }
        return null
    }

    private fun isNullBranch(branch: KtExpression?): Boolean {
        if (branch == null) return true
        val unwrapped = KtPsiUtil.deparenthesize(branch) ?: branch
        if (unwrapped.text == "null") return true
        if (unwrapped is KtBlockExpression) {
            return unwrapped.statements.singleOrNull()?.text == "null"
        }
        return false
    }

    /**
     * Resolves a bound [LambdaSlot] when [call] forwards a `@Composable` lambda parameter by identifier
     * name (for example `Row(content = content)` or `TopAppBar(title = titleContent)`).
     *
     * @param call The composable call expression being inspected.
     * @param paramName Named slot parameter on [call].
     * @param context Active transformation context containing bound [LambdaSlot] entries.
     * @return Matching [LambdaSlot] from [TransformContext.lambdaSlots], or `null` if absent or unbound.
     */
    internal fun resolveForwardedSlot(
        call: KtCallExpression,
        paramName: String,
        context: TransformContext
    ): LambdaSlot? {
        if (context.lambdaSlots.isEmpty()) return null
        val argExpr = PsiExpressionUtils.findArgumentExpression(call, paramName) ?: return null
        val unwrapped = KtPsiUtil.deparenthesize(argExpr) ?: argExpr
        val refName = (unwrapped as? KtNameReferenceExpression)?.getReferencedName() ?: return null
        return context.lambdaSlots[refName]
    }

    /**
     * Extracts and parses the `contentPadding` argument if present on a container call
     * (e.g. `LazyColumn(contentPadding = PaddingValues(...))` or `Button(contentPadding = ...)`).
     *
     * @param call The composable call expression.
     * @param localDeclarations Map of resolved local variable declarations in scope.
     * @param positionalIndex Optional 0-based positional fallback index for the parameter.
     * @return Resolved [IrValue] containing [PaddingValues], or [IrValue.Absent] if omitted.
     */
    fun extractContentPadding(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        positionalIndex: Int? = null
    ): IrValue<PaddingValues> {
        // 1. Locate the 'contentPadding' argument expression on the composable call
        val argExpr = PsiExpressionUtils.findArgumentExpression(call, "contentPadding", positionalIndex)
            ?: return IrValue.Absent

        // 2. Direct inline call: contentPadding = PaddingValues(...)
        val callExpr = PsiExpressionUtils.extractCallExpression(argExpr)
        if (callExpr != null && PsiExpressionUtils.extractIdentifierName(callExpr) == "PaddingValues") {
            return IrValue.Known(ComposeModifierParser.parsePadding(callExpr, localDeclarations))
        }

        // 3. Local variable reference: contentPadding = myPaddingValues
        val name = PsiExpressionUtils.extractIdentifierName(argExpr)
        if (name != null && localDeclarations.containsKey(name)) {
            val resolved = localDeclarations[name]
            val resolvedCall = PsiExpressionUtils.extractCallExpression(resolved)
            if (resolvedCall != null && PsiExpressionUtils.extractIdentifierName(resolvedCall) == "PaddingValues") {
                return IrValue.Known(ComposeModifierParser.parsePadding(resolvedCall, localDeclarations))
            }
        }

        // A forwarded or calculated inset can depend on the runtime layout.
        return IrValue.Unknown("Content padding could not be read")
    }

    /**
     * Resolves the `shape` parameter of a composable call into a [CornerRadius] [IrValue].
     *
     * @param call The composable call expression.
     * @param context Active transformation context, read for the theme tokens and the Material 3
     * default shapes, e.g. for `shape = MaterialTheme.shapes.large`.
     * @param defaultRadius Default corner radius used when the parameter is omitted.
     * @param defaultUnknownReason Fallback reason when both argument and default radius are absent.
     * @return [IrValue] holding the resolved [CornerRadius].
     */
    fun extractShape(
        call: KtCallExpression,
        context: TransformContext,
        defaultRadius: CornerRadius? = null,
        defaultUnknownReason: String = "Shape comes from the component"
    ): IrValue<CornerRadius> {
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape")
        return if (shapeExpr != null) {
            ComposeValueParser.extractCornerRadius(shapeExpr, context.themeTokens, material3 = context.material3)
                .knownOrUnknown("Shape could not be read")
        } else if (defaultRadius != null) {
            IrValue.Known(defaultRadius)
        } else {
            IrValue.Unknown(defaultUnknownReason)
        }
    }

    /**
     * Resolves the `border` parameter of a composable call into a [BorderStroke] [IrValue].
     *
     * @param call The composable call expression.
     * @param defaultBorder Default border stroke when the parameter is omitted.
     * @return [IrValue] holding the resolved [BorderStroke], or [IrValue.Absent] if omitted or null.
     */
    fun extractBorder(
        call: KtCallExpression,
        defaultBorder: IrValue<BorderStroke> = IrValue.Absent,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): IrValue<BorderStroke> {
        val borderExpr = PsiExpressionUtils.findArgumentExpression(call, "border") ?: return defaultBorder
        if (borderExpr.text == "null") return IrValue.Absent
        return ComposeValueParser.extractBorder(borderExpr, themeTokens, localDeclarations)
            .knownOrUnknown("Border could not be read")
    }

    /**
     * Resolves container background color from a `colors` parameter call (e.g. `ButtonDefaults.buttonColors(containerColor = ...)`
     * or `CardDefaults.cardColors(containerColor = ...)`).
     *
     * @param call The composable call expression.
     * @param defaultReason Fallback reason for [IrValue.Unknown] when omitted or unparseable.
     * @param allowedFactoryCalls Optional whitelist of factory function names allowed for the colors call.
     * @param localDeclarations In-scope local variable declarations.
     * @return [IrValue] holding the resolved [BackgroundStyle].
     */
    fun extractContainerColor(
        call: KtCallExpression,
        defaultReason: String,
        allowedFactoryCalls: Set<String>? = null,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): IrValue<BackgroundStyle> {
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
            ?: return IrValue.Unknown(defaultReason)
        val colorsCall = PsiExpressionUtils.extractCallExpression(colorsExpr)
        if (colorsCall != null) {
            val calleeName = PsiExpressionUtils.extractIdentifierName(colorsCall)
            if (allowedFactoryCalls != null && calleeName !in allowedFactoryCalls) {
                return IrValue.Unknown("Card container color could not be read")
            }
            val containerColorExpr = PsiExpressionUtils.findArgumentExpression(colorsCall, "containerColor", positionalIndex = 0)
            if (containerColorExpr != null) {
                return extractBackgroundPaint(containerColorExpr, localDeclarations)
            }
        }
        return IrValue.Unknown(defaultReason)
    }

    /**
     * Gives [node] an equal share of the free width in a row, as `Modifier.weight(1f)` does.
     * Material components use this for a slot that takes the space left by its neighbours, e.g. the
     * text of a `DropdownMenuItem`, and for the tabs of a `SecondaryTabRow`. A loop gets the weight on
     * each item it repeats. Other nodes are returned unchanged.
     *
     * @param node Slot content read from the component call.
     * @return [node] with `FILL` width and weight 1, or [node] itself for other node types.
     */
    fun fillFreeWidth(node: LayoutNode): LayoutNode {
        val constraints = node.constraints.copy(
            horizontal = IrValue.Known(SizingRule.FILL()),
            weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
        )
        return when (node) {
            is TextNode -> node.copy(constraints = constraints)
            is ContainerNode -> node.copy(constraints = constraints)
            is LeafNode -> node.copy(constraints = constraints)
            is RepeatNode -> node.copy(nodes = node.nodes.map(::fillFreeWidth))
            else -> node
        }
    }
}
