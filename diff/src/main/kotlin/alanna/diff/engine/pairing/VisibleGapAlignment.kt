package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.spacingFromGaps
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isWithinDesignRounding
import alanna.diff.shared.paintsOwnEdge

/**
 * Compares the distance that is seen between two neighbours, which is the gap of their parent plus the empty
 * space the neighbours hold themselves. The same distance can be written in several ways. For example,
 * `Column { Title(); LazyColumn(contentPadding = PaddingValues(16.dp)) { ... } }` looks the same as a design frame
 * with a 16dp gap and no padding in the list.
 *
 * When the distance is the same on both sides, the design is rewritten to split it like the code does, so the
 * spacing rule finds no difference. A different distance is left as it is and reported by the rule.
 * [alanna.diff.engine.folding.moveEdgeChildInsetToParent] does the same at the outer edges of a container.
 */
internal object VisibleGapAlignment {

    /**
     * Splits the equal distances between the children of [design] like [compose] does.
     *
     * Nothing changes when the children do not line up one to one, when either side spreads its children, or in a
     * scaffold, which places its children in slots.
     *
     * @param design Design container paired with [compose].
     * @param compose Compose container paired with [design].
     * @param steps Pairing of their children, in design order.
     * @return The design and the steps to compare, or `null` when nothing changes.
     */
    fun align(design: ContainerNode, compose: ContainerNode, steps: List<ChildAlignmentStep>): Result? {
        val axis = LayoutAxis.of(design.direction.knownValue()) ?: return null
        if (!haveComparableGaps(design, compose, steps)) return null
        val gaps = (0 until steps.lastIndex).map { readGap(design, it) }.toMutableList()
        val newSteps = steps.toMutableList()
        var changed = false
        for (index in gaps.indices) {
            val before = newSteps.pairAt(index, design) ?: continue
            val after = newSteps.pairAt(index + 1, design) ?: continue
            val composeGap = readGap(compose, index) ?: continue
            if (!looksTheSame(gaps[index], composeGap, EdgeSpace.of(before, axis.endEdge), EdgeSpace.of(after, axis.startEdge))) continue
            gaps[index] = composeGap
            newSteps[index] = splitLikeCode(before, axis.endEdge)
            newSteps[index + 1] = splitLikeCode(after, axis.startEdge)
            changed = true
        }
        if (!changed) return null
        val children = design.children.mapIndexed { index, child -> newSteps.pairAt(index, design)?.figma ?: child }
        return Result(design.copy(spacing = IrValue.Known(spacingFromGaps(gaps)), children = children), newSteps)
    }

    /**
     * Returns `true` when gap number n lies between the same neighbours on both sides and has a fixed distance.
     */
    private fun haveComparableGaps(design: ContainerNode, compose: ContainerNode, steps: List<ChildAlignmentStep>): Boolean {
        if (compose.direction != design.direction || compose.role == ContainerRole.SCAFFOLD) return false
        if (listOf(design, compose).any { it.alignment.primary.knownValue()?.isDistributed == true }) return false
        val childCount = filterVisualComposeNodes(compose.children).size
        return childCount > 1 && steps.size == childCount && design.children.size == childCount
    }

    /**
     * Compares the whole distance between two neighbours.
     *
     * @param designGap Gap in the design, or `null` when it is not known.
     * @param composeGap Gap in the code.
     * @param before Space at the end of the first neighbour, or `null` when it is not known.
     * @param after Space at the start of the second neighbour, or `null` when it is not known.
     * @return `true` when the distance is the same and at least one neighbour holds a part of it.
     */
    private fun looksTheSame(designGap: Float?, composeGap: Float, before: EdgeSpace?, after: EdgeSpace?): Boolean {
        if (designGap == null || before == null || after == null || (before.isEmpty && after.isEmpty)) return false
        return isWithinDesignRounding(
            designGap + before.designDp + after.designDp,
            composeGap + before.composeDp + after.composeDp
        )
    }

    /** Returns the pair at [index] when it holds the design child at the same place, and `null` for any other step. */
    private fun List<ChildAlignmentStep>.pairAt(index: Int, design: ContainerNode): ChildAlignmentStep.MatchedPair? =
        (this[index] as? ChildAlignmentStep.MatchedPair)?.takeIf { it.figma.id != null && it.figma.id == design.children[index].id }

