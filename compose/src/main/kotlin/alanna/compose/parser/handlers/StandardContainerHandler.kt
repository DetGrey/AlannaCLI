package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.ComposeModifierParser
import alanna.compose.parser.modifiers.ModifierValues
import alanna.compose.parser.values.ComposeAlignmentParser
import alanna.compose.parser.values.ComposeArrangementParser
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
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
        "FlowColumn",
        "ConstraintLayout"
    )

    /**
     * Reads a supported column, row, box, flow, or constraint layout call into its corresponding container node.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()

        return when (calleeName) {
            "Column", "Row" -> listOf(parseLinear(call, calleeName, location, context))
            "FlowRow", "FlowColumn" -> listOf(parseFlow(call, calleeName, location, context))
            "Box" -> parseBox(call, location, context)
            "ConstraintLayout" -> listOf(parseConstraintLayout(call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Reads `ConstraintLayout { ... }` as a `STACK` container holding its extracted children.
     * Inter-child constraints are not evaluated statically.
     */
    private fun parseConstraintLayout(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.STACK),
        children = HandlerExtractionUtils.extractChildren(call, context),
        sourceLocation = location,
        name = "ConstraintLayout",
        role = ContainerRole.LAYOUT
    )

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
                counter = ComposeAlignmentParser.parseCounterAlignment(call, itemAlignment, positionalIndex = 3, declarations = context.effectiveDeclarations)
            ),
            children = HandlerExtractionUtils.extractChildren(call, context),
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAYOUT,
            // Item alignment is at position 3. The two limits come after it.
            flow = lines.copy(
                maxItemsPerLine = parseFlowLimit(PsiExpressionUtils.findArgument(call, itemLimit, positionalIndex = 4), context),
                maxLines = parseFlowLimit(PsiExpressionUtils.findArgument(call, "maxLines", positionalIndex = 5), context)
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
    private fun parseFlowLimit(argument: KtValueArgument?, context: TransformContext): IrValue<Int> {
        if (argument == null) return IrValue.Absent
        val value = ComposeValueParser.extractIntegerLiteral(argument.getArgumentExpression(), context.effectiveDeclarations)
        return when {
            value == null -> IrValue.Unknown("Flow limit could not be read")
            value < 0 -> IrValue.Unknown("Flow limit is negative ($value)")
            else -> IrValue.Known(value)
        }
    }

    /**
     * Reads the children of a `Column` or `Row`, and their arrangement and alignment. A column arranges its
     * children with `verticalArrangement` and aligns them with `horizontalAlignment`; a row does the opposite.
     */
    private fun parseLinear(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val isColumn = calleeName == "Column"
        val arrangementName = if (isColumn) "verticalArrangement" else "horizontalArrangement"
        val alignmentName = if (isColumn) "horizontalAlignment" else "verticalAlignment"
        val arrangement = ComposeArrangementParser.parse(
            call, arrangementName, positionalIndex = 1, declarations = context.effectiveDeclarations
        )
        return ContainerNode(
            direction = IrValue.Known(if (isColumn) LayoutDirection.VERTICAL else LayoutDirection.HORIZONTAL),
            spacing = arrangement.spacing,
            spacingLocations = arrangementLocation(call, arrangementName, context),
            alignment = Alignment(
                primary = arrangement.alignment,
                counter = ComposeAlignmentParser.parseCounterAlignment(
                    call, alignmentName, positionalIndex = 2, declarations = context.effectiveDeclarations
                )
            ),
            children = HandlerExtractionUtils.extractChildren(call, context),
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
        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call, context.effectiveDeclarations)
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
        modifiers.background != IrValue.Absent ||
            modifiers.border != IrValue.Absent ||
            modifiers.cornerRadius != IrValue.Absent ||
            modifiers.elevationDp != IrValue.Absent ||
            modifiers.hasPadding ||
            modifiers.offset != IrValue.Absent ||
            modifiers.aspectRatio != IrValue.Absent ||
            modifiers.drawnBackdropImages.isNotEmpty() ||
            modifiers.mayDrawPicture ||
            modifiers.unreadableChain != null

    /**
     * Prevents overwriting an inner child's explicit `FIXED` width or height when the anchor `Box`
     * declares its own sizing rule on that same axis.
     */
    private fun hasConflictingFixedAxis(
        modifiers: ModifierValues,
        child: LayoutNode
    ): Boolean {
        val horizontalConflict = modifiers.horizontalSizing != IrValue.Absent &&
            child.constraints.horizontal.knownValue() is SizingRule.FIXED
        val verticalConflict = modifiers.verticalSizing != IrValue.Absent &&
            child.constraints.vertical.knownValue() is SizingRule.FIXED
        return horizontalConflict || verticalConflict
    }
}
