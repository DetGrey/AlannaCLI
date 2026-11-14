package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Utility functions for extracting child [LayoutNode] declarations from Compose lambda arguments.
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
}
