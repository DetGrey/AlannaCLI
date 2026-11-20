package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.IrValue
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

    /**
     * Reads a text field into a container with its visible content and style.
     */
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
                alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)),
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    /**
     * Reads the leading and trailing icons and chooses a preview from the placeholder, label, or static value.
     */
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
                            fontSizeSp = IrValue.Unknown(),
                            fontWeight = IrValue.Unknown(),
                            color = IrValue.Unknown(),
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

    /**
     * Reads the text field's shape and border and records its state-dependent background as unknown.
     */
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
        // The field can use a different color when it has focus.
        val background = IrValue.Unknown(
            if (colorsCall == null) "Text field color comes from the component" else "Text field color depends on focus"
        )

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
