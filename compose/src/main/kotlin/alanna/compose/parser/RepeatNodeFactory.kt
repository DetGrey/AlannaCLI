package alanna.compose.parser

import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.StaticValues
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Builds [RepeatNode]s for loops and lazy item calls such as `repeat(3) { ... }` or
 * `items(list) { ... }`, and reads their item count when it is written in the code.
 */
internal object RepeatNodeFactory {

    private val STATIC_COLLECTION_FACTORIES: Set<String> = setOf(
        "listOf",
        "mutableListOf",
        "setOf",
        "mutableSetOf",
        "arrayOf",
        "intArrayOf",
        "longArrayOf",
        "floatArrayOf",
        "doubleArrayOf",
        "booleanArrayOf",
        "charArrayOf",
        "shortArrayOf",
        "byteArrayOf"
    )
    private val EMPTY_COLLECTION_FACTORIES: Set<String> = setOf(
        "emptyList",
        "emptySet",
        "emptyArray"
    )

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
        return ComposeValueParser.extractIntegerLiteral(expression, localDeclarations)?.takeIf { it >= 0 }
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
     * Extracts an integer repetition count from a lazy list `items(count = N)` or
     * `items(listOf(...))` call.
     *
     * @param call The `items(...)` or `itemsIndexed(...)` call expression.
     * @param context Active transformation context carrying declarations and enum resolution.
     * @return [IrValue.Known] if a static count or static collection size is resolved, otherwise [IrValue.Unknown].
     */
    internal fun extractItemsCount(
        call: KtCallExpression,
        context: TransformContext
    ): IrValue<Int> {
        val namedCount = PsiExpressionUtils.findArgumentExpression(call, "count")
        val namedItems = PsiExpressionUtils.findArgumentExpression(call, "items")
        val firstPositional = call.valueArguments.firstOrNull { it.getArgumentName() == null }?.getArgumentExpression()
        val arg = namedCount ?: namedItems ?: firstPositional
            ?: return IrValue.Unknown("Dynamic collection size")
        val literalCount = resolvePositiveIntLiteral(arg, context.effectiveDeclarations)
        if (literalCount != null) return IrValue.Known(literalCount)
        return extractStaticCollectionCount(arg, context)
    }

    /**
     * Resolves a static iteration count from an iterable expression used in `for (x in expr)`,
     * `expr.forEach { ... }`, or `items(expr)`. Supports enum `entries`, integer ranges
     * (`0..2`, `0 until 3`, `0..<3`), and static collection literals (`listOf(...)`, `arrayOf(...)`,
     * `emptyList()`).
     *
     * @param iterable The collection or range expression being iterated.
     * @param context Active transformation context carrying local declarations and enum metadata.
     * @return [IrValue.Known] with the exact iteration count, or [IrValue.Unknown] when dynamic.
     */
    internal fun extractStaticCollectionCount(
        iterable: KtExpression?,
        context: TransformContext
    ): IrValue<Int> {
        if (iterable == null) return IrValue.Unknown("Dynamic collection size")
        StaticValues.enumEntryCount(iterable, context)?.let { return IrValue.Known(it) }

        val declarations = context.effectiveDeclarations
        val resolved = KtPsiUtil.deparenthesize(PsiExpressionUtils.resolveValue(iterable, declarations))
            ?: return IrValue.Unknown("Dynamic collection size")

        val rangeCount = extractRangeCount(resolved, declarations)
        if (rangeCount != null) return IrValue.Known(rangeCount)

        val collectionCount = extractCollectionFactoryCount(resolved)
        if (collectionCount != null) return IrValue.Known(collectionCount)

        return IrValue.Unknown("Dynamic collection size")
    }

    /**
     * Computes the element count of an integer range expression (`a..b`, `a until b`, `a..<b`),
     * returning `null` when either bound is not a static integer.
     */
    private fun extractRangeCount(
        expression: KtExpression,
        declarations: Map<String, KtExpression>
    ): Int? {
        val binary = expression as? KtBinaryExpression ?: return null
        val op = binary.operationReference.getReferencedName()
        if (op != ".." && op != "until" && op != "..<") return null
        val start = ComposeValueParser.extractIntegerLiteral(binary.left, declarations) ?: return null
        val end = ComposeValueParser.extractIntegerLiteral(binary.right, declarations) ?: return null
        val rawCount = if (op == "..") end - start + 1 else end - start
        return rawCount.coerceAtLeast(0)
    }

    /**
     * Counts direct elements in static collection factory calls (`listOf("a", "b")`, `emptyList()`),
     * returning `null` for other calls or when any argument uses the spread operator (`*items`).
     */
    private fun extractCollectionFactoryCount(expression: KtExpression): Int? {
        val call = PsiExpressionUtils.extractCallExpression(expression) ?: return null
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return null
        if (callee in EMPTY_COLLECTION_FACTORIES) return 0
        if (callee !in STATIC_COLLECTION_FACTORIES) return null
        val args = call.valueArguments
        if (args.any { it.isSpread }) return null
        return args.size
    }
}
