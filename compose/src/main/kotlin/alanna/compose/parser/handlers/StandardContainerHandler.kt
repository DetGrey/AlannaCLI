package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeAlignmentParser
import alanna.compose.parser.ComposeArrangementParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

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
            "Column", "FlowColumn" -> listOf(parseColumn(call, calleeName, location, context))
            "Row", "FlowRow" -> listOf(parseRow(call, calleeName, location, context))
            "Box" -> listOf(parseBox(call, location, context))
            else -> emptyList()
        }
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
