package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.markOptionalOverlay
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for Material 3 tooltip containers: `TooltipBox`, `RichTooltip`, and `PlainTooltip`.
 *
 * `TooltipBox` emits its anchor content in flow order followed by its `tooltip` slot marked as an
 * optional overlay (`isOverlay = true, isOptional = true`), allowing the diff engine to pair open
 * tooltips against root Figma overlay layers while skipping hidden tooltips cleanly.
 */
class TooltipHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("TooltipBox", "RichTooltip", "PlainTooltip", "Label")

    /**
     * Transforms a supported tooltip composable call into its canonical [LayoutNode] representation.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "TooltipBox" -> parseTooltipBox(call, context)
            "Label" -> parseLabel(call, context)
            "RichTooltip" -> listOf(parseRichTooltip(call, location, context))
            "PlainTooltip" -> listOf(parsePlainTooltip(call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Extracts Material 3 `Label(label = { ... }) { content }` as its anchor content followed by
     * the `label` slot marked as an optional overlay.
     */
    private fun parseLabel(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val anchorNodes = HandlerExtractionUtils.extractChildren(call, context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
            .map(LayoutNode::markOptionalOverlay)
        return anchorNodes + labelNodes
    }

    /**
     * Extracts the anchor content followed by the `tooltip` slot marked as an optional overlay.
     */
    private fun parseTooltipBox(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val anchorNodes = HandlerExtractionUtils.extractChildren(call, context)
        val tooltipNodes = HandlerExtractionUtils.extractSlot(call, "tooltip", context)
            .map(LayoutNode::markOptionalOverlay)
        return anchorNodes + tooltipNodes
    }

    /**
     * Reads `RichTooltip` as a vertical container holding its optional `title`, body `text`, and `action`.
     */
    private fun parseRichTooltip(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val tooltipDefaults = context.material3.tooltip
        val title = HandlerExtractionUtils.extractSlot(call, "title", context)
        val body = HandlerExtractionUtils.extractChildren(call, context)
        val action = HandlerExtractionUtils.extractSlot(call, "action", context)
        val background = if (PsiExpressionUtils.findArgument(call, "colors") == null) {
            IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(tooltipDefaults.richContainerColor)))
        } else {
            HandlerExtractionUtils.extractContainerColor(call, context, "RichTooltip color could not be read")
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(TOOLTIP_SPACING_REASON),
            padding = IrValue.Unknown(TOOLTIP_PADDING_REASON),
            children = title + body + action,
            style = StyleProperties(
                background = background,
                cornerRadius = HandlerExtractionUtils.extractShape(call, context, context.findThemeShape(tooltipDefaults.richShape))
            ),
            name = "RichTooltip",
            sourceLocation = location,
            isOverlay = true,
            isOptional = true
        )
    }

    /**
     * Reads `PlainTooltip` as a vertical container holding its body content.
     */
    private fun parsePlainTooltip(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val tooltipDefaults = context.material3.tooltip
        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(tooltipDefaults.plainContainerColor)))
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(TOOLTIP_SPACING_REASON),
            padding = IrValue.Unknown(TOOLTIP_PADDING_REASON),
            children = HandlerExtractionUtils.extractChildren(call, context),
            style = StyleProperties(
                background = background,
                cornerRadius = HandlerExtractionUtils.extractShape(call, context, context.findThemeShape(tooltipDefaults.plainShape))
            ),
            name = "PlainTooltip",
            sourceLocation = location,
            isOverlay = true,
            isOptional = true
        )
    }

    private companion object {
        const val TOOLTIP_SPACING_REASON = "Tooltip internal spacing is managed by Material 3"
        const val TOOLTIP_PADDING_REASON = "Tooltip padding is managed by Material 3"
    }
}
