package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Extracts the content of a Material `ModalBottomSheet` as an overlay.
 *
 * The sheet is drawn above the screen and does not take a place in its parent's layout, like an
 * absolutely positioned design layer. Marking it as an overlay keeps it out of the in-order
 * pairing of its siblings. Unless `dragHandle = null`, an optional control leaf (or the custom
 * `dragHandle` slot) is emitted before the sheet content.
 */
class ModalBottomSheetHandler : ComposableCallHandler {
    override val supportedCallees: Set<String> = setOf("ModalBottomSheet")

    /**
     * Maps `ModalBottomSheet(onDismissRequest = ...) { Column { ... } }` to a vertical overlay
     * container holding the sheet's optional drag handle followed by its content. The sheet fills the width.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val dragHandleNodes = SheetDragHandle.read(call, "dragHandle", location, context)
        val sheetDefaults = context.material3.bottomSheet
        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(sheetDefaults.containerColor)))
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = resolveDefaultCornerRadius(context)
        )
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = dragHandleNodes + HandlerExtractionUtils.extractChildren(call, context),
                style = StyleProperties(background = background, cornerRadius = cornerRadius),
                name = "ModalBottomSheet",
                // The sheet fills the width up to its maximum width, which is wider than a phone.
                constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
                sourceLocation = location,
                isOverlay = true,
                isModal = true
            )
        )
    }

    /**
     * Returns Material 3's default top-rounded sheet shape (`extraLarge` on top corners, `0dp` on
     * bottom corners), or `null` when the theme shape is missing or circular.
     */
    private fun resolveDefaultCornerRadius(context: TransformContext): CornerRadius? {
        val shape = context.findThemeShape(context.material3.bottomSheet.shape) ?: return null
        if (shape.isCircular) return null
        return shape.copy(bottomStartDp = CornerRadius.ZERO_DP, bottomEndDp = CornerRadius.ZERO_DP)
    }
}
