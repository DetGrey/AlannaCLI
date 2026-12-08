package alanna.compose.parser

import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Builds [RepeatNode]s for loops and lazy item calls such as `repeat(3) { ... }` or
 * `items(list) { ... }`, and reads their item count when it is written in the code.
 */
internal object RepeatNodeFactory {

    /**
     * Wraps the extracted template nodes in a [RepeatNode] if any UI was emitted.
     * Loops yielding no UI emit no node.
     *
     * @param nodes The template child nodes emitted for a single iteration.
     * @param count The known or unknown iteration count.
     * @param location Source code position of the loop.
     * @return List containing one [RepeatNode], or empty if no UI nodes were produced.
     */
    internal fun createRepeatNode(
        nodes: List<LayoutNode>,
        count: IrValue<Int>,
        location: SourceLocation
    ): List<LayoutNode> {
        if (nodes.isEmpty()) return emptyList()
        return listOf(
            RepeatNode(
                nodes = nodes,
                count = count,
                sourceLocation = location
            )
        )
    }

    /**
     * Resolves a non-negative integer literal from an expression, checking in-scope local
     * declarations before falling back to single-file declaration resolution.
     *
     * @param expression The AST expression to unpack and resolve.
     * @param localDeclarations In-scope local variable bindings.
     * @return The non-negative integer value, or null if the expression cannot be statically resolved.
     */
    private fun resolvePositiveIntLiteral(
        expression: KtExpression?,
        localDeclarations: Map<String, KtExpression>
    ): Int? {
        if (expression == null) return null
        val name = PsiExpressionUtils.extractIdentifierName(expression)
        val source = (if (name != null) localDeclarations[name] else null)
            ?: PsiExpressionUtils.resolveLocalValInitializer(expression)
            ?: expression
        val text = (source as? KtConstantExpression)?.text ?: source.text
        return text?.toIntOrNull()?.takeIf { it >= 0 }
    }

    /**
     * Extracts an integer repetition count from a `repeat(times)` call.
     *
     * @param call The `repeat(...)` call expression.
     * @param localDeclarations In-scope local variable bindings.
     * @return [IrValue.Known] if an integer literal >= 0 is resolved, otherwise [IrValue.Unknown].
     */
    internal fun extractRepeatCount(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>
    ): IrValue<Int> {
        val arg = PsiExpressionUtils.findArgumentExpression(call, "times", 0)
            ?: return IrValue.Unknown("Missing repeat count")
        val count = resolvePositiveIntLiteral(arg, localDeclarations)
        return if (count != null) {
            IrValue.Known(count)
        } else {
            IrValue.Unknown("Dynamic or non-literal repeat count: ${arg.text}")
        }
    }

    /**
     * Extracts an integer repetition count from a lazy list `items(count = N)` call.
     *
     * @param call The `items(...)` or `itemsIndexed(...)` call expression.
     * @param localDeclarations In-scope local variable bindings.
     * @return [IrValue.Known] if an integer literal >= 0 is resolved, otherwise [IrValue.Unknown].
     */
    internal fun extractItemsCount(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>
    ): IrValue<Int> {
        val namedCount = PsiExpressionUtils.findArgumentExpression(call, "count")
        val firstPositional = call.valueArguments.firstOrNull { it.getArgumentName() == null }?.getArgumentExpression()
        val arg = namedCount ?: firstPositional
            ?: return IrValue.Unknown("Dynamic collection size")
        val count = resolvePositiveIntLiteral(arg, localDeclarations)
        return if (count != null) {
            IrValue.Known(count)
        } else {
            IrValue.Unknown("Dynamic collection size")
        }
    }
}
