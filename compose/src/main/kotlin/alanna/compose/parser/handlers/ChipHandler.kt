package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 chips in Jetpack Compose:
 * `AssistChip`, `FilterChip`, `InputChip`, and `SuggestionChip`.
 *
 * Maps chips into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL] and centered alignment,
 * extracting leading/trailing icons, label typography, the 8dp gap between label and icons, default 32dp minimum height, default 8dp corner radius,
 * and the default border of the project's Material 3 version (1dp `outlineVariant`, or `outline` in 1.3, none while selected).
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

        val style = extractStyleProperties(call, calleeName, context)
        val slots = extractChipSlots(call, context)
        val hasLeadingIcon = PsiExpressionUtils.findArgumentExpression(call, "leadingIcon") != null
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context)
        val chipPadding = if (contentPadding == IrValue.Absent) IrValue.Known(defaultPaddingForChip(hasLeadingIcon, context.material3)) else contentPadding

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                spacing = slotSpacing(slots, context.material3),
                padding = chipPadding,
                children = slots.flatten(),
                constraints = SizingConstraints(
                    minHeight = IrValue.Known(DimensionValue.Literal(context.material3.chip.minHeightDp))
                ),
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    /**
     * Returns the content padding a chip uses when the call has no `contentPadding` argument.
     * The start inset is 16dp, or 8dp before a leading icon, and the end inset is 16dp. The top
     * and bottom insets are unknown: Material 3 centres the content in a 32dp minimum height,
     * so a 20sp label ends up with 6dp above and below (see `docs/material3-defaults.md`).
     *
     * @param hasLeadingIcon Whether the call has a `leadingIcon` argument.
     * @param defaults Material 3 default values of the project's version.
     * @return Default [PaddingValues] for the chip.
     */
    private fun defaultPaddingForChip(hasLeadingIcon: Boolean, defaults: Material3Defaults): PaddingValues {
        val chipDefaults = defaults.chip
        val verticalInset: IrValue<DimensionValue> = IrValue.Unknown(
            "Material chip centres its content in a ${chipDefaults.minHeightDp.toInt()}dp minimum height"
        )
        return PaddingValues(
            startDp = if (hasLeadingIcon) chipDefaults.leadingIconStartPaddingDp else chipDefaults.horizontalPaddingDp,
            endDp = chipDefaults.horizontalPaddingDp
        )
            .withContribution(PaddingEdge.TOP, verticalInset)
            .withContribution(PaddingEdge.BOTTOM, verticalInset)
    }

    /**
     * Collects the content of the chip's leading icon, label, and trailing icon in their visual order.
     * Slots without content are left out.
     */
    private fun extractChipSlots(
        call: KtCallExpression,
        context: TransformContext
    ): List<List<LayoutNode>> = listOf(
        // 1. Leading icon slot (e.g. leadingIcon = { Icon(...) })
        HandlerExtractionUtils.extractSlot(call, "leadingIcon", context),
        // 2. Label slot (e.g. label = { Text("Trending") })
        HandlerExtractionUtils.extractSlot(call, "label", context),
        // 3. Trailing icon slot (e.g. trailingIcon = { Icon(...) })
        HandlerExtractionUtils.extractSlot(call, "trailingIcon", context)
    ).filter { it.isNotEmpty() }

    /**
     * Returns the gap between the chip's slots. Material 3 has no gap inside a slot, so the spacing is unknown
     * when a slot holds several elements, e.g. `label = { Text("New"); Badge() }` beside an icon.
     */
    private fun slotSpacing(slots: List<List<LayoutNode>>, defaults: Material3Defaults): IrValue<Spacing> = when {
        slots.size < 2 -> IrValue.Absent
        slots.all { it.size == 1 } -> IrValue.Known(Spacing.Uniform(defaults.chip.iconSpacingDp))
        else -> IrValue.Unknown("A chip slot holds several elements")
    }

    /**
     * Reads the chip's shape, border, and background and supplies the component defaults the parser models.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = context.findThemeShape(context.material3.chip.shape)
        )

        val border = HandlerExtractionUtils.extractBorder(
            call = call,
            context = context,
            defaultBorder = defaultBorderForChip(call, calleeName, context)
        )

        return StyleProperties(
            background = extractBackground(call, calleeName, context),
            cornerRadius = cornerRadius,
            border = border
        )
    }

    /**
     * Reads the chip's background from `colors`. `FilterChip(selected = true, ...)` draws `selectedContainerColor`
     * and other chips `containerColor`. When `selected` is a variable, the background is unknown.
     */
    private fun extractBackground(call: KtCallExpression, calleeName: String, context: TransformContext): IrValue<BackgroundStyle> {
        val isSelected = if (calleeName in CHIPS_WITH_SELECTED_COLOR) isSelected(call, context) else false
        if (isSelected == null) return IrValue.Unknown("Background depends on the selected state")
        return HandlerExtractionUtils.extractContainerColor(
            call = call,
            context = context,
            defaultReason = "Chip color comes from the component",
            colorArgument = if (isSelected) "selectedContainerColor" else HandlerExtractionUtils.CONTAINER_COLOR
        )
    }

    /** Returns the value of the `selected` argument, or `null` when it is a variable that cannot be read. */
    private fun isSelected(call: KtCallExpression, context: TransformContext): Boolean? =
        ComposeValueParser.resolveBoolean(PsiExpressionUtils.findArgumentExpression(call, "selected"), context.effectiveDeclarations)

    /**
     * Returns the border a chip draws when the call has no `border` argument (see
     * `docs/material3-defaults.md`). An unselected chip has a 1dp border in the outline colour of
     * the project's Material 3 version, `outlineVariant` from 1.4 and `outline` in 1.3. A selected `FilterChip` or `InputChip` has a 0dp transparent border,
     * so `FilterChip(selected = true, ...)` has none. When `selected` is a variable, such as
     * `selected = isSelected`, the border is unknown.
     *
     * @param call The chip call, read for the `selected` argument.
     * @param calleeName Name of the chip composable.
     * @param context Active transformation context, read for the values visible at the call and the Material 3 defaults.
     * @return The default border, [IrValue.Absent] for a selected chip, or unknown for a variable state.
     */
    private fun defaultBorderForChip(call: KtCallExpression, calleeName: String, context: TransformContext): IrValue<BorderStroke> {
        val defaults = context.material3
        if (calleeName in ELEVATED_CHIPS) return IrValue.Absent
        val unselected = IrValue.Known(BorderStroke(defaults.outline.widthDp, ColorValue.TokenRef(defaults.outline.color)))
        if (calleeName !in SELECTABLE_CHIPS) return unselected
        return when (isSelected(call, context)) {
            true -> IrValue.Absent
            false -> unselected
            null -> IrValue.Unknown("Border depends on the selected state")
        }
    }

    private companion object {
        /** Chips whose border depends on the `selected` argument. */
        val SELECTABLE_CHIPS: Set<String> = setOf("FilterChip", "InputChip")
        /** Chips whose background depends on the `selected` argument. */
        val CHIPS_WITH_SELECTED_COLOR: Set<String> = SELECTABLE_CHIPS + "ElevatedFilterChip"
        /** Elevated Material 3 chips, which use elevation instead of an outline border. */
        val ELEVATED_CHIPS: Set<String> = setOf("ElevatedAssistChip", "ElevatedFilterChip", "ElevatedSuggestionChip")
    }
}
