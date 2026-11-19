package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeAlignmentParser
import alanna.compose.parser.ComposeArrangementParser
import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.FlowLimit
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

    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        return when (calleeName) {
            "Column" -> listOf(parseColumn(call, calleeName, location, context))
            "Row" -> listOf(parseRow(call, calleeName, location, context))
            "FlowRow", "FlowColumn" -> listOf(parseFlow(call, calleeName, location, context))
            "Box" -> listOf(parseBox(call, location, context))
            else -> emptyList()
        }
    }

    private fun parseFlow(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val isRow = calleeName == "FlowRow"
        val withinLine = if (isRow) "horizontalArrangement" else "verticalArrangement"
        val betweenLines = if (isRow) "verticalArrangement" else "horizontalArrangement"
        val itemLimit = if (isRow) "maxItemsInEachRow" else "maxItemsInEachColumn"

        // Both calls list the arrangement within a line first, then the arrangement between lines.
        val items = ComposeArrangementParser.parseArrangementExpression(
            PsiExpressionUtils.findArgumentExpression(call, withinLine, positionalIndex = 1)
        )
        val lines = ComposeArrangementParser.parseFlowLines(
            PsiExpressionUtils.findArgumentExpression(call, betweenLines, positionalIndex = 2)
        )
        return ContainerNode(
            direction = if (isRow) LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL,
            spacing = items.spacing,
            alignment = Alignment(primary = items.alignment),
            children = ChildExtractionUtils.extractChildren(call, context),
            sourceLocation = location,
            name = calleeName,
            // Item alignment is at position 3. The two limits come after it.
            flow = lines.copy(
                maxItemsPerLine = flowLimit(PsiExpressionUtils.findArgument(call, itemLimit, positionalIndex = 4)),
                maxLines = flowLimit(PsiExpressionUtils.findArgument(call, "maxLines", positionalIndex = 5))
            )
        )
    }

    // Keep the field for an explicit limit even when its value comes from a call.
    private fun flowLimit(argument: KtValueArgument?): FlowLimit? {
        if (argument == null) return null
        val value = ComposeValueParser.extractIntegerLiteral(argument.getArgumentExpression())
        return FlowLimit(value?.takeIf { it >= 0 })
    }

    private fun parseColumn(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(call, "verticalArrangement")
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = ChildExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.VERTICAL,
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName
        )
    }

    private fun parseRow(
        call: KtCallExpression,
        calleeName: String,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(call, "horizontalArrangement")
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "verticalAlignment")
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = ChildExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.HORIZONTAL,
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = calleeName
        )
    }

    private fun parseBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)
        val children = ChildExtractionUtils.extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.STACK,
            alignment = alignment,
            children = children,
            sourceLocation = location,
            name = "Box"
        )
    }
}
