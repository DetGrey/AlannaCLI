package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for top and bottom navigation bars in Jetpack Compose:
 * `TopAppBar`, `CenterAlignedTopAppBar`, `MediumTopAppBar`, `LargeTopAppBar`,
 * `BottomAppBar`, and `NavigationBar`.
 *
 * Maps navigation bars into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL],
 * default full-width horizontal sizing (`FILL`), and extracted navigation icons, titles, actions,
 * and bottom navigation items.
 */
class AppBarHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "TopAppBar",
        "CenterAlignedTopAppBar",
        "MediumTopAppBar",
        "LargeTopAppBar",
        "BottomAppBar",
        "NavigationBar",
        "NavigationBarItem",
        "AppBarRow",
        "AppBarColumn"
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

        return when {
            calleeName == "NavigationBarItem" -> listOf(parseNavigationBarItem(call, location, context))
            calleeName == "AppBarRow" || calleeName == "AppBarColumn" ->
                listOf(parseAppBarOverflowGroup(calleeName, call, location, context))
            calleeName in TWO_ROW_TOP_APP_BARS -> handleTwoRowTopAppBar(calleeName, call, location, context)
            isTopAppBar(calleeName) -> handleTopAppBar(calleeName, call, location, context)
            else -> handleBottomBar(calleeName, call, location, context)
        }
    }

    /**
     * Reads `AppBarRow` or `AppBarColumn` by extracting visible DSL items (`clickableItem`,
     * `toggleableItem`, `customItem`) and appending `overflowIndicator` when `maxItemCount` caps them.
     */
    private fun parseAppBarOverflowGroup(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val direction = if (calleeName == "AppBarRow") LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
        val body = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        val itemGroups = body?.statements.orEmpty().mapNotNull { statement ->
            val itemCall = PsiExpressionUtils.extractCallExpression(statement) ?: return@mapNotNull null
            extractAppBarDslItem(itemCall, context)
        }
        val maxItems = PsiExpressionUtils.findArgumentExpression(call, "maxItemCount")
            ?.let { PsiExpressionUtils.resolveValue(it, context.effectiveDeclarations).text.toIntOrNull() }
        val children = if (maxItems != null && maxItems > 0 && itemGroups.size > maxItems) {
            itemGroups.take(maxItems - 1).flatten() +
                HandlerExtractionUtils.extractSlot(call, "overflowIndicator", context)
        } else {
            itemGroups.flatten()
        }
        return ContainerNode(
            direction = IrValue.Known(direction),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = children,
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAYOUT
        )
    }

    /** Extracts the visible icon or custom content slot from one `AppBarRow`/`AppBarColumn` DSL item. */
    private fun extractAppBarDslItem(itemCall: KtCallExpression, context: TransformContext): List<LayoutNode>? =
        when (PsiExpressionUtils.extractIdentifierName(itemCall)) {
            "clickableItem", "toggleableItem" -> HandlerExtractionUtils.extractSlot(itemCall, "icon", context)
            "customItem" -> HandlerExtractionUtils.extractSlot(itemCall, "appbarContent", context)
            else -> null
        }

    /**
     * Flattens an unstyled, unpadded, unsized `AppBarRow` placed directly inside a top app bar's
     * horizontal `actions` slot so its visible items sit directly in the bar.
     */
    private fun flattenInlineAppBarRow(node: LayoutNode): List<LayoutNode> {
        val container = node as? ContainerNode ?: return listOf(node)
        val isPlainAppBarRow = container.name == "AppBarRow" &&
            container.direction == IrValue.Known(LayoutDirection.HORIZONTAL) &&
            container.style.isUnset &&
            container.padding == IrValue.Known(PaddingValues()) &&
            container.constraints == SizingConstraints()
        return if (isPlainAppBarRow) container.children else listOf(node)
    }

    /**
     * Reads a single `NavigationBarItem` (`icon` followed by `label`) into a centered vertical container.
     * Registered as a top-level callee so items inside `forEach`/`for`/`repeat` loops parse identically
     * to direct children of `NavigationBar`.
     */
    private fun parseNavigationBarItem(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val iconNodes = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown("Material NavigationBarItem internal spacing is managed by Material 3"),
            padding = IrValue.Unknown("Material NavigationBarItem internal padding is managed by Material 3"),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = iconNodes + labelNodes,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            ),
            sourceLocation = location,
            name = "NavigationBarItem"
        )
    }

    /**
     * Maps `MediumTopAppBar` (112dp) and `LargeTopAppBar` (152dp) into a two-row vertical
     * container: an upper horizontal action row (`navigationIcon` and `actions`) followed by the
     * expanded `title` row below.
     */
    private fun handleTwoRowTopAppBar(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val topAppBarDefaults = context.material3.topAppBar
        val navIcons = HandlerExtractionUtils.extractSlot(call, "navigationIcon", context)
        val actions = HandlerExtractionUtils.extractSlot(call, "actions", context).flatMap(::flattenInlineAppBarRow)
        val title = HandlerExtractionUtils.extractSlot(call, "title", context)

        val children = buildList {
            if (navIcons.isNotEmpty() || actions.isNotEmpty()) {
                add(
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                        spacing = IrValue.Unknown("Material TopAppBar action row spacing is managed by Material 3"),
                        alignment = Alignment(
                            primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN),
                            counter = IrValue.Known(CounterAlignment.CENTER)
                        ),
                        children = navIcons + actions,
                        sourceLocation = location,
                        name = "${calleeName}ActionRow",
                        constraints = FULL_WIDTH_DEFAULT_CONSTRAINTS
                    )
                )
            }
            addAll(title)
        }

        val heightDp = if (calleeName == "MediumTopAppBar") {
            topAppBarDefaults.mediumHeightDp
        } else {
            topAppBarDefaults.largeHeightDp
        }
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                spacing = IrValue.Unknown("Material TopAppBar vertical row spacing is managed by Material 3"),
                padding = IrValue.Unknown("Material TopAppBar padding is managed by Material 3"),
                alignment = Alignment(primary = IrValue.Unknown("Material TopAppBar vertical alignment is managed by Material 3")),
                children = children,
                sourceLocation = location,
                name = calleeName,
                role = ContainerRole.TOP_APP_BAR,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.FIXED(heightDp))
                )
            )
        )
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
        val actions = HandlerExtractionUtils.extractSlot(call, "actions", context).flatMap(::flattenInlineAppBarRow)
        children.addAll(actions)

        val primaryAlign: IrValue<PrimaryAlignment> = when {
            calleeName == "CenterAlignedTopAppBar" -> IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)
            actions.isNotEmpty() -> IrValue.Unknown("Material TopAppBar slot alignment is managed by Material 3")
            else -> IrValue.Known(PrimaryAlignment.START)
        }
        val constraints = if (calleeName == "TopAppBar" || calleeName == "CenterAlignedTopAppBar") {
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(context.material3.topAppBar.heightDp))
            )
        } else {
            FULL_WIDTH_DEFAULT_CONSTRAINTS
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                // Material places the navigation icon, title, and actions with its own insets, not a uniform gap.
                spacing = IrValue.Unknown("Material TopAppBar slot spacing is managed by Material 3"),
                padding = TOP_APP_BAR_DEFAULT_PADDING,
                alignment = Alignment(primary = primaryAlign, counter = IrValue.Known(CounterAlignment.CENTER)),
                children = children,
                sourceLocation = location,
                name = calleeName,
                role = ContainerRole.TOP_APP_BAR,
                constraints = constraints
            )
        )
    }

    /**
     * Reads the visible content of a bottom bar from an inline or forwarded `content` slot and
     * lays it out horizontally.
     *
     * @param calleeName Name of the bottom bar composable (`BottomAppBar` or `NavigationBar`).
     * @param call Bottom bar call expression.
     * @param location 1-based source location of [call].
     * @param context Active transformation context.
     * @return Single-element list containing the mapped bottom bar [ContainerNode].
     */
    private fun handleBottomBar(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val inlineBlock = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        val (block, blockContext) = if (inlineBlock != null) {
            inlineBlock to context
        } else {
            val slot = HandlerExtractionUtils.resolveForwardedSlot(call, "content", context)
            slot?.markConsumed()
            slot?.body to (slot?.callerContext ?: context)
        }
        val children = mutableListOf<LayoutNode>()

        if (block != null) {
            for (statement in block.statements) {
                children.addAll(blockContext.parseExpression(statement, blockContext))
            }
        }

        val constraints = if (calleeName == "NavigationBar") {
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(context.material3.navigation.barMinHeightDp))
            )
        } else {
            FULL_WIDTH_DEFAULT_CONSTRAINTS
        }
        val style = if (calleeName == "NavigationBar") {
            val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
                ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
                ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(context.material3.navigation.barContainerColor)))
            StyleProperties(background = background)
        } else {
            StyleProperties()
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN), counter = IrValue.Known(CounterAlignment.CENTER)),
                children = children,
                sourceLocation = location,
                name = calleeName,
                constraints = constraints,
                style = style
            )
        )
    }

    private companion object {
        val TWO_ROW_TOP_APP_BARS: Set<String> = setOf("MediumTopAppBar", "LargeTopAppBar")
        val FULL_WIDTH_DEFAULT_CONSTRAINTS = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        // Material 3 distributes top bar horizontal edge insets across bar padding, IconButton touch targets, and title inset.
        val MATERIAL_HORIZONTAL_INSET_UNKNOWN: IrValue<DimensionValue> =
            IrValue.Unknown("Material TopAppBar horizontal inset is managed by Material 3")
        val TOP_APP_BAR_DEFAULT_PADDING: IrValue<PaddingValues> = IrValue.Known(
            PaddingValues()
                .withContribution(PaddingEdge.START, MATERIAL_HORIZONTAL_INSET_UNKNOWN)
                .withContribution(PaddingEdge.END, MATERIAL_HORIZONTAL_INSET_UNKNOWN)
        )
    }
}
