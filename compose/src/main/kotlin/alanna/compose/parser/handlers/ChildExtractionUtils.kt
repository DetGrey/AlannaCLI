package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeModifierParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.IrValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Utility functions for extracting child [LayoutNode] declarations and layout properties
 * from Compose lambda and value arguments.
 */
object ChildExtractionUtils {

    /**
     * Resolves and parses child declarations from a standard trailing lambda `Container { ... }`
     * or a named content parameter `Container(content = { ... })`.
     *
     * @param call The container call expression.
     * @param context Active transformation context.
     * @return List of parsed child [LayoutNode] instances.
     */
    fun extractChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        val block = lambda?.bodyExpression ?: return emptyList()
        return context.extractNodesFromBlock(block, context)
    }

    /**
     * Resolves and parses child declarations from an explicitly named slot lambda (e.g. `topBar = { ... }`).
     *
     * @param call The caller expression.
     * @param paramName The named parameter holding the slot lambda.
     * @param context Active transformation context.
     * @return List of parsed child [LayoutNode] instances from the slot.
     */
    fun extractSlot(
        call: KtCallExpression,
        paramName: String,
        context: TransformContext
    ): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findNamedLambda(call, paramName)
        val block = lambda?.bodyExpression ?: return emptyList()
        return context.extractNodesFromBlock(block, context)
    }

    /**
     * Extracts and parses the `contentPadding` argument if present on a container call
     * (e.g. `LazyColumn(contentPadding = PaddingValues(...))` or `Button(contentPadding = ...)`).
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
        val callExpr = PsiExpressionUtils.unpackCall(argExpr)
        if (callExpr != null && PsiExpressionUtils.unpackName(callExpr) == "PaddingValues") {
            return IrValue.Known(ComposeModifierParser.parsePadding(callExpr, localDeclarations))
        }

        // 3. Local variable reference: contentPadding = myPaddingValues
        val name = PsiExpressionUtils.unpackName(argExpr)
        if (name != null && localDeclarations.containsKey(name)) {
            val resolved = localDeclarations[name]
            val resolvedCall = PsiExpressionUtils.unpackCall(resolved)
            if (resolvedCall != null && PsiExpressionUtils.unpackName(resolvedCall) == "PaddingValues") {
                return IrValue.Known(ComposeModifierParser.parsePadding(resolvedCall, localDeclarations))
            }
        }

        // A forwarded or calculated inset can depend on the runtime layout.
        return IrValue.Unknown("Content padding could not be read")
    }
}
