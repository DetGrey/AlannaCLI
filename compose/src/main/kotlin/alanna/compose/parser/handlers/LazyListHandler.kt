package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeAlignmentParser
import alanna.compose.parser.ComposeArrangementParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression

/**
 * Call handler for scrollable list containers in Jetpack Compose: `LazyColumn` and `LazyRow`.
 * Extracts template children from `LazyListScope` declarations (`item` and `items`) without
 * requiring runtime data evaluation (Single Template Extraction).
 */
class LazyListHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("LazyColumn", "LazyRow")

    /**
     * Reads a lazy row or column, including placement, content padding, and one template per item declaration.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val isVertical = calleeName == "LazyColumn"
        val direction = if (isVertical) LayoutDirection.VERTICAL else LayoutDirection.HORIZONTAL

        // Arrangement extraction (verticalArrangement for LazyColumn, horizontalArrangement for LazyRow)
        val arrangementArg = if (isVertical) "verticalArrangement" else "horizontalArrangement"
        val explicitArrangement = PsiExpressionUtils.findArgument(call, arrangementArg, positionalIndex = 4)
        val arrangement = ComposeArrangementParser.parseArrangementExpression(explicitArrangement?.getArgumentExpression(), direction)

        // Alignment extraction (horizontalAlignment for LazyColumn, verticalAlignment for LazyRow)
        val alignmentArg = if (isVertical) "horizontalAlignment" else "verticalAlignment"
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, alignmentArg, positionalIndex = 5)
        // reverseLayout only changes the default. A written arrangement always takes precedence.
        val primary = if (explicitArrangement != null) arrangement.alignment else defaultPrimaryAlignment(call)
        val alignment = Alignment(primary = primary, counter = counterAlignment)

        // Extract child item templates from LazyListScope DSL
        val children = extractLazyChildren(call, context)

        // ContentPadding extraction (contentPadding = PaddingValues(...))
        val contentPadding = ChildExtractionUtils.extractContentPadding(call, context.localDeclarations)
            ?: PaddingValues()

        return listOf(
            ContainerNode(
                direction = direction,
                spacing = arrangement.spacing,
                alignment = alignment,
                padding = contentPadding,
                children = children,
                sourceLocation = location,
                name = calleeName
            )
        )
    }

    /**
     * Reads the placement from `reverseLayout` when the lazy list has no explicit arrangement.
     */
    private fun defaultPrimaryAlignment(call: KtCallExpression): IrValue<PrimaryAlignment> {
        val reverse = PsiExpressionUtils.findArgument(call, "reverseLayout", positionalIndex = 3)
            ?: return IrValue.Known(PrimaryAlignment.START)
        val value = PsiExpressionUtils.readOneLocalValue(reverse.getArgumentExpression()) as? KtConstantExpression
        return when (value?.text) {
            "true" -> IrValue.Known(PrimaryAlignment.END)
            "false" -> IrValue.Known(PrimaryAlignment.START)
            else -> IrValue.Unknown()
        }
    }

    /**
     * Inspects the `LazyListScope` lambda block and extracts representative child templates
     * from `item { ... }` and `items(...) { ... }` declarations.
     */
    private fun extractLazyChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        val block = lambda?.bodyExpression ?: return emptyList()
        val templateNodes = mutableListOf<LayoutNode>()

        // Traverse statements declared inside the LazyListScope body
        for (statement in block.statements) {
            val callExpr = PsiExpressionUtils.unpackCall(statement)
            val callee = PsiExpressionUtils.unpackName(callExpr)

            when (callee) {
                // Case 1: Single item declaration: item { HeaderView() }
                "item" -> {
                    if (callExpr != null) {
                        val itemLambda = PsiExpressionUtils.findLambda(callExpr, "content")
                        val itemBlock = itemLambda?.bodyExpression
                        if (itemBlock != null) {
                            templateNodes.addAll(context.extractNodesFromBlock(itemBlock, context))
                        }
                    }
                }

                // Case 2: Templated collection items: items(list) { item -> MovieCard(item) } or items(count) { ... }
                "items", "itemsIndexed" -> {
                    if (callExpr != null) {
                        val itemsLambda = PsiExpressionUtils.findLambda(callExpr, "itemContent")
                        val itemsBlock = itemsLambda?.bodyExpression
                        if (itemsBlock != null) {
                            templateNodes.addAll(context.extractNodesFromBlock(itemsBlock, context))
                        }
                    }
                }

                // Case 3: Other composable calls or custom helper functions inside the scope
                else -> {
                    templateNodes.addAll(context.parseExpression(statement, context))
                }
            }
        }

        return templateNodes
    }
}
