package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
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
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for badges in Jetpack Compose: `BadgedBox` and `Badge`.
 *
 * Maps `BadgedBox` into a canonical [ContainerNode] with [LayoutDirection.STACK] containing the primary
 * target content and the overlay badge, and maps `Badge` into a circular container with extracted indicator text.
 */
class BadgeHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "BadgedBox",
        "Badge"
    )

    /**
     * Reads either a badge or a badged box into the corresponding layout container.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()

        return if (calleeName == "BadgedBox") {
            handleBadgedBox(call, location, context)
        } else {
            handleBadge(call, location, context)
        }
    }

    /**
     * Stacks the main content and badge slot so the badge stays an overlay.
     */
    private fun handleBadgedBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val children = mutableListOf<LayoutNode>()

        // 1. Primary content (e.g. Icon inside BadgedBox { Icon(...) })
        children.addAll(HandlerExtractionUtils.extractChildren(call, context))

        // 2. Overlay badge slot: badge = { Badge { Text("3") } }
        children.addAll(HandlerExtractionUtils.extractSlot(call, "badge", context))

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.STACK),
                children = children,
                sourceLocation = location,
                name = "BadgedBox"
            )
        )
    }

    /**
     * Reads the badge content and its declared paint into a centered container.
     */
    private fun handleBadge(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val badgeDefaults = context.material3.badge
        val children = HandlerExtractionUtils.extractChildren(call, context)

        // Background color resolution (containerColor parameter, defaulting to Material 3's error role)
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
        val background = colorExpr?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(badgeDefaults.containerColor)))

        val constraints = if (children.isEmpty()) emptyBadgeSize(badgeDefaults) else contentBadgeSize(badgeDefaults)

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                padding = if (children.isEmpty()) {
                    IrValue.Absent
                } else {
                    IrValue.Known(PaddingValues(startDp = badgeDefaults.sidePaddingDp, endDp = badgeDefaults.sidePaddingDp))
                },
                children = children,
                sourceLocation = location,
                constraints = constraints,
                style = StyleProperties(
                    background = background,
                    cornerRadius = HandlerExtractionUtils.extractShape(call, context, CornerRadius.Circular)
                ),
                name = "Badge"
            )
        )
    }

    /** An empty badge is a dot with a fixed size, 6dp in Material 3. */
    private fun emptyBadgeSize(defaults: Material3Defaults.Badge) = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.FIXED(defaults.emptySizeDp)),
        vertical = IrValue.Known(SizingRule.FIXED(defaults.emptySizeDp))
    )

    /** A badge with content follows its content, but is at least 16dp wide and tall in Material 3. */
    private fun contentBadgeSize(defaults: Material3Defaults.Badge) = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.HUG),
        vertical = IrValue.Known(SizingRule.HUG),
        minWidth = IrValue.Known(DimensionValue.Literal(defaults.largeMinSizeDp)),
        minHeight = IrValue.Known(DimensionValue.Literal(defaults.largeMinSizeDp))
    )
}
