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
import alanna.core.ir.knownValue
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

    private val buttonHandler = ButtonHandler()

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
            calleeName == "BottomAppBar" -> listOf(parseBottomAppBar(call, location, context))
            else -> listOf(parseNavigationBar(call, location, context))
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

    /**
     * Reads the visible part of one `AppBarRow`/`AppBarColumn` DSL item. Material 3 shows the icon of a
     * `clickableItem` in an `IconButton` and the icon of a `toggleableItem` in an `IconToggleButton`. A
     * `customItem` shows its content as it is.
     *
     * @return The nodes of the item, or `null` when [itemCall] is another call.
     */
    private fun extractAppBarDslItem(itemCall: KtCallExpression, context: TransformContext): List<LayoutNode>? =
        when (PsiExpressionUtils.extractIdentifierName(itemCall)) {
            "clickableItem" -> extractIconItem("IconButton", itemCall, context)
            "toggleableItem" -> extractIconItem("IconToggleButton", itemCall, context)
            "customItem" -> HandlerExtractionUtils.extractSlot(itemCall, "appbarContent", context)
            else -> null
        }

    /** Reads the `icon` slot of [itemCall] inside the button [buttonName]. An icon that cannot be read gives no nodes. */
    private fun extractIconItem(
        buttonName: String,
        itemCall: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val icon = HandlerExtractionUtils.extractSlot(itemCall, "icon", context)
        val iconLocation = icon.firstOrNull()?.sourceLocation ?: return icon
        return listOf(buttonHandler.iconButtonAround(buttonName, icon, iconLocation, context))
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
                style = StyleProperties(background = extractTopAppBarBackground(call, context)),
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
                style = StyleProperties(background = extractTopAppBarBackground(call, context)),
                constraints = constraints
            )
        )
    }

    /**
     * Reads `containerColor` from a top app bar's `colors` parameter, falling back to Material 3's
     * default `surface` role when `colors` is omitted.
     */
    private fun extractTopAppBarBackground(call: KtCallExpression, context: TransformContext): IrValue<BackgroundStyle> {
        if (PsiExpressionUtils.findArgument(call, "colors") == null) {
            return IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(context.material3.topAppBar.containerColor)))
        }
        return HandlerExtractionUtils.extractContainerColor(call, context, "TopAppBar container color could not be read")
    }

    /**
     * Reads a `NavigationBar` into a row with its items, at least as tall as the Material 3 default.
     */
    private fun parseNavigationBar(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val defaults = context.material3.navigation
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN), counter = IrValue.Known(CounterAlignment.CENTER)),
            children = extractBarContent(call, context),
            sourceLocation = location,
            name = "NavigationBar",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(defaults.barMinHeightDp))
            ),
            style = StyleProperties(background = extractBarBackground(call, defaults.barContainerColor, context))
        )
    }

    /**
     * Reads a `BottomAppBar` into a row with a fixed height and its content at the start. There are two forms:
     * - `BottomAppBar { ... }` gives the content of the lambda.
     * - `BottomAppBar(actions = { ... }, floatingActionButton = { ... })` gives the actions in a row that fills the
     *   free width, and then the button. Without a button, the actions are placed directly in the bar.
     */
    private fun parseBottomAppBar(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val defaults = context.material3.bottomAppBar
        val fab = HandlerExtractionUtils.extractSlot(call, "floatingActionButton", context)
        val content = if (fab.isEmpty() && PsiExpressionUtils.findArgument(call, "actions") == null) {
            extractBarContent(call, context)
        } else {
            HandlerExtractionUtils.extractSlot(call, "actions", context, positionalIndex = 0)
        }
        val children = if (fab.isEmpty()) content else listOf(actionRow(content, location)) + fab

        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context).takeUnless { it == IrValue.Absent }
            ?: IrValue.Known(
                PaddingValues(startDp = defaults.contentPaddingDp, topDp = defaults.contentPaddingDp, endDp = defaults.contentPaddingDp)
            )
        // Material adds the space after the button inside the bar, so it is drawn as part of the bar's end padding.
        val fabInset = DimensionValue.Literal(if (fab.isEmpty()) 0f else defaults.fabEndPaddingDp)
        val padding = contentPadding.knownValue()
            ?.let { IrValue.Known(it.withContribution(PaddingEdge.END, IrValue.Known(fabInset))) }
            ?: contentPadding
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = padding,
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)),
            children = children,
            sourceLocation = location,
            name = "BottomAppBar",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(defaults.heightDp))
            ),
            style = StyleProperties(background = extractBarBackground(call, defaults.containerColor, context))
        )
    }

    /** The row that holds the [actions] of a `BottomAppBar` and pushes the floating action button to the end. */
    private fun actionRow(actions: List<LayoutNode>, location: SourceLocation): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)),
        children = actions,
        sourceLocation = location,
        name = "BottomAppBarActionRow",
        role = ContainerRole.LAYOUT,
        constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
    )

    /**
     * Reads the content of a bottom bar from its lambda, e.g. `NavigationBar { ... }`, or from a lambda the
     * surrounding composable was given, e.g. `NavigationBar(content = items)`.
     */
    private fun extractBarContent(call: KtCallExpression, context: TransformContext): List<LayoutNode> {
        val inlineBlock = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        val slot = if (inlineBlock == null) HandlerExtractionUtils.resolveForwardedSlot(call, "content", context) else null
        slot?.markConsumed()
        val block = inlineBlock ?: slot?.body ?: return emptyList()
        val blockContext = slot?.callerContext ?: context
        return block.statements.flatMap { blockContext.parseExpression(it, blockContext) }
    }

    /** Reads the `containerColor` of a bottom bar, or uses the Material 3 colour role [defaultRole]. */
    private fun extractBarBackground(call: KtCallExpression, defaultRole: String, context: TransformContext): IrValue<BackgroundStyle> =
        PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(defaultRole)))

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
