package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
import alanna.diff.engine.FreePositionPlacement.MAX_WRAPPER_DEPTH
import alanna.diff.engine.FreePositionPlacement.glyphEdgeInset
import alanna.diff.engine.FreePositionPlacement.parentFor
import java.util.IdentityHashMap

/**
 * The parents of a pair whose design parent is a frame without Auto Layout.
 *
 * Such a frame has no padding or spacing. It places each child at a position, so the inset that
 * Compose writes as `Modifier.padding(...)` is the child's distance from the frame's edges or from
 * the sibling above it.
 *
 * @property designParentBounds Bounding box of the design frame without Auto Layout.
 * @property designSiblingBounds Bounding boxes of the frame's visible children.
 * @property composeParent Compose container paired with the design frame.
 */
data class FreePositionParent(
    val designParentBounds: DesignBounds,
    val designSiblingBounds: List<DesignBounds>,
    val composeParent: ContainerNode
)

/**
 * Compares the position of a child in a design frame without Auto Layout with Compose padding.
 *
 * Example: a design frame places a content frame 24dp from its left edge and 25dp below the image
 * above it. The Compose code writes the same layout as
 * `Column { Image(); Column(Modifier.padding(start = 24.dp, top = 25.dp)) { ... } }`.
 * Both put the content at the same place, so the design child is compared as if it had
 * 24dp start and 25dp top padding.
 */
internal object FreePositionPlacement {

    /**
     * Builds the parent information for the children of [designParent], or returns `null` when the
     * design parent uses Auto Layout or its position is not known.
     *
     * @param designParent Design container whose children are about to be compared.
     * @param composeParent Compose container paired with [designParent].
     * @param hints Design hints holding the original layer bounds.
     */
    fun parentFor(designParent: ContainerNode, composeParent: LayoutNode, hints: LayoutMatchHints): FreePositionParent? {
        if (designParent.direction !is IrValue.Unknown) return null
        val container = composeParent as? ContainerNode ?: return null
        if (container.direction.knownValue() != LayoutDirection.VERTICAL) return null
        val parentBounds = hints.findDesignBounds(designParent) ?: return null
        val siblings = designParent.children.mapNotNull { hints.findDesignBounds(it) }
        return FreePositionParent(parentBounds, siblings, container)
    }

    /**
     * Returns [design] with padding that includes its position in a design frame without Auto Layout.
     *
     * - Start: the distance from the frame's left edge, when the Compose column places children at its start.
     * - End: the distance from the frame's right edge, when the Compose child fills the column's width.
     * - Top: the distance from the nearest sibling above, or from the frame's top edge.
     * - Bottom: not measured. The design frame has no fixed end for its content.
     *
     * The Compose column's own padding and arrangement gap are subtracted, because the design position
     * already holds them. An edge that cannot be measured is left unknown, so it is not compared.
     *
     * @param design Design container paired with [compose].
     * @param compose Compose child as it appears under the Compose parent, used to find its place.
     * @param effectiveCompose Compose container after folding, used for its sizing.
     * @param parent Parent information from [parentFor].
     * @param hints Design hints holding the original layer bounds.
     * @param roundingDp Allowance used when deciding whether a sibling ends above the child, normally
     *   [ValidationContext.DESIGN_ROUNDING_DP].
     * @param sectionBounds Bounds of [design] when it is a section of loose layers. Its edges are the
     *   edges of its outer layers, so it has no padding of its own.
     * @return The design container used for the pair's rules, or [design] when its position is not known.
     */
    fun withPositionInset(
        design: ContainerNode,
        compose: LayoutNode,
        effectiveCompose: ContainerNode,
        parent: FreePositionParent,
        hints: LayoutMatchHints,
        roundingDp: Float,
        sectionBounds: DesignBounds? = null
    ): ContainerNode {
        val bounds = sectionBounds ?: hints.findDesignBounds(design) ?: return design
        val ownPadding = if (sectionBounds != null) PaddingValues() else when (val padding = design.padding) {
            IrValue.Absent -> PaddingValues()
            is IrValue.Known -> padding.value
            is IrValue.Unknown -> return design
        }
        val column = parent.composeParent
        val columnPadding = when (val padding = column.padding) {
            IrValue.Absent -> PaddingValues()
            is IrValue.Known -> padding.value
            is IrValue.Unknown -> null
        }
        // `Column(horizontalAlignment = Alignment.CenterHorizontally)` moves children away from the start edge.
        val startsAtEdge = column.alignment.counter.let { it == IrValue.Absent || it.knownValue() == CounterAlignment.START } &&
            !effectiveCompose.constraints.hasSelfAlignment &&
            // A section's left edge is its leftmost layer. It is the Compose column's content start only
            // when that column places its own children at the start, not in `CenterHorizontally`.
            (sectionBounds == null || effectiveCompose.alignment.counter.let { it == IrValue.Absent || it.knownValue() == CounterAlignment.START })
        val start = if (startsAtEdge) {
            edgeInset(bounds.left - parent.designParentBounds.left, ownPadding, columnPadding, PaddingEdge.START)
        } else null
        // A section's right edge is its widest layer, not the end of the Compose column, so it is not measured.
        val fillsWidth = sectionBounds == null && effectiveCompose.constraints.horizontal.knownValue() is SizingRule.FILL
        val end = if (fillsWidth) {
            edgeInset(parent.designParentBounds.right - bounds.right, ownPadding, columnPadding, PaddingEdge.END)
        } else null
        val top = topInset(bounds, ownPadding, compose, parent, roundingDp)

        var padding = PaddingValues(
            topDp = top ?: 0f,
            startDp = start ?: 0f,
            endDp = end ?: 0f
        )
        if (top == null) padding = padding.withContribution(PaddingEdge.TOP, UNMEASURED)
        if (start == null) padding = padding.withContribution(PaddingEdge.START, UNMEASURED)
        if (end == null) padding = padding.withContribution(PaddingEdge.END, UNMEASURED)
        padding = padding.withContribution(PaddingEdge.BOTTOM, UNMEASURED)
        return design.copy(padding = IrValue.Known(padding))
    }

