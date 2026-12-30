package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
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
import alanna.core.ir.markOptionalOverlay
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for the Material 3 `Snackbar` with a content lambda, e.g.
 * `Snackbar(action = { TextButton(...) }) { Text("Saved") }`, with the Material 3
 * defaults (see `docs/material3-defaults.md`).
 *
 * The snackbar is read as `Row { content; action; dismissAction }` with 16dp at the start, 8dp at
 * the end (0dp with a dismiss button), at least 48dp tall, 4dp corners and an `inverseSurface`
 * background. The gap between the text and the buttons comes from paddings inside Material's own
 * layout, so it is recorded as not compared. The text styles are not applied, because Alanna does
 * not pass a provided text style on to `Text`. `Snackbar(snackbarData)` has no slots in the code,
 * so its content is not read.
 *
 * `SnackbarHost(state) { data -> Snackbar(data) }` gives the content of its lambda as an optional overlay, because
 * the host draws nothing until there is a message. A host without a lambda gives nothing.
 */
class SnackbarHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Snackbar", "SnackbarHost")

    /**
     * Reads a snackbar into a horizontal container with its content, action and dismiss button, or a snackbar host
     * into its optional content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        if (PsiExpressionUtils.extractIdentifierName(call) == "SnackbarHost") {
            return HandlerExtractionUtils.extractChildren(call, context).map { it.markOptionalOverlay() }
        }
        val snackbarDefaults = context.material3.snackbar
        val content = HandlerExtractionUtils.extractChildren(call, context).map(HandlerExtractionUtils::fillFreeWidth)
        val action = HandlerExtractionUtils.extractSlot(call, "action", context)
        val dismiss = HandlerExtractionUtils.extractSlot(call, "dismissAction", context)
        val endPadding = if (PsiExpressionUtils.findArgument(call, "dismissAction") != null) 0f else snackbarDefaults.endPaddingDp
        val shape = HandlerExtractionUtils.extractShape(call, context, defaultRadius = context.findThemeShape(snackbarDefaults.shape))
        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(snackbarDefaults.containerColor)))
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                spacing = IrValue.Unknown("Snackbar spaces its text and buttons with paddings inside the component"),
                padding = IrValue.Known(PaddingValues(startDp = snackbarDefaults.startPaddingDp, endDp = endPadding)),
                alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
                children = content + action + dismiss,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.HUG),
                    minHeight = IrValue.Known(DimensionValue.Literal(snackbarDefaults.minHeightDp))
                ),
                style = StyleProperties(background = background, cornerRadius = shape),
                sourceLocation = location,
                name = "Snackbar"
            )
        )
    }
}
