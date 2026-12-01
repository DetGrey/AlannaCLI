package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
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
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for button primitives in Jetpack Compose:
 * `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton`, `TextButton`,
 * `IconButton`, `IconToggleButton`, `FilledIconButton`, `FilledTonalIconButton`,
 * `OutlinedIconButton`, `FilledIconToggleButton`, `FilledTonalIconToggleButton`,
 * `OutlinedIconToggleButton`, and FloatingActionButton variants.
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
        "IconToggleButton",
        "FilledIconButton",
        "FilledTonalIconButton",
        "OutlinedIconButton",
        "FilledIconToggleButton",
        "FilledTonalIconToggleButton",
        "OutlinedIconToggleButton",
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
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val children = HandlerExtractionUtils.extractChildren(call, context)
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context.effectiveDeclarations)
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
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            themeTokens = context.themeTokens,
            defaultRadius = defaultButtonCornerRadius
        )

        val defaultBorder = if (calleeName in OUTLINED_BUTTONS) {
            IrValue.Known(BorderStroke(1f, ColorValue.TokenRef("outline")))
        } else {
            IrValue.Absent
        }
        val border = HandlerExtractionUtils.extractBorder(call, defaultBorder)

        val background = if (calleeName in TRANSPARENT_ICON_BUTTONS &&
            PsiExpressionUtils.findArgumentExpression(call, "colors") == null
        ) {
            // Standard IconButton / IconToggleButton render a transparent 48dp touch target by default.
            IrValue.Absent
        } else {
            HandlerExtractionUtils.extractContainerColor(
                call = call,
                defaultReason = "Button color comes from the component"
            )
        }

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    // Material 3 standard buttons default to stadium/circle shape (CircleShape)
    val defaultButtonCornerRadius: CornerRadius = CornerRadius.Circular

    private companion object {
        val TRANSPARENT_ICON_BUTTONS: Set<String> = setOf(
            "IconButton",
            "IconToggleButton"
        )
        val OUTLINED_BUTTONS: Set<String> = setOf(
            "OutlinedButton",
            "OutlinedIconButton",
            "OutlinedIconToggleButton"
        )
    }
}