    /**
     * Returns the row section [design] with start and end padding measured from the painted card behind it.
     *
     * A design group without Auto Layout hugs its layers, so the padding of
     * `Row(Modifier.padding(horizontal = 20.dp)) { Icon(); Text(); Icon() }` only shows as the distance
     * between the outer layers and the card's edges. Example: the card starts at x 1780 and the first
     * layer at x 1800, so the expected start padding is 20dp.
     *
     * An icon glyph is often narrower than the Compose icon box, e.g. an 11dp wide glyph in a 20dp
     * `Icon`. The glyph may sit anywhere in the box, so the Compose padding may be up to 9dp smaller
     * on that edge, see [glyphEdgeInset].
     *
     * Top and bottom are not measured: the row shares the card's height with the divider below it.
     * All edges stay unmeasured when the card is not known. The layout is read from left to right, so
     * start is the left edge.
     *
     * @param design Section of loose layers ordered from left to right.
     * @param compose Compose row paired with [design].
     * @param sectionBounds Union of the bounds of the section's layers.
     * @param surface Bounds of the painted card, or `null` when there is none.
     * @param hints Design hints holding the original layer bounds.
     * @return [design] with measured or unmeasured padding on each edge.
     */
    fun withSurfaceInset(
        design: ContainerNode,
        compose: ContainerNode,
        sectionBounds: DesignBounds,
        surface: DesignBounds?,
        hints: LayoutMatchHints
    ): ContainerNode {
        var start: Float? = null
        var end: Float? = null
        if (surface != null) {
            val composePadding = compose.padding.knownValue()
            val composeChildren = filterVisualComposeNodes(compose.children)
            start = glyphEdgeInset(
                sectionBounds.left - surface.left, design.children.firstOrNull(), composeChildren.firstOrNull(),
                composePadding, PaddingEdge.START, hints
            )
            end = glyphEdgeInset(
                surface.right - sectionBounds.right, design.children.lastOrNull(), composeChildren.lastOrNull(),
                composePadding, PaddingEdge.END, hints
            )
        }
        var padding = PaddingValues(startDp = start ?: 0f, endDp = end ?: 0f)
            .withContribution(PaddingEdge.TOP, UNMEASURED)
            .withContribution(PaddingEdge.BOTTOM, UNMEASURED)
        if (start == null) padding = padding.withContribution(PaddingEdge.START, UNMEASURED)
        if (end == null) padding = padding.withContribution(PaddingEdge.END, UNMEASURED)
        return design.copy(padding = IrValue.Known(padding))
    }

