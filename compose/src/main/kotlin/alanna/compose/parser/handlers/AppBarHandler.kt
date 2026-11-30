package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for top and bottom navigation bars in Jetpack Compose:
 * `TopAppBar`, `CenterAlignedTopAppBar`, `MediumTopAppBar`, `LargeTopAppBar`,
 * `BottomAppBar`, and `NavigationBar`.
 *
 * Maps navigation bars into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL],
 * default full-width horizontal sizing (`FILL`), and extracted navigation icons, titles, actions,
 * and bottom navigation items (RC-24).
 */
class AppBarHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "TopAppBar",
        "CenterAlignedTopAppBar",
        "MediumTopAppBar",
        "LargeTopAppBar",
        "BottomAppBar",
        "NavigationBar"
    )

    /**
     * Reads a supported app bar call into a container with its visible content slots.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        return if (isTopAppBar(calleeName)) {
            handleTopAppBar(calleeName, call, location, context)
        } else {
            handleBottomBar(calleeName, call, location, context)
        }
    }

    private fun isTopAppBar(calleeName: String): Boolean =
        calleeName.endsWith("TopAppBar")

    /**
     * Collects navigation, title, and action slots in their visual order for a top app bar.
     */
    private fun handleTopAppBar(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val children = mutableListOf<LayoutNode>()

        // 1. Navigation icon slot (e.g. back button / drawer trigger)
        children.addAll(HandlerExtractionUtils.extractSlot(call, "navigationIcon", context))

        // 2. Title slot
        children.addAll(HandlerExtractionUtils.extractSlot(call, "title", context))

        // 3. Actions slot (e.g. search, overflow menu)
        children.addAll(HandlerExtractionUtils.extractSlot(call, "actions", context))

        val primaryAlign = if (calleeName == "CenterAlignedTopAppBar") {
            PrimaryAlignment.SPACE_BETWEEN
        } else {
            PrimaryAlignment.START
        }
        val constraints = if (calleeName == "TopAppBar" || calleeName == "CenterAlignedTopAppBar") {
            SMALL_TOP_APP_BAR_CONSTRAINTS
        } else {
            FULL_WIDTH_DEFAULT_CONSTRAINTS
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(primary = IrValue.Known(primaryAlign), counter = IrValue.Known(CounterAlignment.CENTER)),
                children = children,
                sourceLocation = location,
                name = calleeName,
                constraints = constraints
            )
        )
    }

    /**
     * Reads the visible content of a bottom bar and lays it out horizontally.
     */
    private fun handleBottomBar(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        val block = lambda?.bodyExpression
        val children = mutableListOf<LayoutNode>()

        if (block != null) {
            for (statement in block.statements) {
                val itemCall = PsiExpressionUtils.extractCallExpression(statement)
                val callee = PsiExpressionUtils.extractIdentifierName(itemCall)
                if (itemCall != null && callee == "NavigationBarItem") {
                    val itemLoc = context.extractSourceLocation(itemCall, context)
                    val iconNodes = HandlerExtractionUtils.extractSlot(itemCall, "icon", context)
                    val labelNodes = HandlerExtractionUtils.extractSlot(itemCall, "label", context)

                    children.add(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.VERTICAL),
                            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)),
                            children = iconNodes + labelNodes,
                            sourceLocation = itemLoc,
                            name = "NavigationBarItem"
                        )
                    )
                } else {
                    children.addAll(context.parseExpression(statement, context))
                }
            }
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN), counter = IrValue.Known(CounterAlignment.CENTER)),
                children = children,
                sourceLocation = location,
                name = calleeName,
                constraints = FULL_WIDTH_DEFAULT_CONSTRAINTS
            )
        )
    }

    private companion object {
        val FULL_WIDTH_DEFAULT_CONSTRAINTS = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        val SMALL_TOP_APP_BAR_CONSTRAINTS = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FILL()),
            vertical = IrValue.Known(SizingRule.FIXED(64f))
        )
    }
}
