package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for button primitives in Jetpack Compose:
 * `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton`, `TextButton`, and `IconButton`.
 *
 * Maps buttons into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL],
 * centered alignment, visual styling (shape, border, background), and extracted child elements.
 */
class ButtonHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Button",
        "ElevatedButton",
        "FilledTonalButton",
        "OutlinedButton",
        "TextButton",
        "IconButton",
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "ExtendedFloatingActionButton"
    )

    /**
     * Reads a supported button into a container with its content, padding, and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val children = ChildExtractionUtils.extractChildren(call, context)
        val contentPadding = ChildExtractionUtils.extractContentPadding(call, context.localDeclarations)
        val buttonPadding = if (contentPadding == IrValue.Absent) IrValue.Known(defaultPaddingForButton(calleeName)) else contentPadding

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                padding = buttonPadding,
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    private fun defaultPaddingForButton(calleeName: String): PaddingValues = when (calleeName) {
        "Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton",
        "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton" ->
            PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 8f)
        "TextButton" ->
            PaddingValues.symmetric(horizontalDp = 12f, verticalDp = 8f)
        else -> PaddingValues()
    }

    /**
     * Reads the button's shape, border, and background and supplies the component defaults the parser models.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        // 1. CornerRadius resolution (shape parameter)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape")
        val cornerRadius = if (shapeExpr != null) {
            ComposeValueParser.extractCornerRadius(shapeExpr, context.themeTokens).knownOrUnknown("Shape could not be read")
        } else {
            IrValue.Known(defaultCornerRadiusFor)
        }

        // 2. Border resolution (border parameter)
        val borderExpr = PsiExpressionUtils.findArgumentExpression(call, "border")
        val border = if (borderExpr != null) {
            if (borderExpr.text == "null") IrValue.Absent
            else ComposeValueParser.extractBorder(borderExpr).knownOrUnknown("Border could not be read")
        } else if (calleeName == "OutlinedButton") {
            // Material 3 OutlinedButton defaults to a 1dp outline token border
            IrValue.Known(BorderStroke(1f, ColorValue.TokenRef("outline")))
        } else {
            IrValue.Absent
        }

        // 3. Background color resolution (colors parameter)
        val background = extractBackground(call)

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    // Material 3 standard buttons default to stadium/circle shape (CircleShape)
    val defaultCornerRadiusFor: CornerRadius = CornerRadius.Circular

    /**
     * Reads an explicit container color from the button's colors argument.
     * The color remains unknown when it comes from the component at runtime.
     */
    private fun extractBackground(call: KtCallExpression): IrValue<BackgroundStyle> {
        // 1. Check if explicit colors parameter is specified (ButtonDefaults / IconButtonDefaults)
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
        val colorsCall = PsiExpressionUtils.unpackCall(colorsExpr)
        if (colorsCall != null) {
            val containerColorExpr = PsiExpressionUtils.findArgumentExpression(colorsCall, "containerColor", positionalIndex = 0)
            if (containerColorExpr != null) return extractBackgroundPaint(containerColorExpr)
        }
        // 2. Default fallback when colors parameter is omitted
        return IrValue.Unknown("Button color comes from the component")
    }
}
