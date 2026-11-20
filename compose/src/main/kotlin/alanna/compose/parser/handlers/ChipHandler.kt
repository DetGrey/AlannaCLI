package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.extractBackgroundPaint
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 chips in Jetpack Compose:
 * `AssistChip`, `FilterChip`, `InputChip`, and `SuggestionChip`.
 *
 * Maps chips into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL] and centered alignment,
 * extracting leading/trailing icons, label typography, default 8dp corner radius, and outline border.
 */
class ChipHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "AssistChip",
        "FilterChip",
        "InputChip",
        "SuggestionChip"
    )

    /**
     * Reads a supported chip into a container with its slots, padding, and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, context)
        val children = extractChipChildren(call, context)
        val hasLeadingIcon = PsiExpressionUtils.findArgumentExpression(call, "leadingIcon") != null
        val contentPadding = ChildExtractionUtils.extractContentPadding(call, context.localDeclarations)
        val chipPadding = if (contentPadding == IrValue.Absent) IrValue.Known(defaultPaddingForChip(hasLeadingIcon)) else contentPadding

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                padding = chipPadding,
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    private fun defaultPaddingForChip(hasLeadingIcon: Boolean): PaddingValues =
        PaddingValues(
            startDp = if (hasLeadingIcon) 8f else 16f,
            topDp = 8f,
            endDp = 16f,
            bottomDp = 8f
        )

    /**
     * Collects the chip's leading icon, label, and trailing icon in their visual order.
     */
    private fun extractChipChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val nodes = mutableListOf<LayoutNode>()

        // 1. Leading icon slot (e.g. leadingIcon = { Icon(...) })
        nodes.addAll(ChildExtractionUtils.extractSlot(call, "leadingIcon", context))

        // 2. Label slot (e.g. label = { Text("Trending") })
        nodes.addAll(ChildExtractionUtils.extractSlot(call, "label", context))

        // 3. Trailing icon slot (e.g. trailingIcon = { Icon(...) })
        nodes.addAll(ChildExtractionUtils.extractSlot(call, "trailingIcon", context))

        return nodes
    }

    /**
     * Reads the chip's shape, border, and background and supplies the component defaults the parser models.
     */
    private fun extractStyleProperties(call: KtCallExpression, context: TransformContext): StyleProperties {
        // 1. CornerRadius resolution (shape parameter, defaults to 8dp in M3)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape")
        val cornerRadius = if (shapeExpr != null) {
            ComposeValueParser.extractCornerRadius(shapeExpr, context.themeTokens).knownOrUnknown("Shape could not be read")
        } else {
            IrValue.Known(CornerRadius.all(8f))
        }

        // 2. Border resolution (border parameter, defaults to 1dp outline)
        val borderExpr = PsiExpressionUtils.findArgumentExpression(call, "border")
        val border = if (borderExpr != null) {
            if (borderExpr.text == "null") IrValue.Absent
            else ComposeValueParser.extractBorder(borderExpr).knownOrUnknown("Border could not be read")
        } else {
            IrValue.Known(BorderStroke(1f, ColorValue.TokenRef("outline")))
        }

        // 3. Background color resolution (colors parameter)
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
        val colorsCall = PsiExpressionUtils.unpackCall(colorsExpr)
        val background = if (colorsCall != null) {
            val containerColorExpr = PsiExpressionUtils.findArgumentExpression(colorsCall, "containerColor", positionalIndex = 0)
            containerColorExpr?.let(::extractBackgroundPaint)
        } else {
            null
        } ?: IrValue.Unknown("Chip color comes from the component")

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }
}