    private fun readGap(container: ContainerNode, index: Int): Float? =
        if (container.spacing == IrValue.Absent) 0f else container.spacing.knownValue()?.gapDp(index)?.knownValue()

    /**
     * Moves the space on [edge] of both nodes in [pair] so that the rules find no difference there. The design gets
     * the padding of the code, and `contentPadding` is removed because it is already counted in the distance.
     */
    private fun splitLikeCode(pair: ChildAlignmentStep.MatchedPair, edge: PaddingEdge): ChildAlignmentStep.MatchedPair {
        val compose = pair.compose as? ContainerNode
        val scroll = compose?.scroll
        val insets = scroll?.contentInsets?.knownValue()
        val newCompose = if (scroll == null || insets == null) pair.compose
        else compose.copy(scroll = scroll.copy(contentInsets = IrValue.Known(insets.replaceEdge(edge, 0f))))

        val design = pair.figma as? ContainerNode
        // The padding inside a painted node is not part of the distance, so it is still compared.
        if (design == null || design.style.paintsOwnEdge) return pair.copy(compose = newCompose)
        val composeDp = compose?.padding?.knownOrZero()?.effectiveDp(edge)?.knownValue() ?: 0f
        val padding = design.padding.knownOrZero() ?: PaddingValues()
        return pair.copy(
            figma = design.copy(padding = IrValue.Known(padding.replaceEdge(edge, composeDp))),
            compose = newCompose
        )
    }

    /** Sets the total on [edge] to [dp], also when it was built from named values. */
    private fun PaddingValues.replaceEdge(edge: PaddingEdge, dp: Float): PaddingValues =
        withEdge(edge, dp).copy(contributions = contributions - edge)

    /**
     * Empty space at one edge of a pair, outside anything the nodes draw.
     *
     * @property designDp Space in the design node.
     * @property composeDp Space in the Compose node.
     */
    private class EdgeSpace(val designDp: Float, val composeDp: Float) {
        val isEmpty: Boolean get() = designDp == 0f && composeDp == 0f

        companion object {
            /**
             * Reads the space at [edge] of both nodes in [pair]. A node with a background or border only counts its
             * outer margin, because its own edge is seen.
             *
             * @return The space, or `null` when a value cannot be read, a node lies on top of the others, or only one
             *   of two containers is painted.
             */
            fun of(pair: ChildAlignmentStep.MatchedPair, edge: PaddingEdge): EdgeSpace? {
                val nodes = listOf(pair.figma, pair.compose)
                if (nodes.any { it.isOverlay }) return null
                val containers = nodes.filterIsInstance<ContainerNode>()
                if (containers.distinctBy { it.style.paintsOwnEdge }.size > 1) return null
                // A design with its own scroll insets is compared with `contentPadding` separately.
                if ((pair.figma as? ContainerNode)?.scrollContentInsets?.let { it != IrValue.Absent } == true) return null
                return EdgeSpace(
                    designDp = spaceOf(pair.figma, edge) ?: return null,
                    composeDp = spaceOf(pair.compose, edge) ?: return null
                )
            }

            private fun spaceOf(node: LayoutNode, edge: PaddingEdge): Float? {
                if (node !is ContainerNode) return 0f
                val parts = if (node.style.paintsOwnEdge) listOf(node.margin) else listOf(node.margin, node.padding, node.scrollContentInsets)
                val distances = parts.map { it.knownOrZero()?.effectiveDp(edge)?.knownValue() ?: return null }
                // `contentPadding` after the last item is only seen when the list is scrolled to its end.
                val isAfterScrolledContent = LayoutAxis.of(node.direction.knownValue())?.endEdge == edge
                if (isAfterScrolledContent && node.scrollContentInsets.knownOrZero()?.effectiveDp(edge)?.knownValue() != 0f) return null
                return distances.sum()
            }
        }
    }

    /**
     * A design container and pairing that split the distances like the code.
     *
     * @property design Design container with the new gaps and children.
     * @property steps Pairing with the same design children.
     */
    class Result(val design: ContainerNode, val steps: List<ChildAlignmentStep>)
}
