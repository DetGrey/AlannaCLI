package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.core.ir.markOptionalOverlay
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * Call handler for `Scaffold` and `BottomSheetScaffold` layout containers in Jetpack Compose.
 *
 * Unpacks named slots (`topBar`, `bottomBar`, `snackbarHost`, `floatingActionButton`, `sheetContent`) and primary
 * content sequentially into a canonical [ContainerNode] with [LayoutDirection.VERTICAL], matching
 * the structural layout of top-level master screen frames in Figma.
 */
class ScaffoldHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf("Scaffold", "BottomSheetScaffold")

    /**
     * Maps `Scaffold` or `BottomSheetScaffold` to a vertical container that fills the screen, with
     * its top bar, content, bottom bar, optional snackbar, floating action button, and optional overlay sheet content.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()

        val children = mutableListOf<LayoutNode>()

        // 1. Top navigation slot: topBar = { ... }
        children.addAll(HandlerExtractionUtils.extractSlot(call, "topBar", context))

        // 2. Primary screen content: { innerPadding -> ... } or content = { ... }
        val rawContent = extractContent(call, context)

        if (calleeName == "BottomSheetScaffold") {
            children.addAll(rawContent)
            appendSheetContent(call, location, context, children)
        } else {
            val (flowContent, nestedOverlays) = unpackNestedScaffold(rawContent)
            children.addAll(flowContent)

            // 3. Bottom navigation slot: bottomBar = { ... }
            val bottomBar = HandlerExtractionUtils.extractSlot(call, "bottomBar", context)
            context.matchHints?.let { hints -> bottomBar.forEach(hints::markBottomBar) }
            children.addAll(bottomBar)

            // 4. Snackbar slot: snackbarHost = { ... }. It lies over the content and is only drawn with a message.
            children.addAll(HandlerExtractionUtils.extractSlot(call, "snackbarHost", context).map { it.markOptionalOverlay() })

            // 5. Floating action button slot: floatingActionButton = { ... }
            children.addAll(HandlerExtractionUtils.extractSlot(call, "floatingActionButton", context))
            children.addAll(nestedOverlays)
        }

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                sourceLocation = location,
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.FILL())
                ),
                name = calleeName,
                role = ContainerRole.SCAFFOLD
            )
        )
    }

    /**
     * Appends `sheetContent` of a `BottomSheetScaffold` as an overlay container that starts with the sheet's drag
     * handle and is at least as high as the part that shows when the sheet is collapsed (`sheetPeekHeight`).
     *
     * A sheet with a single `Column` is read as that column with the handle on top, because a design has the
     * handle and the content in the same frame. Other content gets a container of its own.
     */
    private fun appendSheetContent(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext,
        target: MutableList<LayoutNode>
    ) {
        val sheetNodes = HandlerExtractionUtils.extractSlot(call, "sheetContent", context)
        if (sheetNodes.isEmpty()) return
        val handle = SheetDragHandle.read(call, SHEET_DRAG_HANDLE, location, context)
        val content = sheetNodes.singleOrNull() as? ContainerNode
        val isColumn = content?.direction?.knownValue() == LayoutDirection.VERTICAL
        val sheet = content?.takeIf { isColumn || handle.isEmpty() } ?: ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = sheetNodes,
            sourceLocation = location,
            name = "BottomSheetScaffoldSheet"
        )
        val minHeight = sheet.constraints.minHeight.takeIf { it != IrValue.Absent } ?: extractPeekHeight(call, context)
        val padding = if (SheetDragHandle.isDefault(call, SHEET_DRAG_HANDLE)) {
            withHandlePadding(sheet.padding, context.material3.bottomSheet.dragHandleVerticalPaddingDp)
        } else {
            sheet.padding
        }
        target.add(
            sheet.copy(
                children = handle + sheet.children,
                padding = padding,
                constraints = sheet.constraints.copy(minHeight = minHeight),
                isOverlay = true
            )
        )
    }

    /** Reads `sheetPeekHeight`, or returns Material 3's height when it is omitted. */
    private fun extractPeekHeight(call: KtCallExpression, context: TransformContext): IrValue<DimensionValue> {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "sheetPeekHeight")
            ?: return IrValue.Known(DimensionValue.Literal(context.material3.bottomSheet.peekHeightDp))
        return ComposeValueParser.extractDimension(argument, context.effectiveDeclarations)
            .knownOrUnknown("Bottom sheet sheetPeekHeight could not be read")
    }

    /**
     * Returns [padding] with the space above the drag handle as its top edge. The top padding of the content lies
     * below the handle, so it is no longer the distance to the top of the sheet.
     */
    private fun withHandlePadding(padding: IrValue<PaddingValues>, handlePaddingDp: Float): IrValue<PaddingValues> {
        val known = padding.knownOrZero() ?: return padding
        return IrValue.Known(
            known.withEdge(PaddingEdge.TOP, handlePaddingDp).copy(contributions = known.contributions - PaddingEdge.TOP)
        )
    }

    /**
     * Flattens a nested `Scaffold` or `BottomSheetScaffold` placed directly inside `Scaffold`'s
     * content slot into flow children and overlay children so top bars and sheets sit at screen level.
     */
    private fun unpackNestedScaffold(content: List<LayoutNode>): Pair<List<LayoutNode>, List<LayoutNode>> {
        val nested = content.singleOrNull() as? ContainerNode ?: return content to emptyList()
        if (nested.role != ContainerRole.SCAFFOLD) return content to emptyList()
        val (overlays, flow) = nested.children.partition { it.isOverlay }
        return flow to overlays
    }

    /** Keeps the known horizontal edges of a zero-inset Scaffold's content padding. */
    private fun extractContent(call: KtCallExpression, context: TransformContext): List<LayoutNode> {
        val lambda = PsiExpressionUtils.findLambda(call, "content")
            ?: return HandlerExtractionUtils.extractChildren(call, context)
        val parameter = if (lambda.functionLiteral.hasParameterSpecification()) {
            lambda.valueParameters.singleOrNull()?.name
        } else "it"
        if (parameter == null || !hasZeroHorizontalInsets(call)) {
            return HandlerExtractionUtils.extractChildren(call, context)
        }
        val padding = KtPsiFactory(call.project).createExpression(
            """PaddingValues(start = 0.dp, top = error("runtime top inset"), end = 0.dp, bottom = error("runtime bottom inset"))"""
        )
        val contentContext = context.copy(localDeclarations = context.localDeclarations + (parameter to padding))
        return HandlerExtractionUtils.extractChildren(call, contentContext)
    }

    /** Reads the left and right arguments of a literal WindowInsets call. */
    private fun hasZeroHorizontalInsets(call: KtCallExpression): Boolean {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "contentWindowInsets") ?: return false
        val insets = PsiExpressionUtils.extractCallExpression(argument) ?: return false
        if (PsiExpressionUtils.extractIdentifierName(insets) != "WindowInsets" || insets.valueArguments.isEmpty()) return false
        return listOf("left" to 0, "right" to 2).all { (edge, index) ->
            PsiExpressionUtils.findArgumentExpression(insets, edge, index)?.text in setOf("0", "0.dp")
        }
    }

    private companion object {
        const val SHEET_DRAG_HANDLE = "sheetDragHandle"
    }
}
