package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 tabs: `Tab` and `SecondaryTabRow`, with the defaults of
 * Material 3 1.4.0 (see `docs/material3-defaults.md`).
 * - `Tab(selected, onClick, text = { ... }, icon = { ... })` is a centred column of the icon and
 *   the text. The text has 16dp at each side, and the tab is at least 48dp tall, or 72dp with both
 *   an icon and a text. A `Tab` with a content lambda is a centred column of that content.
 * - `SecondaryTabRow(selectedTabIndex) { ... }` is a row that gives each tab the same width.
 *
 * The tab text style (`titleSmall`) is not applied, because Alanna does not pass a provided text
 * style on to `Text`. `PrimaryTabRow` and `TabRow` are not read.
 */
class TabHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Tab", "SecondaryTabRow")

    /**
     * Reads a tab or a tab row into a container.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> = when (PsiExpressionUtils.extractIdentifierName(call)) {
        "Tab" -> listOf(parseTab(call, location, context))
        "SecondaryTabRow" -> listOf(parseTabRow(call, location, context))
        else -> emptyList()
    }

    /**
     * Reads one tab. With `text` or `icon` slots the side padding and the minimum height follow
     * Material 3. With a content lambda, e.g. `Tab(selected, onClick) { Text("All") }`, only the
     * centred column is known.
     */
    private fun parseTab(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val icon = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val text = HandlerExtractionUtils.extractSlot(call, "text", context)
        // The arguments, not the read nodes, tell which overload is called: `text = { MyLabel() }` is
        // still the slot overload when `MyLabel` cannot be read and gives no nodes.
        val usesSlots = PsiExpressionUtils.findArgument(call, "text") != null ||
            PsiExpressionUtils.findArgument(call, "icon") != null
        val children = if (usesSlots) icon + text else HandlerExtractionUtils.extractChildren(call, context)
        // The 16dp sits around the text. The column centres its children, so on the tab it has the same effect.
        val padding = if (usesSlots && text.isNotEmpty()) {
            PaddingValues(startDp = TEXT_SIDE_PADDING_DP, endDp = TEXT_SIDE_PADDING_DP)
        } else {
            PaddingValues()
        }
        val minHeight: IrValue<DimensionValue> = when {
            !usesSlots -> IrValue.Absent
            icon.isNotEmpty() && text.isNotEmpty() -> IrValue.Known(DimensionValue.Literal(ICON_AND_TEXT_MIN_HEIGHT_DP))
            else -> IrValue.Known(DimensionValue.Literal(SINGLE_SLOT_MIN_HEIGHT_DP))
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(padding),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = children,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = minHeight
            ),
            sourceLocation = location,
            name = "Tab"
        )
    }

    /**
     * Reads `SecondaryTabRow(selectedTabIndex, tabs = { ... })`. The row is as wide as its parent and
     * splits that width equally between the tabs, so each tab gets weight 1. The indicator and the
     * divider are drawn on top and are not read.
     */
    private fun parseTabRow(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val tabs = PsiExpressionUtils.findLambda(call, "tabs")?.bodyExpression
            ?.let { context.extractNodesFromBlock(it, context) }
            ?: HandlerExtractionUtils.extractSlot(call, "tabs", context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = tabs.map(HandlerExtractionUtils::fillFreeWidth),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            sourceLocation = location,
            name = "SecondaryTabRow"
        )
    }

    private companion object {
        const val TEXT_SIDE_PADDING_DP: Float = 16f
        const val SINGLE_SLOT_MIN_HEIGHT_DP: Float = 48f
        const val ICON_AND_TEXT_MIN_HEIGHT_DP: Float = 72f
    }
}
