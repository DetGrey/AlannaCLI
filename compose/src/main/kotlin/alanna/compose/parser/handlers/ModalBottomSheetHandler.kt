package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Extracts the content of a Material `ModalBottomSheet` as an overlay.
 *
 * The sheet is drawn above the screen and does not take a place in its parent's layout, like an
 * absolutely positioned design layer. Marking it as an overlay keeps it out of the in-order
 * pairing of its siblings. The sheet's shape, colour and drag handle are not read yet.
 */
class ModalBottomSheetHandler : ComposableCallHandler {
    override val supportedCallees: Set<String> = setOf("ModalBottomSheet")

    /**
     * Maps `ModalBottomSheet(onDismissRequest = ...) { Column { ... } }` to a vertical overlay
     * container holding the sheet's content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> = listOf(
        ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = HandlerExtractionUtils.extractChildren(call, context),
            name = "ModalBottomSheet",
            sourceLocation = location,
            isOverlay = true
        )
    )
}
