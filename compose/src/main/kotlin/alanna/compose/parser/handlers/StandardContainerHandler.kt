package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeAlignmentParser
import alanna.compose.parser.ComposeArrangementParser
import alanna.compose.parser.ComposeModifierParser
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.ModifierValues
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * Call handler for standard and flow layout containers in Jetpack Compose:
 * `Column`, `Row`, `Box`, `FlowRow`, and `FlowColumn` (FR-01).
 */
class StandardContainerHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Column",
        "Row",
        "Box",
        "FlowRow",
        "FlowColumn"
    )

    /**
     * Reads a supported column, row, box, or flow call into its corresponding container node.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        return when (calleeName) {
            "Column" -> listOf(parseColumn(call, calleeName, location, context))
            "Row" -> listOf(parseRow(call, calleeName, location, context))
            "FlowRow", "FlowColumn" -> listOf(parseFlow(call, calleeName, location, context))
            "Box" -> parseBox(call, location, context)
            else -> emptyList()
        }
    }

    /**
     * Reads a flow container's item placement, line placement, and limits.
     * The item alignment applies inside each line and the line arrangement applies between lines.
     */
    private fun parseFlow(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val isRow = calleeName == "FlowRow"
        val direction = if (isRow) LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
        val lineAxis = if (isRow) LayoutDirection.VERTICAL else LayoutDirection.HORIZONTAL
        val withinLine = if (isRow) "horizontalArrangement" else "verticalArrangement"
        val betweenLines = if (isRow) "verticalArrangement" else "horizontalArrangement"
        val itemAlignment = if (isRow) "itemVerticalAlignment" else "itemHorizontalAlignment"
        val itemLimit = if (isRow) "maxItemsInEachRow" else "maxItemsInEachColumn"

        // Both calls list the arrangement within a line first, then the arrangement between lines.
        val items = ComposeArrangementParser.parseArrangementExpression(
            PsiExpressionUtils.findArgumentExpression(call, withinLine, positionalIndex = 1), direction,
            context.effectiveDeclarations
        )
        val lines = ComposeArrangementParser.parseFlowLines(
            PsiExpressionUtils.findArgumentExpression(call, betweenLines, positionalIndex = 2), lineAxis,
            context.effectiveDeclarations
        )
        return ContainerNode(
            direction = IrValue.Known(direction),
            spacing = items.spacing,
            spacingLocations = arrangementLocation(call, withinLine, context),
            alignment = Alignment(
                primary = items.alignment,
                counter = ComposeAlignmentParser.parseCounterAlignment(call, itemAlignment, positionalIndex = 3)
            ),
            children = HandlerExtractionUtils.extractChildren(call, context),
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAYOUT,
            // Item alignment is at position 3. The two limits come after it.
            flow = lines.copy(
                maxItemsPerLine = parseFlowLimit(PsiExpressionUtils.findArgument(call, itemLimit, positionalIndex = 4)),
                maxLines = parseFlowLimit(PsiExpressionUtils.findArgument(call, "maxLines", positionalIndex = 5))
            )
        )
    }

    /**
     * Returns the line of the arrangement argument, e.g. `verticalArrangement = Arrangement.spacedBy(8.dp)`
     * on its own line, so a spacing finding points there. Without the argument the list is empty
     * and the finding points at the call.
     */
    private fun arrangementLocation(call: KtCallExpression, argumentName: String, context: TransformContext): List<SourceLocation> {
        val argument = PsiExpressionUtils.findArgumentExpression(call, argumentName, positionalIndex = 1) ?: return emptyList()
        return listOfNotNull(context.locateInFile(argument))
    }

    // Keep the field for an explicit limit even when its value comes from a call.
    private fun parseFlowLimit(argument: KtValueArgument?): IrValue<Int> {
        if (argument == null) return IrValue.Absent
        val value = ComposeValueParser.extractIntegerLiteral(argument.getArgumentExpression())
        return when {
            value == null -> IrValue.Unknown("Flow limit could not be read")
            value < 0 -> IrValue.Unknown("Flow limit is negative ($value)")
            else -> IrValue.Known(value)
        }
    }

    /**
     * Reads a column's children and their arrangement and alignment.
     */
    private fun parseColumn(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(
            call, "verticalArrangement", positionalIndex = 1, declarations = context.effectiveDeclarations
        )
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment", positionalIndex = 2)
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = arrangement.spacing,
            spacingLocations = arrangementLocation(call, "verticalArrangement", context),
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAYOUT
        )
    }

    /**
     * Reads a row's children and their arrangement and alignment.
     */
    private fun parseRow(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(
            call, "horizontalArrangement", positionalIndex = 1, declarations = context.effectiveDeclarations
        )
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "verticalAlignment", positionalIndex = 2)
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = arrangement.spacing,
            spacingLocations = arrangementLocation(call, "horizontalArrangement", context),
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAYOUT
        )
    }

    /**
     * Reads a box's children and their two-axis content alignment.
     * Unwraps an unstyled, default-aligned dropdown anchor `Box` that hosts a single visible
     * trigger node alongside a closed or dynamic popup call so the trigger inherits the box's
     * layout sizing while any optional overlay popup remains attached for root overlay matching.
     */
    private fun parseBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        if (isTransparentDropdownAnchorBox(call, children, alignment, context)) {
            val (overlays, flow) = children.partition { it.isOverlay }
            // Keep the single flow trigger first so call-site modifiers apply to it, not the popup overlay.
            return flow + overlays
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.STACK),
                alignment = alignment,
                children = children,
                sourceLocation = location,
                name = "Box",
                role = ContainerRole.LAYOUT
            )
        )
    }

    /**
     * Returns `true` when [call] represents a neutral anchor `Box` wrapping one visible flow child
     * together with a closed or dynamic `DropdownMenu`/`ExposedDropdownMenu`, without styling,
     * padding, or conflicting fixed sizing on the flow child.
     */
    private fun isTransparentDropdownAnchorBox(
        call: KtCallExpression,
        children: List<LayoutNode>,
        alignment: Alignment,
        context: TransformContext
    ): Boolean {
        val flowChildren = children.filterNot { it.isOverlay }
        if (alignment != Alignment() || flowChildren.size != 1) return false
        if (!containsClosedPopupCall(call, context)) return false

        val modifiers = ComposeModifierParser.parse(call, context)
        if (hasAnchorBoxDisqualifyingModifier(modifiers)) return false

        return !hasConflictingFixedAxis(modifiers, flowChildren.single())
    }

    /**
     * Checks whether the direct statements inside [call]'s inline content lambda or forwarded
     * `content` slot include a closed or dynamically toggled dropdown popup call.
     */
    private fun containsClosedPopupCall(
        call: KtCallExpression,
        context: TransformContext
    ): Boolean {
        val inlineBlock = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        val (block, blockContext) = if (inlineBlock != null) {
            inlineBlock to context
        } else {
            // Do not consume the slot here; extractChildren marks consumption when parsing children.
            val slot = HandlerExtractionUtils.resolveForwardedSlot(call, "content", context) ?: return false
            slot.body to slot.callerContext
        }
        return block.statements.any { statement ->
            val childCall = PsiExpressionUtils.extractCallExpression(statement) ?: return@any false
            DropdownMenuHandler.isClosedPopupCall(childCall, blockContext)
        }
    }

    /**
     * Returns `true` when [modifiers] carries visual styling, padding, offset, aspect ratio, or
     * unreadable modifier state that requires preserving the `Box` container.
     */
    private fun hasAnchorBoxDisqualifyingModifier(modifiers: ModifierValues): Boolean =
        modifiers.background != null ||
            modifiers.border != null ||
            modifiers.cornerRadius != null ||
            modifiers.elevationDp != null ||
            modifiers.hasPadding ||
            modifiers.offset != null ||
            modifiers.aspectRatio != null ||
            modifiers.unreadableChain != null

    /**
     * Prevents overwriting an inner child's explicit `FIXED` width or height when the anchor `Box`
     * declares its own sizing rule on that same axis.
     */
    private fun hasConflictingFixedAxis(
        modifiers: ModifierValues,
        child: LayoutNode
    ): Boolean {
        val horizontalConflict = modifiers.horizontalSizing != null &&
            child.constraints.horizontal.knownValue() is SizingRule.FIXED
        val verticalConflict = modifiers.verticalSizing != null &&
            child.constraints.vertical.knownValue() is SizingRule.FIXED
        return horizontalConflict || verticalConflict
    }
}
