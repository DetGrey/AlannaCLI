package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.ComposeAlignmentParser
import alanna.compose.parser.values.ComposeArrangementParser
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.ParsedArrangement
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.GridLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * Call handler for scrollable lazy list and grid containers in Jetpack Compose:
 * `LazyColumn`, `LazyRow`, `LazyVerticalGrid`, `LazyHorizontalGrid`,
 * `LazyVerticalStaggeredGrid`, and `LazyHorizontalStaggeredGrid`.
 *
 * Extracts template children from `LazyListScope` / `LazyGridScope` declarations
 * (`item`, `items`, `itemsIndexed`) without requiring runtime data evaluation
 * (Single Template Extraction).
 */
class LazyListHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "LazyColumn",
        "LazyRow",
        "LazyVerticalGrid",
        "LazyHorizontalGrid",
        "LazyVerticalStaggeredGrid",
        "LazyHorizontalStaggeredGrid",
        "HorizontalMultiBrowseCarousel",
        "HorizontalUncontainedCarousel",
        "HorizontalCenteredHeroCarousel"
    )

    /**
     * Reads a lazy list, grid, or Material 3 carousel, including placement, content padding, and item templates.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName in CAROUSEL_CALLEES) {
            return listOf(parseCarousel(calleeName, call, location, context))
        }

        val isVertical = calleeName in VERTICAL_CALLEES
        val isGrid = calleeName in GRID_CALLEES
        val direction = if (isVertical) LayoutDirection.VERTICAL else LayoutDirection.HORIZONTAL

        val arrangementArg = if (isVertical) "verticalArrangement" else "horizontalArrangement"
        val explicitArrangement = PsiExpressionUtils.findArgument(
            call,
            arrangementArg,
            positionalIndex = if (isGrid) null else 4
        )
        val arrangement = resolveGridOrListArrangement(
            call = call,
            calleeName = calleeName,
            explicitArrangement = explicitArrangement,
            direction = direction,
            isVertical = isVertical,
            declarations = context.effectiveDeclarations
        )

        val counterAlignment = if (isGrid) {
            IrValue.Absent
        } else {
            val alignmentArg = if (isVertical) "horizontalAlignment" else "verticalAlignment"
            ComposeAlignmentParser.parseCounterAlignment(call, alignmentArg, positionalIndex = 5, declarations = context.effectiveDeclarations)
        }

        // reverseLayout only changes the default. A written arrangement always takes precedence.
        val primary = if (explicitArrangement != null) {
            arrangement.alignment
        } else {
            defaultPrimaryAlignment(call, context, positionalIndex = if (isGrid) null else 3)
        }
        val alignment = Alignment(primary = primary, counter = counterAlignment)

        val children = extractLazyChildren(call, context)
        val contentPaddingIndex = if (isGrid) null else 2
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context, contentPaddingIndex)
        val grid = if (isGrid) parseGridLayout(call, isVertical, context) else null

        return listOf(
            ContainerNode(
                direction = IrValue.Known(direction),
                spacing = arrangement.spacing,
                // A spacing finding points at the arrangement argument, e.g. `verticalArrangement = Arrangement.spacedBy(8.dp)`.
                spacingLocations = listOfNotNull(explicitArrangement?.let { context.locateInFile(it) }),
                alignment = alignment,
                grid = grid,
                scroll = ScrollBehavior(
                    contentInsets = contentPadding,
                    insetsLocation = HandlerExtractionUtils.locateContentPadding(call, context, contentPaddingIndex)
                ),
                children = children,
                sourceLocation = location,
                name = calleeName,
                role = if (isGrid) ContainerRole.LAZY_GRID else ContainerRole.LAZY_LIST
            )
        )
    }

    /**
     * Reads `columns` / `rows` (`GridCells.Fixed(k)` or `StaggeredGridCells.Fixed(k)`) and
     * cross-axis spacing for a lazy grid. Adaptive or unreadable cell definitions become [IrValue.Unknown].
     */
    private fun parseGridLayout(
        call: KtCallExpression,
        isVertical: Boolean,
        context: TransformContext
    ): GridLayout {
        val spanArgName = if (isVertical) "columns" else "rows"
        val spanArg = PsiExpressionUtils.findArgument(call, spanArgName, positionalIndex = 0)
        val spanCount = parseGridSpanCount(spanArg?.getArgumentExpression(), context.effectiveDeclarations)
        val crossArgName = if (isVertical) "horizontalArrangement" else "verticalArrangement"
        val crossAxis = if (isVertical) LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
        val crossArg = PsiExpressionUtils.findArgument(call, crossArgName)
        val crossSpacing = if (crossArg != null) {
            ComposeArrangementParser.parseArrangementExpression(
                crossArg.getArgumentExpression(),
                crossAxis,
                context.effectiveDeclarations
            ).spacing
        } else {
            IrValue.Known(Spacing.Uniform(0f))
        }
        return GridLayout(
            spanCount = spanCount,
            crossAxisSpacing = crossSpacing,
            spanLocation = spanArg?.let { context.locateInFile(it) }
        )
    }

    private fun parseGridSpanCount(
        expression: KtExpression?,
        declarations: Map<String, KtExpression>
    ): IrValue<Int> {
        val unwrapped = KtPsiUtil.deparenthesize(expression) ?: return IrValue.Unknown("Grid span count is missing")
        val call = when (unwrapped) {
            is KtCallExpression -> unwrapped
            is KtDotQualifiedExpression -> unwrapped.selectorExpression as? KtCallExpression
            else -> null
        } ?: return IrValue.Unknown("Grid span count could not be read")
        if (PsiExpressionUtils.extractIdentifierName(call) != "Fixed") {
            return IrValue.Unknown("Grid span count depends on available space")
        }
        val countExpr = PsiExpressionUtils.findArgumentExpression(call, "count", positionalIndex = 0)
        val count = ComposeValueParser.extractIntegerLiteral(countExpr, declarations)
        return if (count != null && count > 0) {
            IrValue.Known(count)
        } else {
            IrValue.Unknown("Grid span count could not be read")
        }
    }

    /**
     * Reads the item arrangement of a lazy list or grid, or a staggered grid's item spacing.
     * A named gap such as `spacedBy(ItemGap)` is read from [declarations].
     */
    private fun resolveGridOrListArrangement(
        call: KtCallExpression,
        calleeName: String,
        explicitArrangement: KtValueArgument?,
        direction: LayoutDirection,
        isVertical: Boolean,
        declarations: Map<String, KtExpression>
    ): ParsedArrangement {
        if (explicitArrangement != null) {
            return ComposeArrangementParser.parseArrangementExpression(
                explicitArrangement.getArgumentExpression(),
                direction,
                declarations
            )
        }
        if (calleeName in STAGGERED_GRID_CALLEES) {
            val spacingArg = if (isVertical) "verticalItemSpacing" else "horizontalItemSpacing"
            val spacingExpr = PsiExpressionUtils.findArgumentExpression(call, spacingArg)
            if (spacingExpr != null) {
                val spacing = ComposeArrangementParser.extractSpacing(spacingExpr, declarations)
                    .knownOrUnknown("Staggered grid item spacing could not be read")
                return ParsedArrangement(spacing = spacing)
            }
        }
        return ParsedArrangement()
    }

    /**
     * Reads the placement from `reverseLayout` when the lazy list or grid has no explicit arrangement.
     */
    private fun defaultPrimaryAlignment(
        call: KtCallExpression,
        context: TransformContext,
        positionalIndex: Int?
    ): IrValue<PrimaryAlignment> {
        val reverse = PsiExpressionUtils.findArgument(call, "reverseLayout", positionalIndex = positionalIndex)
            ?: return IrValue.Known(PrimaryAlignment.START)
        return when (ComposeValueParser.resolveBoolean(reverse.getArgumentExpression(), context.effectiveDeclarations)) {
            true -> IrValue.Known(PrimaryAlignment.END)
            false -> IrValue.Known(PrimaryAlignment.START)
            null -> IrValue.Unknown("reverseLayout value could not be read")
        }
    }

    /**
     * Inspects the `LazyListScope` / `LazyGridScope` lambda block—or a forwarded `content` slot—and
     * extracts child item templates by delegating to [TransformContext.extractNodesFromBlock] under
     * [TransformContext.inLazyListScope].
     *
     * @param call The scrollable lazy list or grid call expression.
     * @param context Active transformation context.
     * @return List of extracted child [LayoutNode] templates.
     */
    private fun extractLazyChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val inlineBlock = PsiExpressionUtils.findLambda(call, "content")?.bodyExpression
        if (inlineBlock != null) {
            return context.extractNodesFromBlock(inlineBlock, context.copy(inLazyListScope = true))
        }
        val slot = HandlerExtractionUtils.resolveForwardedSlot(call, "content", context) ?: return emptyList()
        return slot.evaluate(inLazyListScope = true)
    }

    /**
     * Reads `HorizontalMultiBrowseCarousel` or `HorizontalUncontainedCarousel` as a horizontal
     * scrollable container whose item lambda is wrapped in a [RepeatNode].
     */
    private fun parseCarousel(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val spacingArg = PsiExpressionUtils.findArgument(call, "itemSpacing")
        val spacing = if (spacingArg == null) {
            IrValue.Known(Spacing.Uniform(0f))
        } else {
            val dp = ComposeValueParser.extractDp(spacingArg.getArgumentExpression(), context.effectiveDeclarations).knownValue()
            dp?.let { IrValue.Known(Spacing.Uniform(it)) } ?: IrValue.Unknown("Carousel itemSpacing could not be read")
        }
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context)
        val rawItemNodes = HandlerExtractionUtils.extractChildren(call, context)
        val itemNodes = if (calleeName in DYNAMIC_WIDTH_CAROUSELS) {
            rawItemNodes.map(::markMultiBrowseItemWidthUnknown)
        } else {
            rawItemNodes
        }
        val children = if (itemNodes.isEmpty()) {
            emptyList()
        } else {
            listOf(RepeatNode(nodes = itemNodes, count = IrValue.Unknown("Carousel item count is dynamic"), sourceLocation = location))
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = spacing,
            spacingLocations = listOfNotNull(spacingArg?.let { context.locateInFile(it) }),
            scroll = ScrollBehavior(
                contentInsets = contentPadding,
                insetsLocation = HandlerExtractionUtils.locateContentPadding(call, context)
            ),
            children = children,
            sourceLocation = location,
            name = calleeName,
            role = ContainerRole.LAZY_LIST
        )
    }

    /**
     * Replaces horizontal `FILL` sizing on a direct `HorizontalMultiBrowseCarousel` item with
     * [IrValue.Unknown], because Material 3 distributes item widths dynamically across carousel
     * keylines rather than letting an item fill the full carousel width.
     */
    private fun markMultiBrowseItemWidthUnknown(node: LayoutNode): LayoutNode {
        fun updateConstraints(constraints: SizingConstraints): SizingConstraints =
            if (constraints.horizontal.knownValue() is SizingRule.FILL) {
                constraints.copy(horizontal = IrValue.Unknown(MULTI_BROWSE_ITEM_WIDTH_REASON))
            } else {
                constraints
            }
        return when (node) {
            is ContainerNode -> node.copy(constraints = updateConstraints(node.constraints))
            is LeafNode -> node.copy(constraints = updateConstraints(node.constraints))
            is TextNode -> node.copy(constraints = updateConstraints(node.constraints))
            is ChoiceNode -> node.copy(
                branches = node.branches.map { branch ->
                    branch.copy(nodes = branch.nodes.map(::markMultiBrowseItemWidthUnknown))
                }
            )
            is RepeatNode -> node.copy(nodes = node.nodes.map(::markMultiBrowseItemWidthUnknown))
        }
    }

    private companion object {
        const val MULTI_BROWSE_ITEM_WIDTH_REASON =
            "Carousel item width is distributed dynamically by Material 3"
        val DYNAMIC_WIDTH_CAROUSELS: Set<String> = setOf(
            "HorizontalMultiBrowseCarousel",
            "HorizontalCenteredHeroCarousel"
        )
        val CAROUSEL_CALLEES: Set<String> = DYNAMIC_WIDTH_CAROUSELS + "HorizontalUncontainedCarousel"
        val VERTICAL_CALLEES: Set<String> = setOf(
            "LazyColumn",
            "LazyVerticalGrid",
            "LazyVerticalStaggeredGrid"
        )
        val GRID_CALLEES: Set<String> = setOf(
            "LazyVerticalGrid",
            "LazyHorizontalGrid",
            "LazyVerticalStaggeredGrid",
            "LazyHorizontalStaggeredGrid"
        )
        val STAGGERED_GRID_CALLEES: Set<String> = setOf(
            "LazyVerticalStaggeredGrid",
            "LazyHorizontalStaggeredGrid"
        )
    }
}
