package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 segmented buttons: `SingleChoiceSegmentedButtonRow`,
 * `MultiChoiceSegmentedButtonRow`, and `SegmentedButton`.
 *
 * Maps segmented button rows to horizontal containers whose segments share the row's width equally,
 * and maps each `SegmentedButton` to a centred horizontal container with `icon` and `label` slots
 * and Material 3's 40dp minimum height.
 */
class SegmentedButtonHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "SingleChoiceSegmentedButtonRow",
        "MultiChoiceSegmentedButtonRow",
        "SegmentedButton"
    )

    /**
     * Reads a segmented button row or an individual segmented button into a container.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "SingleChoiceSegmentedButtonRow", "MultiChoiceSegmentedButtonRow" ->
                listOf(parseSegmentedRow(callee, call, location, context))
            "SegmentedButton" -> listOf(parseSegmentedButton(call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Reads a segmented button row and assigns equal weight to its segment children.
     */
    private fun parseSegmentedRow(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val segments = HandlerExtractionUtils.extractChildren(call, context)
            .map(HandlerExtractionUtils::fillFreeWidth)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = segments,
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)),
            sourceLocation = location,
            name = calleeName
        )
    }

    /**
     * Reads a single `SegmentedButton` with its `icon` and `label` slots in visual order.
     */
    private fun parseSegmentedButton(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val segmentedButtonDefaults = context.material3.segmentedButton
        val iconNodes = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
            .ifEmpty { HandlerExtractionUtils.extractChildren(call, context) }
        val spacing = if (iconNodes.isNotEmpty() && labelNodes.isNotEmpty()) {
            IrValue.Known(Spacing.Uniform(segmentedButtonDefaults.iconSpacingDp))
        } else {
            IrValue.Absent
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = spacing,
            padding = IrValue.Unknown(SEGMENTED_BUTTON_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = iconNodes + labelNodes,
            constraints = SizingConstraints(
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = IrValue.Known(DimensionValue.Literal(segmentedButtonDefaults.minHeightDp)),
                minimumInteractiveSizeDp = IrValue.Known(context.material3.minInteractiveSizeDp)
            ),
            style = StyleProperties(
                background = IrValue.Unknown(SEGMENTED_BUTTON_STYLE_REASON),
                cornerRadius = IrValue.Unknown(SEGMENTED_BUTTON_STYLE_REASON),
                border = IrValue.Unknown(SEGMENTED_BUTTON_STYLE_REASON)
            ),
            sourceLocation = location,
            name = "SegmentedButton"
        )
    }

    private companion object {
        const val SEGMENTED_BUTTON_PADDING_REASON = "SegmentedButton padding is managed by Material 3"
        const val SEGMENTED_BUTTON_STYLE_REASON = "SegmentedButton style depends on position and selected state"
    }
}
