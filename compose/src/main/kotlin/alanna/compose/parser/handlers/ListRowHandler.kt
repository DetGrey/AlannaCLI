package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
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
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 list rows: `ListItem` and `DropdownMenuItem`.
 *
 * Both are read as a row of their slots with the Material 3 defaults
 * (see `docs/material3-defaults.md`):
 * - `ListItem` gives `Row { leading; Column { overline; headline; supporting }; trailing }` with 16dp
 *   at the sides, 16dp between the slots and a `surface` background. Its height depends on the
 *   number of lines (56, 72 or 88dp).
 * - `DropdownMenuItem` gives `Row { leadingIcon; text; trailingIcon }` with 12dp at the sides,
 *   12dp between the slots, at least 48dp tall and between 112dp and 280dp wide.
 *
 * The text style of the slots, e.g. `bodyLarge` for the headline, is not applied, because Alanna
 * does not pass a provided text style on to `Text`.
 */
class ListRowHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("ListItem", "DropdownMenuItem")

    /**
     * Reads a list row into a horizontal container with its slots in visual order.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> = when (PsiExpressionUtils.extractIdentifierName(call)) {
        "ListItem" -> listOf(parseListItem(call, location, context))
        "DropdownMenuItem" -> listOf(parseMenuItem(call, location, context))
        else -> emptyList()
    }

    /**
     * Reads `ListItem(headlineContent, modifier, overlineContent, supportingContent, leadingContent,
     * trailingContent)`. The texts sit in a column that takes the free width. The number of lines
     * sets the vertical padding and the minimum height:
     * - Headline only: one line, 8dp padding, at least 56dp.
     * - Overline and supporting text: three lines, 12dp padding, at least 88dp, children at the top.
     * - Overline or supporting text: two lines with 8dp padding and at least 72dp, unless the
     *   supporting text wraps, which only shows when the app runs. Padding and height are then unknown.
     */
    private fun parseListItem(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val listItemDefaults = context.material3.listItem
        val overline = HandlerExtractionUtils.extractSlot(call, "overlineContent", context, positionalIndex = 2)
        val headline = HandlerExtractionUtils.extractSlot(call, "headlineContent", context, positionalIndex = 0)
        val supporting = HandlerExtractionUtils.extractSlot(call, "supportingContent", context, positionalIndex = 3)
        val leading = HandlerExtractionUtils.extractSlot(call, "leadingContent", context, positionalIndex = 4)
        val trailing = HandlerExtractionUtils.extractSlot(call, "trailingContent", context, positionalIndex = 5)

        val texts = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = overline + headline + supporting,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            ),
            sourceLocation = location,
            name = "ListItem texts",
            role = ContainerRole.LAYOUT
        )
        val isThreeLine = overline.isNotEmpty() && supporting.isNotEmpty()
        val isOneLine = overline.isEmpty() && supporting.isEmpty()
        val verticalPadding: IrValue<DimensionValue> = when {
            isThreeLine -> IrValue.Known(DimensionValue.Literal(listItemDefaults.threeLineVerticalPaddingDp))
            isOneLine -> IrValue.Known(DimensionValue.Literal(listItemDefaults.verticalPaddingDp))
            else -> IrValue.Unknown(
                "ListItem uses ${listItemDefaults.threeLineVerticalPaddingDp.toInt()}dp instead of " +
                    "${listItemDefaults.verticalPaddingDp.toInt()}dp when the supporting text wraps"
            )
        }
        val minHeight: IrValue<DimensionValue> = when {
            isThreeLine -> IrValue.Known(DimensionValue.Literal(listItemDefaults.threeLineMinHeightDp))
            isOneLine -> IrValue.Known(DimensionValue.Literal(listItemDefaults.oneLineMinHeightDp))
            else -> IrValue.Unknown(
                "ListItem is ${listItemDefaults.threeLineMinHeightDp.toInt()}dp instead of " +
                    "${listItemDefaults.twoLineMinHeightDp.toInt()}dp tall when the supporting text wraps"
            )
        }
        val padding = PaddingValues(startDp = listItemDefaults.sidePaddingDp, endDp = listItemDefaults.sidePaddingDp)
            .withContribution(PaddingEdge.TOP, verticalPadding)
            .withContribution(PaddingEdge.BOTTOM, verticalPadding)
        val background = if (PsiExpressionUtils.findArgument(call, "colors") == null) {
            IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(listItemDefaults.containerColor)))
        } else {
            HandlerExtractionUtils.extractContainerColor(call, "ListItem color could not be read")
        }

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(listItemDefaults.slotGapDp)),
            padding = IrValue.Known(padding),
            alignment = Alignment(counter = IrValue.Known(if (isThreeLine) CounterAlignment.START else CounterAlignment.CENTER)),
            children = leading + texts + trailing,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = minHeight
            ),
            style = StyleProperties(background = background),
            sourceLocation = location,
            name = "ListItem"
        )
    }

    /**
     * Reads `DropdownMenuItem(text, onClick, modifier, leadingIcon, trailingIcon, enabled, colors,
     * contentPadding)`. The text takes the free width, so a trailing icon sits at the end. A
     * `contentPadding` argument replaces the 12dp side padding.
     */
    private fun parseMenuItem(call: KtCallExpression, location: SourceLocation, context: TransformContext): ContainerNode {
        val menuItemDefaults = context.material3.menuItem
        val leading = HandlerExtractionUtils.extractSlot(call, "leadingIcon", context, positionalIndex = 3)
        val text = HandlerExtractionUtils.extractSlot(call, "text", context, positionalIndex = 0)
            .map(HandlerExtractionUtils::fillFreeWidth)
        val trailing = HandlerExtractionUtils.extractSlot(call, "trailingIcon", context, positionalIndex = 4)
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context.effectiveDeclarations, positionalIndex = 7)
        val padding = if (contentPadding == IrValue.Absent) {
            IrValue.Known(PaddingValues(startDp = menuItemDefaults.sidePaddingDp, endDp = menuItemDefaults.sidePaddingDp))
        } else {
            contentPadding
        }

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(menuItemDefaults.slotGapDp)),
            padding = padding,
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = leading + text + trailing,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(menuItemDefaults.minHeightDp)),
                minWidth = IrValue.Known(DimensionValue.Literal(menuItemDefaults.minWidthDp)),
                maxWidth = IrValue.Known(DimensionValue.Literal(menuItemDefaults.maxWidthDp))
            ),
            sourceLocation = location,
            name = "DropdownMenuItem"
        )
    }
}
