package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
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
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 list rows and row wrappers: `ListItem`, `DropdownMenuItem`, and
 * `SwipeToDismissBox` (which emits its primary resting content and ignores swipe background content).
 *
 * Both are read as a row of their slots with the Material 3 defaults
 * (see `docs/material3-defaults.md`):
 * - `ListItem` gives `Row { leading; Column { overline; headline; supporting }; trailing }` with 16dp
 *   at the sides, 16dp between the slots and a `surface` background. Its height depends on the
 *   number of lines (56, 72 or 88dp). A single headline text sits directly in the row, and several
 *   texts without `leadingContent` and `trailingContent` give one column.
 * - `DropdownMenuItem` gives `Row { leadingIcon; text; trailingIcon }` with 12dp at the sides,
 *   12dp between the slots, at least 48dp tall and between 112dp and 280dp wide.
 *
 * The text style of the slots, e.g. `bodyLarge` for the headline, is not applied, because Alanna
 * does not pass a provided text style on to `Text`.
 */
class ListRowHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("ListItem", "DropdownMenuItem", "SwipeToDismissBox")

    /**
     * Reads a list row into a horizontal container with its slots in visual order, or unwraps
     * `SwipeToDismissBox` to its resting content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> = when (PsiExpressionUtils.extractIdentifierName(call)) {
        "ListItem" -> listOf(parseListItem(call, location, context))
        "DropdownMenuItem" -> listOf(parseMenuItem(call, location, context))
        "SwipeToDismissBox" -> parseSwipeToDismissBox(call, location, context)
        else -> emptyList()
    }

    /**
     * Reads `SwipeToDismissBox`'s resting `content` (`RowScope`), unwrapping a single child directly
     * and wrapping multiple direct children in a horizontal layout container.
     */
    private fun parseSwipeToDismissBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val children = HandlerExtractionUtils.extractChildren(call, context)
        if (children.size <= 1) return children
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                children = children,
                sourceLocation = location,
                name = "SwipeToDismissBox",
                role = ContainerRole.LAYOUT
            )
        )
    }

    /**
     * Reads `ListItem(headlineContent, modifier, overlineContent, supportingContent, leadingContent,
     * trailingContent)`. See [arrangeListItemSlots] for how the slots are placed. The number of lines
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
            HandlerExtractionUtils.extractContainerColor(call, context, "ListItem color could not be read")
        }

        val item = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(padding),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = minHeight
            ),
            style = StyleProperties(background = background),
            sourceLocation = location,
            name = "ListItem"
        )
        return arrangeListItemSlots(item, leading, overline + headline + supporting, trailing, isThreeLine, listItemDefaults.slotGapDp)
    }

    /**
     * Places the slots of a `ListItem` in [item]:
     * - Several texts and no other slot: one column of the texts, since there is nothing beside them.
     *   The texts of a plain `Column` in a slot are placed directly in it, see [plainColumnChildren].
     * - One headline text: directly in the row, filling the free width.
     * - Otherwise: a row with the texts in a column that fills the free width.
     *
     * @param item Horizontal list item with its padding, size and background, but no children.
     * @param leading Nodes of `leadingContent`.
     * @param texts Nodes of the overline, headline and supporting slots in visual order.
     * @param trailing Nodes of `trailingContent`.
     * @param isThreeLine `true` when Material places the content at the top instead of the centre.
     * @param slotGapDp Gap between the leading slot, the texts and the trailing slot.
     * @return [item] with its slots, spacing and alignment, turned vertical when it is one column.
     */
    private fun arrangeListItemSlots(
        item: ContainerNode,
        leading: List<LayoutNode>,
        texts: List<LayoutNode>,
        trailing: List<LayoutNode>,
        isThreeLine: Boolean,
        slotGapDp: Float
    ): ContainerNode {
        if (texts.size > 1 && leading.isEmpty() && trailing.isEmpty()) {
            return item.copy(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                alignment = Alignment(
                    primary = IrValue.Known(if (isThreeLine) PrimaryAlignment.START else PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.START)
                ),
                children = texts.flatMap { plainColumnChildren(it) ?: listOf(it) }
            )
        }
        // A choice or a loop can hold several elements, so only a single plain node leaves the column out.
        val onlyText = texts.singleOrNull()
        val body = if (onlyText is TextNode || onlyText is ContainerNode || onlyText is LeafNode) {
            onlyText
        } else {
            // The column has no name, because it is not in the code. A made-up name would count as a different
            // label than the design layer's name and keep the two from being paired.
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = texts,
                sourceLocation = item.sourceLocation,
                role = ContainerRole.LAYOUT
            )
        }
        return item.copy(
            spacing = IrValue.Known(Spacing.Uniform(slotGapDp)),
            alignment = Alignment(counter = IrValue.Known(if (isThreeLine) CounterAlignment.START else CounterAlignment.CENTER)),
            children = leading + HandlerExtractionUtils.fillFreeWidth(body) + trailing
        )
    }

    /**
     * Returns the children of a `Column { ... }` that only stacks them from the start edge, so that
     * leaving it out of another column draws the same. Returns `null` for any other node, such as a
     * column with a modifier, a gap, centred children or a value that could not be read.
     */
    private fun plainColumnChildren(node: LayoutNode): List<LayoutNode>? {
        if (node !is ContainerNode) return null
        val counter = node.alignment.counter
        if (counter != IrValue.Absent && counter != IrValue.Known(CounterAlignment.START)) return null
        if (node.spacing != IrValue.Absent && node.spacing != IrValue.Known(Spacing.Uniform(0f))) return null
        // Everything else has to match a column without arguments.
        val plainColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = node.spacing,
            alignment = node.alignment,
            children = node.children,
            sourceLocation = node.sourceLocation,
            name = node.name,
            role = ContainerRole.LAYOUT
        )
        return if (node == plainColumn) node.children else null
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
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context, positionalIndex = 7)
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
