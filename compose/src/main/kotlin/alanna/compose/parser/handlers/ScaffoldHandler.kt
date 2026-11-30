package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for `Scaffold` layout containers in Jetpack Compose.
 *
 * Unpacks named slots (`topBar`, `bottomBar`, `floatingActionButton`) and primary content
 * sequentially into a canonical [ContainerNode] with [LayoutDirection.VERTICAL], matching
 * the structural layout of top-level master screen frames in Figma.
 */
class ScaffoldHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Scaffold")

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
        children.addAll(HandlerExtractionUtils.extractChildren(call, context))

        // 3. Bottom navigation slot: bottomBar = { ... }
        children.addAll(HandlerExtractionUtils.extractSlot(call, "bottomBar", context))

        // 4. Floating action button slot: floatingActionButton = { ... }
        children.addAll(HandlerExtractionUtils.extractSlot(call, "floatingActionButton", context))

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                sourceLocation = location,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.FILL())
                ),
                name = calleeName
            )
        )
    }
}
