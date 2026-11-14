package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for text input primitives in Jetpack Compose: `TextField` and `OutlinedTextField`.
 *
 * Maps input fields into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL],
 * extracting leading and trailing icon slots, placeholder/label typography, and outline styling.
 */
class TextFieldHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "TextField",
        "OutlinedTextField"
    )

    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName)
        val children = extractFieldChildren(call, location, context)

        return listOf(
            ContainerNode(
                direction = LayoutDirection.HORIZONTAL,
                alignment = Alignment(primary = PrimaryAlignment.START, counter = CounterAlignment.CENTER),
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    private fun extractFieldChildren(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val nodes = mutableListOf<LayoutNode>()

        // 1. Leading icon slot (e.g. leadingIcon = { Icon(Icons.Default.Search, ...) })
        nodes.addAll(ChildExtractionUtils.extractSlot(call, "leadingIcon", context))

        // 2. Primary text content: prioritize placeholder, fall back to label, then static value
        val placeholderNodes = ChildExtractionUtils.extractSlot(call, "placeholder", context)
        if (placeholderNodes.isNotEmpty()) {
            nodes.addAll(placeholderNodes)
        } else {
            val labelNodes = ChildExtractionUtils.extractSlot(call, "label", context)
            if (labelNodes.isNotEmpty()) {
                nodes.addAll(labelNodes)
            } else {
                val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "value", positionalIndex = 0)
                val valueText = PsiExpressionUtils.extractStringLiteral(valueExpr)
                if (!valueText.isNullOrEmpty()) {
                    nodes.add(
                        TextNode(
                            text = valueText,
                            fontSizeSp = 16f,
                            sourceLocation = location
                        )
                    )
                }
            }
        }

        // 3. Trailing icon slot (e.g. trailingIcon = { Icon(Icons.Default.Clear, ...) })
        nodes.addAll(ChildExtractionUtils.extractSlot(call, "trailingIcon", context))

        return nodes
    }

    private fun extractStyleProperties(call: KtCallExpression, calleeName: String): StyleProperties {
        // CornerRadius resolution (shape parameter)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape")
        val cornerRadius = if (shapeExpr != null) {
            ComposeValueParser.extractCornerRadius(shapeExpr) ?: defaultCornerRadiusFor(calleeName)
        } else {
            defaultCornerRadiusFor(calleeName)
        }

        // Border resolution (border parameter or M3 OutlinedTextField default)
        val borderExpr = PsiExpressionUtils.findArgumentExpression(call, "border")
        val border = if (borderExpr != null) {
            ComposeValueParser.extractBorder(borderExpr)
        } else if (calleeName == "OutlinedTextField") {
            BorderStroke(1f, ColorValue.TokenRef("outline"))
        } else {
            null
        }

        // Background color resolution (colors parameter)
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
        val colorsCall = PsiExpressionUtils.unpackCall(colorsExpr)
        val background = if (colorsCall != null) {
            val containerColorExpr = PsiExpressionUtils.findArgumentExpression(colorsCall, "focusedContainerColor")
                ?: PsiExpressionUtils.findArgumentExpression(colorsCall, "unfocusedContainerColor")
            val color = ComposeValueParser.extractColor(containerColorExpr)
            BackgroundStyle.Solid(color)
        } else {
            BackgroundStyle.Solid(null)
        }

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    private fun defaultCornerRadiusFor(calleeName: String): CornerRadius = when (calleeName) {
        "OutlinedTextField" -> CornerRadius.all(8f) //TODO tjek om dette er de rigtige officielle værdier
        else -> CornerRadius.all(4f)
    }
}