    /**
     * Returns the expected padding on one edge of a row section.
     *
     * When both edge children are icons and the design glyph is narrower than the fixed Compose icon box,
     * any Compose padding in `[inset - (box - glyph), inset]` puts the glyph at the design position. The
     * Compose padding is then expected as it is, and a value outside the range is expected at the nearest
     * end. Example: inset 20dp, glyph 11dp, box 20dp gives the range 11..20dp, so 14dp is accepted and
     * 32dp is expected to be 20dp.
     *
     * @param inset Distance between the outer design layer and the card's edge.
     * @param designEdge Outer design layer on this edge.
     * @param composeEdge Outer Compose child on this edge.
     * @param composePadding Padding of the Compose row, or `null` when unknown.
     * @param edge START or END.
     * @param hints Design hints holding the glyph bounds.
     * @return The expected padding in dp, or `null` when the layer lies outside the card.
     */
    private fun glyphEdgeInset(
        inset: Float,
        designEdge: LayoutNode?,
        composeEdge: LayoutNode?,
        composePadding: PaddingValues?,
        edge: PaddingEdge,
        hints: LayoutMatchHints
    ): Float? {
        if (inset < 0f) return null
        val glyph = designEdge as? LeafNode ?: return inset
        val icon = composeEdge as? LeafNode ?: return inset
        if (glyph.kind != LeafKind.ICON || icon.kind != LeafKind.ICON) return inset
        // Only a plain literal such as `padding(start = 20.dp)` is placed in the range.
        if (composePadding == null || !composePadding.contributions[edge].isNullOrEmpty()) return inset
        val composeInset = composePadding.baseLiteralDp(edge)
        val glyphBounds = hints.findDesignBounds(glyph) ?: return inset
        // `Icon(Modifier.size(20.dp))` has a fixed 20dp box.
        val box = (icon.constraints.horizontal.knownValue() as? SizingRule.FIXED)?.measure?.knownValue()
            as? DimensionValue.Literal ?: return inset
        val slack = box.dp - (glyphBounds.right - glyphBounds.left)
        if (slack <= 0f) return inset
        return composeInset.coerceIn((inset - slack).coerceAtLeast(0f), inset)
    }

    /**
     * Adds the design child's own padding to its distance from the frame edge and removes the
     * Compose column's padding on that edge.
     *
     * @return The inset in dp, or `null` when a value is unknown or the result is negative.
     */
    private fun edgeInset(
        distance: Float,
        ownPadding: PaddingValues,
        columnPadding: PaddingValues?,
        edge: PaddingEdge
    ): Float? {
        val own = ownPadding.effectiveDp(edge).knownValue() ?: return null
        val outer = columnPadding?.effectiveDp(edge)?.knownValue() ?: return null
        return (distance + own - outer).takeIf { it.isFinite() && it >= 0f }
    }

    /**
     * Measures the space above the design child and removes the Compose space before the child:
     * the column's top padding for its first child, or the arrangement gap after the child before it.
     *
     * @return The top inset in dp, or `null` when the Compose space before the child is not known or
     *   another layer covers the child's top edge.
     */
    private fun topInset(
        bounds: DesignBounds,
        ownPadding: PaddingValues,
        compose: LayoutNode,
        parent: FreePositionParent,
        roundingDp: Float
    ): Float? {
        // A layer that covers the child's top edge, e.g. a translucent bar over a picture, places it
        // by overlap, which Compose padding does not describe.
        if (parent.designSiblingBounds.any { it.top < bounds.top - roundingDp && it.bottom > bounds.top + roundingDp }) return null
        // The nearest sibling that ends above this child, e.g. an image above a content frame.
        val above = parent.designSiblingBounds
            .filter { it != bounds && it.bottom <= bounds.top + roundingDp }
            .maxOfOrNull { it.bottom }
        val distance = bounds.top - (above ?: parent.designParentBounds.top)
        val composeSpace = composeSpaceBefore(compose, parent.composeParent) ?: return null
        val own = ownPadding.effectiveDp(PaddingEdge.TOP).knownValue() ?: return null
        return (distance + own - composeSpace).takeIf { it.isFinite() && it >= 0f }
    }

