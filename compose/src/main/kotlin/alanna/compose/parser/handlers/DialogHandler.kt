package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Extracts the visual slots of Material and Compose dialog overlays:
 * `AlertDialog`, `Dialog`, `BasicAlertDialog`, `DatePickerDialog`, and `TimePickerDialog`.
 *
 * All dialog nodes are emitted with `isOverlay = true` because Android renders them in a separate
 * modal window above the enclosing screen layout.
 */
class DialogHandler : ComposableCallHandler {
    override val supportedCallees: Set<String> = setOf(
        "AlertDialog",
        "Dialog",
        "BasicAlertDialog",
        "DatePickerDialog",
        "TimePickerDialog"
    )

    /**
     * Maps a dialog call to a vertical overlay [ContainerNode] holding its visual slots and
     * Material 3 container defaults.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "AlertDialog" -> listOf(parseAlertDialog(call, location, context))
            "Dialog", "BasicAlertDialog" -> listOf(parseBasicDialog(callee, call, location, context))
            "DatePickerDialog", "TimePickerDialog" -> listOf(parsePickerDialog(callee, call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Maps `AlertDialog` to a vertical overlay container with its optional `icon`, `title`,
     * `text`, and a horizontal row holding `dismissButton` and `confirmButton`.
     */
    private fun parseAlertDialog(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val dialogDefaults = context.material3.dialog
        val icon = HandlerExtractionUtils.extractSlot(call, "icon", context)
        val title = HandlerExtractionUtils.extractSlot(call, "title", context)
        val body = HandlerExtractionUtils.extractSlot(call, "text", context)
        val actions = buildActionRow(call, location, context, "AlertDialogActions")

        val children = buildList {
            addAll(icon)
            addAll(title)
            addAll(body)
            if (actions != null) add(actions)
        }
        val background = resolveDialogBackground(call, context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(DIALOG_SPACING_REASON),
            padding = IrValue.Known(
                PaddingValues(
                    topDp = dialogDefaults.paddingDp,
                    startDp = dialogDefaults.paddingDp,
                    bottomDp = dialogDefaults.paddingDp,
                    endDp = dialogDefaults.paddingDp
                )
            ),
            children = children,
            style = StyleProperties(
                background = background,
                cornerRadius = HandlerExtractionUtils.extractShape(call, context, context.findThemeShape(dialogDefaults.shape))
            ),
            name = "AlertDialog",
            sourceLocation = location,
            isOverlay = true,
            isModal = true
        )
    }

    /**
     * Maps `Dialog` or `BasicAlertDialog` to an overlay container. When the dialog wraps a single
     * container (such as `Surface { Column { ... } }`), marks that container directly as an overlay
     * so its own shape, padding, and children pair cleanly against the Figma dialog card.
     */
    private fun parseBasicDialog(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val children = HandlerExtractionUtils.extractChildren(call, context)
        val singleContainer = children.singleOrNull() as? ContainerNode
        if (singleContainer != null) {
            return singleContainer.copy(isOverlay = true, isModal = true)
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(DIALOG_SPACING_REASON),
            padding = IrValue.Unknown(DIALOG_PADDING_REASON),
            children = children,
            name = calleeName,
            sourceLocation = location,
            isOverlay = true,
            isModal = true
        )
    }

    /**
     * Maps `DatePickerDialog` or `TimePickerDialog` to a vertical overlay container holding its
     * optional `title`, content lambda, and horizontal action row (`dismissButton`, `confirmButton`).
     */
    private fun parsePickerDialog(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val title = if (calleeName == "TimePickerDialog") {
            HandlerExtractionUtils.extractSlot(call, "title", context)
        } else {
            emptyList()
        }
        val content = HandlerExtractionUtils.extractChildren(call, context)
        val actions = buildActionRow(call, location, context, "${calleeName}Actions")
        val children = buildList {
            addAll(title)
            addAll(content)
            if (actions != null) add(actions)
        }
        val background = resolveDialogBackground(call, context)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(DIALOG_SPACING_REASON),
            padding = IrValue.Unknown(DIALOG_PADDING_REASON),
            children = children,
            style = StyleProperties(
                background = background,
                cornerRadius = HandlerExtractionUtils.extractShape(call, context, context.findThemeShape(context.material3.dialog.shape))
            ),
            name = calleeName,
            sourceLocation = location,
            isOverlay = true,
            isModal = true
        )
    }

    /** Reads `containerColor` on a Material 3 dialog call, falling back to `surfaceContainerHigh`. */
    private fun resolveDialogBackground(
        call: KtCallExpression,
        context: TransformContext
    ): IrValue<BackgroundStyle> =
        PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(context.material3.dialog.containerColor)))

    /**
     * Builds an end-aligned, full-width horizontal action row from `dismissButton` and `confirmButton`
     * when either is present. Spacing and padding remain unknown because Material 3 dialogs manage them.
     */
    private fun buildActionRow(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext,
        rowName: String
    ): ContainerNode? {
        val actions = HandlerExtractionUtils.extractSlot(call, "dismissButton", context) +
            HandlerExtractionUtils.extractSlot(call, "confirmButton", context)
        if (actions.isEmpty()) return null
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown(DIALOG_SPACING_REASON),
            padding = IrValue.Unknown(DIALOG_PADDING_REASON),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.END)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = actions,
            name = rowName,
            sourceLocation = location
        )
    }

    private companion object {
        const val DIALOG_SPACING_REASON = "Dialog internal spacing is managed by Material 3"
        const val DIALOG_PADDING_REASON = "Dialog padding is defined by its content surface or Material 3"
    }
}
