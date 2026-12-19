package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for the Material 3 `Snackbar` with a content lambda, e.g.
 * `Snackbar(action = { TextButton(...) }) { Text("Saved") }`, with the defaults of
 * Material 3 1.4.0 (see `docs/material3-defaults.md`).
 *
 * The snackbar is read as `Row { content; action; dismissAction }` with 16dp at the start, 8dp at
 * the end (0dp with a dismiss button), at least 48dp tall, 4dp corners and an `inverseSurface`
 * background. The gap between the text and the buttons comes from paddings inside Material's own
 * layout, so it is recorded as not compared. The text styles are not applied, because Alanna does
 * not pass a provided text style on to `Text`. `Snackbar(snackbarData)` has no slots in the code,
 * so its content is not read.
 */
class SnackbarHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Snackbar")

    /**
     * Reads a snackbar into a horizontal container with its content, action and dismiss button.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val content = HandlerExtractionUtils.extractChildren(call, context).map(HandlerExtractionUtils::fillFreeWidth)
        val action = HandlerExtractionUtils.extractSlot(call, "action", context)
        val dismiss = HandlerExtractionUtils.extractSlot(call, "dismissAction", context)
        val endPadding = if (PsiExpressionUtils.findArgument(call, "dismissAction") != null) 0f else END_PADDING_DP
        val shape = HandlerExtractionUtils.extractShape(call, context.themeTokens, defaultRadius = CornerRadius.all(CORNER_RADIUS_DP))
        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef("inverseSurface")))
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                spacing = IrValue.Unknown("Snackbar spaces its text and buttons with paddings inside the component"),
                padding = IrValue.Known(PaddingValues(startDp = START_PADDING_DP, endDp = endPadding)),
                alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
                children = content + action + dismiss,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.HUG),
                    minHeight = IrValue.Known(DimensionValue.Literal(MIN_HEIGHT_DP))
                ),
                style = StyleProperties(background = background, cornerRadius = shape),
                sourceLocation = location,
                name = "Snackbar"
            )
        )
    }

    private companion object {
        const val START_PADDING_DP: Float = 16f
        const val END_PADDING_DP: Float = 8f
        const val MIN_HEIGHT_DP: Float = 48f
        const val CORNER_RADIUS_DP: Float = 4f
    }
}
