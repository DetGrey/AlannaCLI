package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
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
                name = calleeName,
                role = if (calleeName in TRANSPARENT_ICON_BUTTONS) ContainerRole.ICON_BUTTON else null,
                constraints = defaultConstraintsForButton(calleeName, children)
            )
        )
    }

    /**
     * Returns the default size of a button before call-site modifiers are applied.
     * A standard icon button whose content is a single icon, such as `IconButton(onClick) { Icon(...) }`,
     * reserves a 48dp x 48dp touch target. Icon buttons with other content, for example a sized
     * `Box(Modifier.size(40.dp))`, stay without a default so the visible content keeps deciding the size.
     * A size modifier on the call, for example `Modifier.size(40.dp)`, still replaces this default.
     *
     * @param calleeName Name of the button composable.
     * @param children Nodes read from the button's content slot.
     * @return Fixed 48dp constraints for standard icon buttons, or empty constraints otherwise.
     */
    private fun defaultConstraintsForButton(calleeName: String, children: List<LayoutNode>): SizingConstraints {
        val singleIcon = (children.singleOrNull() as? LeafNode)?.kind == LeafKind.ICON
        return if (calleeName in ICON_BUTTONS && singleIcon) ICON_BUTTON_TOUCH_TARGET else SizingConstraints()
    }

    /**
     * Returns the content padding a button uses when the call has no `contentPadding` argument.
     * Text buttons such as `Button` and `TextButton` keep their horizontal default (24dp or 12dp),
     * but the vertical inset is unknown: Material centres the label in a 40dp minimum height, so
     * a 20sp label ends up with 10dp above and below instead of the 8dp in `ButtonDefaults.ContentPadding`.
     *
     * @param calleeName Name of the button composable.
     * @return Default [PaddingValues] for [calleeName].
     */
    private fun defaultPaddingForButton(calleeName: String): PaddingValues = when (calleeName) {
        "Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton" ->
            minHeightCenteredPadding(horizontalDp = 24f)
        "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton" ->
            PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 8f)
        "TextButton" ->
            minHeightCenteredPadding(horizontalDp = 12f)
        else -> PaddingValues()
    }

    /**
     * Builds button padding with a known horizontal inset and an unknown vertical inset caused by the
     * 40dp minimum height of Material text buttons.
     *
     * @param horizontalDp Default start and end inset in dp.
     * @return Padding with known start/end and unknown top/bottom contributions.
     */
    private fun minHeightCenteredPadding(horizontalDp: Float): PaddingValues =
        PaddingValues.symmetric(horizontalDp = horizontalDp)
            .withContribution(PaddingEdge.TOP, MIN_HEIGHT_VERTICAL_INSET_UNKNOWN)
            .withContribution(PaddingEdge.BOTTOM, MIN_HEIGHT_VERTICAL_INSET_UNKNOWN)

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
        val ICON_BUTTONS: Set<String> = setOf(
            "IconButton",
            "IconToggleButton",
            "FilledIconButton",
            "FilledTonalIconButton",
            "OutlinedIconButton",
            "FilledIconToggleButton",
            "FilledTonalIconToggleButton",
            "OutlinedIconToggleButton"
        )
        val ICON_BUTTON_TOUCH_TARGET = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(48f)),
            vertical = IrValue.Known(SizingRule.FIXED(48f))
        )
        val MIN_HEIGHT_VERTICAL_INSET_UNKNOWN: IrValue<DimensionValue> =
            IrValue.Unknown("Material Button centres its label in a 40dp minimum height")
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
