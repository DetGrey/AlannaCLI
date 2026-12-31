package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 tabs: `Tab`, fixed tab rows (`TabRow`, `PrimaryTabRow`,
 * `SecondaryTabRow`), and scrollable tab rows (`ScrollableTabRow`, `PrimaryScrollableTabRow`,
 * `SecondaryScrollableTabRow`), with the Material 3 defaults (see `docs/material3-defaults.md`).
 * - `Tab(selected, onClick, text = { ... }, icon = { ... })` is a centred column of the icon and
 *   the text. The text has 16dp at each side, and the tab is at least 48dp tall, or 72dp with both
 *   an icon and a text. A `Tab` with a content lambda is a centred column of that content.
 * - Fixed tab rows split the available width equally between tabs (weight 1 each).
 * - Scrollable tab rows give each tab the width of its content, at least 90dp, and apply `edgePadding` (default 52dp).
 *
 * The tab text style (`titleSmall`) is not applied, because Alanna does not pass a provided text
 * style on to `Text`. The indicator and divider are drawn on top and are not read.
 */
class TabHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Tab",
        "LeadingIconTab",
        "TabRow",
        "PrimaryTabRow",
        "SecondaryTabRow",
        "ScrollableTabRow",
        "PrimaryScrollableTabRow",
        "SecondaryScrollableTabRow"
    )

    /**
     * Reads a tab or a tab row into a container.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "Tab" -> listOf(parseTab(call, location, context))
            "LeadingIconTab" -> listOf(parseLeadingIconTab(call, location, context))
            in FIXED_TAB_ROWS -> listOf(parseTabRow(callee, call, location, context, scrollable = false))
            in SCROLLABLE_TAB_ROWS -> listOf(parseTabRow(callee, call, location, context, scrollable = true))
            else -> emptyList()
        }
    }

    /**
     * Reads `LeadingIconTab` as a centered horizontal row (`icon` followed by `text`) with Material 3's
     * 16dp horizontal padding and 48dp minimum height.
     */
    private fun parseLeadingIconTab(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val tabDefaults = context.material3.tab
        val icon = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val text = HandlerExtractionUtils.extractSlot(call, "text", context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown("LeadingIconTab icon-to-text spacing is managed by Material 3"),
            padding = IrValue.Known(
                PaddingValues(startDp = tabDefaults.textSidePaddingDp, endDp = tabDefaults.textSidePaddingDp)
            ),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = icon + text,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(tabDefaults.singleSlotMinHeightDp))
            ),
            sourceLocation = location,
            name = "LeadingIconTab"
        )
    }

    /**
     * Reads one tab. With `text` or `icon` slots the side padding and the minimum height follow
     * Material 3. With a content lambda, e.g. `Tab(selected, onClick) { Text("All") }`, only the
     * centred column is known.
     */
    private fun parseTab(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val tabDefaults = context.material3.tab
        val icon = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val text = HandlerExtractionUtils.extractSlot(call, "text", context)
        // The arguments, not the read nodes, tell which overload is called: `text = { MyLabel() }` is
        // still the slot overload when `MyLabel` cannot be read and gives no nodes.
        val usesSlots = PsiExpressionUtils.findArgument(call, "text") != null ||
            PsiExpressionUtils.findArgument(call, "icon") != null
        val children = if (usesSlots) icon + text else HandlerExtractionUtils.extractChildren(call, context)
        // The 16dp sits around the text. The column centres its children, so on the tab it has the same effect.
        val padding = if (usesSlots && text.isNotEmpty()) {
            PaddingValues(startDp = tabDefaults.textSidePaddingDp, endDp = tabDefaults.textSidePaddingDp)
        } else {
            PaddingValues()
        }
        val minHeight: IrValue<DimensionValue> = when {
            !usesSlots -> IrValue.Absent
            icon.isNotEmpty() && text.isNotEmpty() -> IrValue.Known(DimensionValue.Literal(tabDefaults.iconAndTextMinHeightDp))
            else -> IrValue.Known(DimensionValue.Literal(tabDefaults.singleSlotMinHeightDp))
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
     * Reads a fixed or scrollable Material 3 tab row (`tabs = { ... }`). Fixed rows split the
     * parent's width equally across tabs; scrollable rows let each tab follow its content (see
     * [followContentWidth]) and apply `edgePadding` (defaulting to Material 3's 52dp start/end inset).
     * Both carry Material 3's default 48dp minimum tab height, and all tabs get the height of the highest tab
     * (see [followRowHeight]).
     */
    private fun parseTabRow(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext,
        scrollable: Boolean
    ): ContainerNode {
        val tabs = PsiExpressionUtils.findLambda(call, "tabs")?.bodyExpression
            ?.let { context.extractNodesFromBlock(it, context) }
            ?: HandlerExtractionUtils.extractSlot(call, "tabs", context)
        val sized = tabs.map(::followRowHeight)
        val children = if (scrollable) {
            val minWidth = extractMinTabWidth(call, context)
            sized.map { followContentWidth(it, minWidth) }
        } else {
            sized.map(HandlerExtractionUtils::fillFreeWidth)
        }
        val padding = if (scrollable) extractScrollableEdgePadding(call, context) else IrValue.Known(PaddingValues())
        val tabDefaults = context.material3.tab
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = padding,
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = children,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(tabDefaults.singleSlotMinHeightDp))
            ),
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.TAB_ROW
        )
    }

    /**
     * Gives a tab in a scrollable row the width of its content, but at least [minWidth]. A loop gets it on each tab
     * it repeats. Other nodes are returned unchanged.
     */
    private fun followContentWidth(tab: LayoutNode, minWidth: IrValue<DimensionValue>): LayoutNode = when (tab) {
        is ContainerNode -> tab.copy(
            constraints = tab.constraints.copy(horizontal = IrValue.Known(SizingRule.HUG), minWidth = minWidth)
        )
        is RepeatNode -> tab.copy(nodes = tab.nodes.map { followContentWidth(it, minWidth) })
        else -> tab
    }

    /**
     * Marks the height of a tab as decided by the row, which gives every tab the height of the highest one. A loop
     * gets it on each tab it repeats. A tab with a fixed height of its own and other nodes are returned unchanged.
     */
    private fun followRowHeight(tab: LayoutNode): LayoutNode = when (tab) {
        is ContainerNode -> if (tab.constraints.vertical.knownValue() is SizingRule.FIXED) {
            tab
        } else {
            tab.copy(constraints = tab.constraints.copy(vertical = IrValue.Unknown(ROW_HEIGHT_REASON)))
        }
        is RepeatNode -> tab.copy(nodes = tab.nodes.map(::followRowHeight))
        else -> tab
    }

    /** Reads `minTabWidth` on a scrollable tab row, or returns Material 3's 90dp when it is omitted. */
    private fun extractMinTabWidth(call: KtCallExpression, context: TransformContext): IrValue<DimensionValue> {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "minTabWidth")
            ?: return IrValue.Known(DimensionValue.Literal(context.material3.tab.scrollableMinWidthDp))
        return ComposeValueParser.extractDimension(argument, context.effectiveDeclarations)
            .knownOrUnknown("Scrollable tab row minTabWidth could not be read")
    }

    /**
     * Reads `edgePadding` on a scrollable tab row into start/end padding, defaulting to Material 3's
     * 52dp when omitted.
     */
    private fun extractScrollableEdgePadding(call: KtCallExpression, context: TransformContext): IrValue<PaddingValues> {
        val tabDefaults = context.material3.tab
        val edgeExpr = PsiExpressionUtils.findArgumentExpression(call, "edgePadding")
            ?: return IrValue.Known(
                PaddingValues(
                    startDp = tabDefaults.scrollableEdgePaddingDp,
                    endDp = tabDefaults.scrollableEdgePaddingDp
                )
            )
        val edgeDim = ComposeValueParser.extractDimension(edgeExpr, context.effectiveDeclarations)
            ?: return IrValue.Unknown("Scrollable tab row edgePadding could not be read")
        val edgeValue = IrValue.Known(edgeDim)
        return IrValue.Known(
            PaddingValues()
                .withContribution(PaddingEdge.START, edgeValue)
                .withContribution(PaddingEdge.END, edgeValue)
        )
    }

    private companion object {
        const val ROW_HEIGHT_REASON = "Every tab gets the height of the highest tab in the row"
        val FIXED_TAB_ROWS: Set<String> = setOf("TabRow", "PrimaryTabRow", "SecondaryTabRow")
        val SCROLLABLE_TAB_ROWS: Set<String> = setOf("ScrollableTabRow", "PrimaryScrollableTabRow", "SecondaryScrollableTabRow")
    }
}
