package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * Call handler for `Scaffold` and `BottomSheetScaffold` layout containers in Jetpack Compose.
 *
 * Unpacks named slots (`topBar`, `bottomBar`, `floatingActionButton`, `sheetContent`) and primary
 * content sequentially into a canonical [ContainerNode] with [LayoutDirection.VERTICAL], matching
 * the structural layout of top-level master screen frames in Figma.
 */
class ScaffoldHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Scaffold", "BottomSheetScaffold")

    /**
     * Maps `Scaffold` or `BottomSheetScaffold` to a vertical container that fills the screen, with
     * its top bar, content, bottom bar, floating action button, and optional overlay sheet content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val children = mutableListOf<LayoutNode>()

        // 1. Top navigation slot: topBar = { ... }
        children.addAll(HandlerExtractionUtils.extractSlot(call, "topBar", context))

        // 2. Primary screen content: { innerPadding -> ... } or content = { ... }
        children.addAll(extractContent(call, context))

        if (calleeName == "BottomSheetScaffold") {
            val sheetNodes = HandlerExtractionUtils.extractSlot(call, "sheetContent", context)
            val singleSheetContainer = sheetNodes.singleOrNull() as? ContainerNode
            if (singleSheetContainer != null) {
                children.add(singleSheetContainer.copy(isOverlay = true))
            } else if (sheetNodes.isNotEmpty()) {
                children.add(
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.VERTICAL),
                        children = sheetNodes,
                        sourceLocation = location,
                        name = "BottomSheetScaffoldSheet",
                        isOverlay = true
                    )
                )
            }
        } else {
            // 3. Bottom navigation slot: bottomBar = { ... }
            val bottomBar = HandlerExtractionUtils.extractSlot(call, "bottomBar", context)
            context.matchHints?.let { hints -> bottomBar.forEach(hints::markBottomBar) }
            children.addAll(bottomBar)

            // 4. Floating action button slot: floatingActionButton = { ... }
            children.addAll(HandlerExtractionUtils.extractSlot(call, "floatingActionButton", context))
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                sourceLocation = location,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.FILL())
                ),
                name = calleeName,
                role = ContainerRole.SCAFFOLD
            )
        )
    }

    /** Keeps the known horizontal edges of a zero-inset Scaffold's content padding. */
    private fun extractContent(call: KtCallExpression, context: TransformContext): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findLambda(call, "content")
            ?: return HandlerExtractionUtils.extractChildren(call, context)
        val parameter = if (lambda.functionLiteral.hasParameterSpecification()) {
            lambda.valueParameters.singleOrNull()?.name
        } else "it"
        if (parameter == null || !hasZeroHorizontalInsets(call)) {
            return HandlerExtractionUtils.extractChildren(call, context)
        }
        val padding = KtPsiFactory(call.project).createExpression(
            """PaddingValues(start = 0.dp, top = error("runtime top inset"), end = 0.dp, bottom = error("runtime bottom inset"))"""
        )
        val contentContext = context.copy(localDeclarations = context.localDeclarations + (parameter to padding))
        return HandlerExtractionUtils.extractChildren(call, contentContext)
    }

    /** Reads the left and right arguments of a literal WindowInsets call. */
    private fun hasZeroHorizontalInsets(call: KtCallExpression): Boolean {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "contentWindowInsets") ?: return false
        val insets = PsiExpressionUtils.extractCallExpression(argument) ?: return false
        if (PsiExpressionUtils.extractIdentifierName(insets) != "WindowInsets" || insets.valueArguments.isEmpty()) return false
        return listOf("left" to 0, "right" to 2).all { (edge, index) ->
            PsiExpressionUtils.findArgumentExpression(insets, edge, index)?.text in setOf("0", "0.dp")
        }
    }
}
