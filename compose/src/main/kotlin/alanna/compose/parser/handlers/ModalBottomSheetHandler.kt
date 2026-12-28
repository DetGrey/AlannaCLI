package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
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
     * container holding the sheet's optional drag handle followed by its content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val dragHandleExpr = PsiExpressionUtils.findArgumentExpression(call, "dragHandle")
        val dragHandleNodes = when {
            dragHandleExpr == null -> listOf(defaultDragHandleNode(location))
            dragHandleExpr.text == "null" -> emptyList()
            else -> HandlerExtractionUtils.extractSlot(call, "dragHandle", context)
        }
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = dragHandleNodes + HandlerExtractionUtils.extractChildren(call, context),
                name = "ModalBottomSheet",
                sourceLocation = location,
                isOverlay = true
            )
        )
    }

    private fun defaultDragHandleNode(location: SourceLocation): LeafNode = LeafNode(
        kind = LeafKind.CONTROL,
        name = "DragHandle",
        sourceLocation = location,
        constraints = SizingConstraints(
            horizontal = IrValue.Unknown(DRAG_HANDLE_SIZE_REASON),
            vertical = IrValue.Unknown(DRAG_HANDLE_SIZE_REASON)
        ),
        style = StyleProperties(
            background = IrValue.Unknown(DRAG_HANDLE_STYLE_REASON),
            cornerRadius = IrValue.Unknown(DRAG_HANDLE_STYLE_REASON),
            border = IrValue.Unknown(DRAG_HANDLE_STYLE_REASON)
        ),
        isOptional = true
    )

    private companion object {
        const val DRAG_HANDLE_SIZE_REASON = "ModalBottomSheet default drag handle dimensions are managed by Material 3"
        const val DRAG_HANDLE_STYLE_REASON = "ModalBottomSheet default drag handle styling is managed by Material 3"
    }
}