    /**
     * Finds the Compose space before [compose]: the arrangement gap after its previous sibling, or
     * the column's top padding when it is the column's first child. The child may sit in a selected
     * `when` branch or in a plain wrapper column, e.g. `Column { Column { Image(); Content() } }`.
     * For the first child of a wrapper column, the space is the wrapper's top padding plus the space
     * before the wrapper, e.g. `Column { Bar(); Column { Header() } }` gives 0dp before `Header()`.
     *
     * @param depth Number of wrapper columns already passed, limited by [MAX_WRAPPER_DEPTH].
     * @return The space in dp, or `null` when the child is not found or the space is not known.
     */
    private fun composeSpaceBefore(compose: LayoutNode, column: ContainerNode, depth: Int = 0): Float? {
        val (holder, index, directChild) = findHolder(column, compose, IdentityHashMap()) ?: return null
        if (holder.direction.knownValue() != LayoutDirection.VERTICAL) return null
        // `Arrangement.Center`, `Bottom` or `SpaceBetween` moves the child by the free space, which is not known here.
        val primary = holder.alignment.primary
        if (primary != IrValue.Absent && primary.knownValue() != PrimaryAlignment.START) return null
        // A `Modifier.weight(1f)` sibling before the child takes the free space, so the gap is not fixed.
        val rawIndex = holder.children.indexOfFirst { it === directChild }
        if (rawIndex < 0 || holder.children.take(rawIndex).any { it.constraints.weight != IrValue.Absent }) return null
        if (index > 0) {
            return when (val spacing = holder.spacing) {
                IrValue.Absent -> 0f
                is IrValue.Known -> spacing.value.gapDp(index - 1).knownValue()
                is IrValue.Unknown -> null
            }
        }
        val ownTop = when (val padding = holder.padding) {
            IrValue.Absent -> 0f
            is IrValue.Known -> padding.value.effectiveDp(PaddingEdge.TOP).knownValue()
            is IrValue.Unknown -> null
        } ?: return null
        if (holder === column) return ownTop
        // The first child of a wrapper column starts where the wrapper's content starts.
        if (depth >= MAX_WRAPPER_DEPTH) return null
        val before = composeSpaceBefore(holder, column, depth + 1) ?: return null
        return ownTop + before
    }

    /**
     * Finds the container that holds [target] as a direct visible child, searching through
     * containers and `when` branches. A child inside a `when` branch is held by the container around
     * the `when`, e.g. `Column { Bar(); when { passed -> PassedBody(); else -> FailedBody() } }`
     * holds `PassedBody()` at index 1.
     *
     * @param enclosing The container around [node] and the index of [node] in it, when [node] is a `when`.
     * @return The holder, the child's index among its visible children, and the holder's direct child
     *   that contains [target] (the child itself or its `when`), or `null` when not found.
     */
    private fun findHolder(
        node: LayoutNode,
        target: LayoutNode,
        visited: IdentityHashMap<LayoutNode, Unit>,
        enclosing: Pair<ContainerNode, Int>? = null
    ): Holder? {
        if (visited.put(node, Unit) != null) return null
        when (node) {
            is ContainerNode -> {
                val children = filterVisualComposeNodes(node.children)
                val index = children.indexOfFirst { it === target }
                if (index >= 0) return Holder(node, index, target)
                children.forEachIndexed { childIndex, child ->
                    findHolder(child, target, visited, node to childIndex)?.let { return it }
                }
            }
            is ChoiceNode -> {
                for (branch in node.branches) {
                    val position = branch.nodes.indexOfFirst { it === target }
                    if (position >= 0 && enclosing != null) {
                        return Holder(enclosing.first, enclosing.second + position, node)
                    }
                }
                node.branches.flatMap { it.nodes }.forEach { child ->
                    findHolder(child, target, visited)?.let { return it }
                }
            }
            else -> return null
        }
        return null
    }

    /**
     * A Compose container that holds a child.
     *
     * @property container The holding container.
     * @property index The child's index among the container's visible children.
     * @property directChild The container's own child that is or contains the child, e.g. its `when`.
     */
    private data class Holder(val container: ContainerNode, val index: Int, val directChild: LayoutNode)

    /** Highest number of wrapper columns passed when looking for the space before a child. */
    private const val MAX_WRAPPER_DEPTH = 4

    /** Marks an edge whose design inset cannot be measured. */
    private val UNMEASURED: IrValue<DimensionValue> = IrValue.Unknown("The design frame places this layer by position")
}
