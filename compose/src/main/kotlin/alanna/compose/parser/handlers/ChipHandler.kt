package alanna.compose.parser.handlers

import alanna.compose.parser.Material3Defaults
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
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
 * extracting leading/trailing icons, label typography, default 8dp corner radius, and the default
 * border from Material 3 1.4.0 (1dp `outlineVariant`, none while selected).
 */
class ChipHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "AssistChip",
        "ElevatedAssistChip",
        "FilterChip",
        "ElevatedFilterChip",
        "InputChip",
        "SuggestionChip",
        "ElevatedSuggestionChip"
    )

    /**
     * Reads a supported chip into a container with its slots, padding, and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val children = extractChipChildren(call, context)
        val hasLeadingIcon = PsiExpressionUtils.findArgumentExpression(call, "leadingIcon") != null
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context.effectiveDeclarations)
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

    /**
     * Returns the content padding a chip uses when the call has no `contentPadding` argument.
     * The start inset is 16dp, or 8dp before a leading icon, and the end inset is 16dp. The top
     * and bottom insets are unknown: Material 3 1.4.0 centres the content in a 32dp minimum height,
     * so a 20sp label ends up with 6dp above and below (see `docs/material3-defaults.md`).
     *
     * @param hasLeadingIcon Whether the call has a `leadingIcon` argument.
     * @return Default [PaddingValues] for the chip.
     */
    private fun defaultPaddingForChip(hasLeadingIcon: Boolean): PaddingValues =
        PaddingValues(
            startDp = if (hasLeadingIcon) Material3Defaults.Chip.LEADING_ICON_START_PADDING_DP else Material3Defaults.Chip.HORIZONTAL_PADDING_DP,
            endDp = Material3Defaults.Chip.HORIZONTAL_PADDING_DP
        )
            .withContribution(PaddingEdge.TOP, MIN_HEIGHT_VERTICAL_INSET_UNKNOWN)
            .withContribution(PaddingEdge.BOTTOM, MIN_HEIGHT_VERTICAL_INSET_UNKNOWN)

    /**
     * Collects the chip's leading icon, label, and trailing icon in their visual order.
     */
    private fun extractChipChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val nodes = mutableListOf<LayoutNode>()

        // 1. Leading icon slot (e.g. leadingIcon = { Icon(...) })
        nodes.addAll(HandlerExtractionUtils.extractSlot(call, "leadingIcon", context))

        // 2. Label slot (e.g. label = { Text("Trending") })
        nodes.addAll(HandlerExtractionUtils.extractSlot(call, "label", context))

        // 3. Trailing icon slot (e.g. trailingIcon = { Icon(...) })
        nodes.addAll(HandlerExtractionUtils.extractSlot(call, "trailingIcon", context))

        return nodes
    }

    /**
     * Reads the chip's shape, border, and background and supplies the component defaults the parser models.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            themeTokens = context.themeTokens,
            defaultRadius = CornerRadius.all(Material3Defaults.Chip.CORNER_RADIUS_DP)
        )

        val border = HandlerExtractionUtils.extractBorder(
            call = call,
            defaultBorder = defaultBorderForChip(call, calleeName)
        )

        val background = HandlerExtractionUtils.extractContainerColor(
            call = call,
            defaultReason = "Chip color comes from the component"
        )

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    /**
     * Returns the border a chip draws when the call has no `border` argument, following
     * Material 3 1.4.0 (see `docs/material3-defaults.md`). An unselected chip has a 1dp
     * `outlineVariant` border. A selected `FilterChip` or `InputChip` has a 0dp transparent border,
     * so `FilterChip(selected = true, ...)` has none. When `selected` is a variable, such as
     * `selected = isSelected`, the border is unknown.
     *
     * @param call The chip call, read for the `selected` argument.
     * @param calleeName Name of the chip composable.
     * @return The default border, [IrValue.Absent] for a selected chip, or unknown for a variable state.
     */
    private fun defaultBorderForChip(call: KtCallExpression, calleeName: String): IrValue<BorderStroke> {
        if (calleeName in ELEVATED_CHIPS) return IrValue.Absent
        val unselected = IrValue.Known(BorderStroke(Material3Defaults.Outline.WIDTH_DP, ColorValue.TokenRef(Material3Defaults.Outline.COLOR)))
        if (calleeName !in SELECTABLE_CHIPS) return unselected
        return when (PsiExpressionUtils.findArgumentExpression(call, "selected")?.text) {
            "true" -> IrValue.Absent
            "false" -> unselected
            else -> IrValue.Unknown("Border depends on the selected state")
        }
    }

    private companion object {
        /** Chips whose border depends on the `selected` argument. */
        val SELECTABLE_CHIPS: Set<String> = setOf("FilterChip", "InputChip")
        /** Elevated Material 3 chips, which use elevation instead of an outline border. */
        val ELEVATED_CHIPS: Set<String> = setOf("ElevatedAssistChip", "ElevatedFilterChip", "ElevatedSuggestionChip")
        val MIN_HEIGHT_VERTICAL_INSET_UNKNOWN: IrValue<DimensionValue> =
            IrValue.Unknown("Material chip centres its content in a ${Material3Defaults.Chip.MIN_HEIGHT_DP.toInt()}dp minimum height")
    }
}
