package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.markOptional
import alanna.core.ir.markOptionalOverlay
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 adaptive navigation components:
 * `NavigationRail`, `NavigationRailItem`, `WideNavigationRail`, `ModalWideNavigationRail`,
 * `WideNavigationRailItem`, `ShortNavigationBar`, `ShortNavigationBarItem`,
 * `PermanentNavigationDrawer`, `DismissibleNavigationDrawer`, `ModalNavigationDrawer`,
 * `PermanentDrawerSheet`, `DismissibleDrawerSheet`, `ModalDrawerSheet`, and `NavigationDrawerItem`.
 */
class NavigationHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "NavigationRail",
        "NavigationRailItem",
        "WideNavigationRail",
        "ModalWideNavigationRail",
        "WideNavigationRailItem",
        "ShortNavigationBar",
        "ShortNavigationBarItem",
        "PermanentNavigationDrawer",
        "DismissibleNavigationDrawer",
        "ModalNavigationDrawer",
        "PermanentDrawerSheet",
        "DismissibleDrawerSheet",
        "ModalDrawerSheet",
        "NavigationDrawerItem"
    )

    /**
     * Reads a supported Material 3 navigation container or item into a [ContainerNode].
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "NavigationRail", "WideNavigationRail", "ModalWideNavigationRail" ->
                listOf(parseNavigationRail(callee, call, location, context))
            "NavigationRailItem" -> listOf(parseNavigationItem(callee, call, location, context, LayoutDirection.VERTICAL))
            "WideNavigationRailItem" -> {
                val expanded = PsiExpressionUtils.findArgumentExpression(call, "railExpanded")?.text
                val direction = if (expanded == "false") LayoutDirection.VERTICAL else LayoutDirection.HORIZONTAL
                listOf(parseNavigationItem(callee, call, location, context, direction))
            }
            "ShortNavigationBar" -> listOf(parseShortNavigationBar(call, location, context))
            "ShortNavigationBarItem" -> {
                val pos = PsiExpressionUtils.findArgumentExpression(call, "iconPosition")?.text.orEmpty()
                val direction = if (pos.contains("Start")) LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
                listOf(parseNavigationItem(callee, call, location, context, direction))
            }
            "PermanentNavigationDrawer" -> listOf(parseSideDrawer(callee, call, location, context, optionalDrawer = false))
            "DismissibleNavigationDrawer" -> listOf(parseSideDrawer(callee, call, location, context, optionalDrawer = true))
            "ModalNavigationDrawer" -> listOf(parseModalDrawer(call, location, context))
            "PermanentDrawerSheet", "DismissibleDrawerSheet", "ModalDrawerSheet" -> listOf(
                parseDrawerSheet(callee, call, location, context)
            )
            "NavigationDrawerItem" -> listOf(parseDrawerItem(call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Reads `NavigationRail` or `WideNavigationRail` as a vertical container holding its optional
     * `header` slot followed by its destination items.
     */
    private fun parseNavigationRail(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val header = HandlerExtractionUtils.extractSlot(call, "header", context)
        val content = HandlerExtractionUtils.extractChildren(call, context)
        val constraints = if (calleeName == "NavigationRail") {
            SizingConstraints(
                vertical = IrValue.Known(SizingRule.FILL()),
                minWidth = IrValue.Known(DimensionValue.Literal(context.material3.navigation.railMinWidthDp))
            )
        } else {
            SizingConstraints(vertical = IrValue.Known(SizingRule.FILL()))
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(NAV_SPACING_REASON),
            padding = IrValue.Unknown(NAV_PADDING_REASON),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = header + content,
            constraints = constraints,
            style = StyleProperties(background = IrValue.Unknown(NAV_COLOR_REASON)),
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads `ShortNavigationBar` as a full-width horizontal navigation bar with Material 3's 64dp minimum height.
     * Its items share the width equally, unless `arrangement` is set to something else than
     * `ShortNavigationBarArrangement.EqualWeight`.
     */
    private fun parseShortNavigationBar(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val items = HandlerExtractionUtils.extractChildren(call, context)
        val arrangement = PsiExpressionUtils.findArgumentExpression(call, "arrangement")?.text
        val hasEqualWeight = arrangement == null || arrangement.endsWith("EqualWeight") ||
            arrangement == "ShortNavigationBarDefaults.arrangement"
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown(NAV_SPACING_REASON),
            padding = IrValue.Unknown(NAV_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.SPACE_EVENLY),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = if (hasEqualWeight) items.map(HandlerExtractionUtils::fillFreeWidth) else items,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(context.material3.navigation.shortBarMinHeightDp))
            ),
            style = StyleProperties(background = IrValue.Unknown(NAV_COLOR_REASON)),
            sourceLocation = location,
            name = "ShortNavigationBar"
        )
    }

    /**
     * Reads a rail or short-bar navigation item (`icon` followed by `label`) in the requested orientation.
     */
    private fun parseNavigationItem(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext,
        direction: LayoutDirection
    ): ContainerNode {
        val iconNodes = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
        return ContainerNode(
            direction = IrValue.Known(direction),
            spacing = IrValue.Unknown(NAV_SPACING_REASON),
            padding = IrValue.Unknown(NAV_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = iconNodes + labelNodes,
            style = StyleProperties(background = IrValue.Unknown(NAV_COLOR_REASON)),
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads `PermanentNavigationDrawer` or `DismissibleNavigationDrawer` as a horizontal split
     * holding `drawerContent` on the start side and `content` next to it.
     */
    private fun parseSideDrawer(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext,
        optionalDrawer: Boolean
    ): ContainerNode {
        val rawDrawer = HandlerExtractionUtils.extractSlot(call, "drawerContent", context)
        val drawerNodes = if (optionalDrawer) rawDrawer.map(LayoutNode::markOptional) else rawDrawer
        val contentNodes = HandlerExtractionUtils.extractChildren(call, context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = drawerNodes + contentNodes,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FILL())
            ),
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads `ModalNavigationDrawer` as a full-screen vertical container holding the primary screen
     * `content` alongside `drawerContent` marked as an optional overlay.
     */
    private fun parseModalDrawer(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val contentNodes = HandlerExtractionUtils.extractChildren(call, context)
        val drawerNodes = HandlerExtractionUtils.extractSlot(call, "drawerContent", context)
            .map(LayoutNode::markOptionalOverlay)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = contentNodes + drawerNodes,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FILL())
            ),
            sourceLocation = location,
            name = "ModalNavigationDrawer"
        )
    }

    /**
     * Reads `PermanentDrawerSheet`, `DismissibleDrawerSheet`, or `ModalDrawerSheet` as a vertical
     * 360dp full-height sheet.
     */
    private fun parseDrawerSheet(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val children = HandlerExtractionUtils.extractChildren(call, context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Unknown(NAV_PADDING_REASON),
            children = children,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(context.material3.navigation.drawerWidthDp)),
                vertical = IrValue.Known(SizingRule.FILL())
            ),
            style = StyleProperties(background = IrValue.Unknown(NAV_COLOR_REASON)),
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads `NavigationDrawerItem` as a full-width 56dp horizontal row holding `icon`, `label`, and `badge`.
     */
    private fun parseDrawerItem(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val iconNodes = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
        val badgeNodes = HandlerExtractionUtils.extractSlot(call, "badge", context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown(NAV_SPACING_REASON),
            padding = IrValue.Unknown(NAV_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = iconNodes + labelNodes + badgeNodes,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(context.material3.navigation.drawerItemHeightDp))
            ),
            style = StyleProperties(background = IrValue.Unknown(NAV_COLOR_REASON)),
            sourceLocation = location,
            name = "NavigationDrawerItem"
        )
    }

    private companion object {
        const val NAV_SPACING_REASON = "Navigation component spacing is managed by Material 3"
        const val NAV_PADDING_REASON = "Navigation component padding is managed by Material 3"
        const val NAV_COLOR_REASON = "Navigation component color depends on selected state"
    }
}
