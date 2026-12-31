package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Reads the drag handle that a Material 3 bottom sheet draws above its content. Every sheet component uses
 * this, because they draw the same handle and only name the argument differently.
 */
internal object SheetDragHandle {

    private const val SIZE_REASON = "Bottom sheet default drag handle dimensions are managed by Material 3"
    private const val STYLE_REASON = "Bottom sheet default drag handle styling is managed by Material 3"

    /**
     * Reads the handle of the sheet built by [call].
     *
     * @param argument Name of the argument that holds the handle, e.g. `dragHandle`.
     * @return Material 3's own handle when the argument is left out, nothing for `null`, and otherwise the
     *   content of the slot.
     */
    fun read(
        call: KtCallExpression,
        argument: String,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val expression = PsiExpressionUtils.findArgumentExpression(call, argument)
        return when {
            expression == null -> listOf(defaultHandle(location))
            expression.text == "null" -> emptyList()
            else -> HandlerExtractionUtils.extractSlot(call, argument, context)
        }
    }

    /** Returns `true` when the sheet built by [call] draws Material 3's own handle, because [argument] is left out. */
    fun isDefault(call: KtCallExpression, argument: String): Boolean =
        PsiExpressionUtils.findArgumentExpression(call, argument) == null

    private fun defaultHandle(location: SourceLocation): LeafNode = LeafNode(
        kind = LeafKind.CONTROL,
        name = "DragHandle",
        sourceLocation = location,
        constraints = SizingConstraints(
            horizontal = IrValue.Unknown(SIZE_REASON),
            vertical = IrValue.Unknown(SIZE_REASON)
        ),
        style = StyleProperties(
            background = IrValue.Unknown(STYLE_REASON),
            cornerRadius = IrValue.Unknown(STYLE_REASON),
            border = IrValue.Unknown(STYLE_REASON)
        ),
        isOptional = true,
        isDragHandle = true
    )
}
