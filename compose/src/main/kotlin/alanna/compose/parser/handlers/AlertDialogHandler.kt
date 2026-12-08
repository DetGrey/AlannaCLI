package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Extracts the visual slots of a Material AlertDialog.
 */
// TODO: Consider replacing this with a general DialogHandler that supports several dialog types.
class AlertDialogHandler : ComposableCallHandler {
    override val supportedCallees: Set<String> = setOf("AlertDialog")

    /**
     * Maps `AlertDialog` to a vertical container with its title, its text and a row holding
     * the dismiss and confirm buttons.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val title = HandlerExtractionUtils.extractSlot(call, "title", context)
        val body = HandlerExtractionUtils.extractSlot(call, "text", context)
        val actions = HandlerExtractionUtils.extractSlot(call, "dismissButton", context) +
            HandlerExtractionUtils.extractSlot(call, "confirmButton", context)

        val children = buildList {
            addAll(title)
            addAll(body)
            if (actions.isNotEmpty()) {
                add(
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                        children = actions,
                        name = "AlertDialogActions",
                        sourceLocation = location
                    )
                )
            }
        }
        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                name = "AlertDialog",
                sourceLocation = location
            )
        )
    }
}
