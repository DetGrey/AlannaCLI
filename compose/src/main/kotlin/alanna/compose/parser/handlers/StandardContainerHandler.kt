package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeAlignmentParser
import alanna.compose.parser.ComposeArrangementParser
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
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
            "Box" -> listOf(parseBox(call, location, context))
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
            PsiExpressionUtils.findArgumentExpression(call, withinLine, positionalIndex = 1), direction
        )
        val lines = ComposeArrangementParser.parseFlowLines(
            PsiExpressionUtils.findArgumentExpression(call, betweenLines, positionalIndex = 2), lineAxis
        )
        return ContainerNode(
            direction = IrValue.Known(direction),
            spacing = items.spacing,
            alignment = Alignment(
                primary = items.alignment,
                counter = ComposeAlignmentParser.parseCounterAlignment(call, itemAlignment, positionalIndex = 3)
            ),
            children = HandlerExtractionUtils.extractChildren(call, context),
            sourceLocation = location,
            name = calleeName,
            // Item alignment is at position 3. The two limits come after it.
            flow = lines.copy(
                maxItemsPerLine = parseFlowLimit(PsiExpressionUtils.findArgument(call, itemLimit, positionalIndex = 4)),
                maxLines = parseFlowLimit(PsiExpressionUtils.findArgument(call, "maxLines", positionalIndex = 5))
            )
        )
    }

    // Keep the field for an explicit limit even when its value comes from a call.
    private fun parseFlowLimit(argument: KtValueArgument?): IrValue<Int> {
        if (argument == null) return IrValue.Absent
        val value = ComposeValueParser.extractIntegerLiteral(argument.getArgumentExpression())
        return if (value != null && value >= 0) IrValue.Known(value) else IrValue.Unknown()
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
        val arrangement = ComposeArrangementParser.parse(call, "verticalArrangement", positionalIndex = 1)
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment", positionalIndex = 2)
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName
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
        val arrangement = ComposeArrangementParser.parse(call, "horizontalArrangement", positionalIndex = 1)
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "verticalAlignment", positionalIndex = 2)
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads a box's children and their two-axis content alignment.
     */
    private fun parseBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = "Box"
        )
    }
}
