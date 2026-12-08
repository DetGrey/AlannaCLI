package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.SpacerContribution
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.map

/**
 * Immutable Parr Pattern 15 Tree Rewriter that desugars declarative `Spacer` elements into
 * canonical container spacing and edge padding (FR-06, NFR-03, NFR-07).
 *
 * Implements desugaring (Landin, 1964; Parr, 2010):
 * 1. Boxes and flow containers preserve spacers as children.
 * 2. In linear containers ([LayoutDirection.VERTICAL] / [LayoutDirection.HORIZONTAL]):
 *    - Leading and trailing fixed-size spacers are converted into synthetic edge padding on the container
 *      (top/bottom for Column, start/end for Row), accumulating with existing padding and preserving
 *      their [SourceLocation]s in [ContainerNode.paddingLocations].
 *    - Intermediate fixed-size spacers between content nodes are converted into container [Spacing]
 *      ([Spacing.Uniform] or [Spacing.Variable]), removed from [ContainerNode.children], and their
 *      [SourceLocation]s preserved in [ContainerNode.spacingLocations].
 *    - Dynamic/flexible spacers (such as `Modifier.weight(...)`) remain in
 *      [ContainerNode.children] as flex elements.
 * 3. Recursively desugars child containers and choice branches immutably.
 *
 * @param onNodeReplaced Optional observer for nodes recreated by this pass.
 */
fun LayoutNode.desugarSpacers(onNodeReplaced: ((LayoutNode, LayoutNode) -> Unit)? = null): LayoutNode {
    val replacement = when (this) {
        is ContainerNode -> desugarContainer(onNodeReplaced)
        is TextNode -> this
        is LeafNode -> this
        is ChoiceNode -> copy(branches = branches.map { branch ->
            branch.copy(nodes = branch.nodes.map { it.desugarSpacers(onNodeReplaced) })
        })
        is RepeatNode -> copy(nodes = nodes.map { it.desugarSpacers(onNodeReplaced) })
    }
    if (replacement !== this) onNodeReplaced?.invoke(this, replacement)
    return replacement
}

/**
 * Turns fixed spacers into padding or gaps when the container layout permits it.
 * Keeps spacers that cannot be represented by those measurements.
 */
private fun ContainerNode.desugarContainer(onNodeReplaced: ((LayoutNode, LayoutNode) -> Unit)?): ContainerNode {
    // An empty, unpainted child such as `Box(Modifier.weight(1f)) {}` only takes up space, like a Spacer.
    val spacerChildren = children.map { it.asSpacerWhenInvisible(onNodeReplaced) }
    if (spacerChildren.indices.any { spacerChildren[it] !== children[it] }) {
        return copy(children = spacerChildren).desugarContainer(onNodeReplaced)
    }
    val dir = direction.knownValue()
    if (dir == null || dir == LayoutDirection.STACK || flow != null || children.isEmpty() ||
        spacing == IrValue.Absent || isLazyContainer || scrollContentInsets != IrValue.Absent) {
        return copy(children = children.map { it.desugarSpacers(onNodeReplaced) })
    }

    val canMoveEdges = spacing == IrValue.Known(Spacing.Uniform()) && padding is IrValue.Known

    // 1. Extract leading fixed spacers
    val leading = extractEdgeSpacers(children, dir)

    // If all children are fixed spacers
    if (leading.count == children.size) {
        return if (canMoveEdges) {
            val desugaredPadding = applyEdgePadding(
                currentPadding = padding,
                currentLocations = paddingLocations,
                leadingDp = leading.totalDp,
                leadingLocations = leading.locations,
                trailingDp = 0f,
                trailingLocations = emptyList(),
                direction = dir
            )
            copy(
                padding = desugaredPadding.values,
                paddingLocations = desugaredPadding.locations,
                children = emptyList()
            )
        } else {
            copy(children = children.map { it.desugarSpacers(onNodeReplaced) })
        }
    }

    // 2. Extract trailing fixed spacers and isolate middle nodes
    val remaining = children.subList(leading.count, children.size)
    val trailing = extractEdgeSpacers(remaining.asReversed(), dir, reverseLocations = true)
    val middleNodes = remaining.subList(0, remaining.size - trailing.count)

    // 3. Process intermediate spacers between content items (middleNodes is guaranteed free of edge spacers)
    val intermediate = foldIntermediateSpacers(middleNodes, dir, onNodeReplaced)

    // 4. Assemble final children and gaps depending on whether edge spacers can move to padding
    val finalChildren: List<LayoutNode>
    val allGaps: List<List<SpacerContribution>>
    if (canMoveEdges) {
        finalChildren = intermediate.children
        allGaps = intermediate.gaps
    } else {
        val leadingChildren = children.take(leading.count).map { it.desugarSpacers(onNodeReplaced) }
        val trailingChildren = children.takeLast(trailing.count).map { it.desugarSpacers(onNodeReplaced) }
        finalChildren = leadingChildren + intermediate.children + trailingChildren
        allGaps = List(leading.count) { emptyList<SpacerContribution>() } +
            intermediate.gaps +
            List(trailing.count) { emptyList() }
    }

    // 5. Update container spacing if any intermediate spacers were present
    val updatedSpacing = if (allGaps.any { it.isNotEmpty() }) {
        IrValue.Known(Spacing.WithSpacers(spacing, allGaps))
    } else {
        spacing
    }
    val updatedSpacingLocations = if (intermediate.spacerLocations.isNotEmpty()) {
        spacingLocations + intermediate.spacerLocations
    } else {
        spacingLocations
    }

    // 6. Update container edge padding from leading and trailing spacers (skipped when canMoveEdges is false or no spacers)
    val desugaredPadding = if (canMoveEdges && (leading.totalDp > 0f || trailing.totalDp > 0f)) {
        applyEdgePadding(
            currentPadding = padding,
            currentLocations = paddingLocations,
            leadingDp = leading.totalDp,
            leadingLocations = leading.locations,
            trailingDp = trailing.totalDp,
            trailingLocations = trailing.locations,
            direction = dir
        )
    } else {
        null
    }

    return copy(
        spacing = updatedSpacing,
        padding = desugaredPadding?.values ?: padding,
        children = finalChildren,
        spacingLocations = updatedSpacingLocations,
        paddingLocations = desugaredPadding?.locations ?: paddingLocations
    )
}

/**
 * Extracts fixed dimension in dp along the container's primary axis if [node] is a fixed-size spacer.
 * Returns `null` if [node] is not a spacer, is flexible (e.g. `Modifier.weight(...)`), or [direction] is [LayoutDirection.STACK].
 */
private fun extractFixedSpacerDp(node: LayoutNode, direction: LayoutDirection): Float? {
    if (node !is LeafNode || node.kind != LeafKind.SPACER) return null
    if (node.constraints.weight != IrValue.Absent) return null
    if (node.style != StyleProperties()) return null

    val constraint = when (direction) {
        LayoutDirection.VERTICAL -> node.constraints.vertical
        LayoutDirection.HORIZONTAL -> node.constraints.horizontal
        LayoutDirection.STACK -> return null
    }

    val fixed = constraint.knownValue() as? SizingRule.FIXED ?: return null
    return fixed.measure.knownValue()?.valueDp?.knownValue()
}

/**
 * Extracts consecutive fixed-size edge spacers from [nodes].
 *
 * @param nodes nodes to scan (e.g. `children` or a reversed sublist)
 * @param direction primary layout axis of the container
 * @param reverseLocations whether to reverse collected locations to maintain document order
 * @return accumulated edge spacer measurements and locations
 */
private fun extractEdgeSpacers(
    nodes: Iterable<LayoutNode>,
    direction: LayoutDirection,
    reverseLocations: Boolean = false
): EdgeSpacers {
    var totalDp = 0f
    val locations = mutableListOf<SourceLocation>()
    var count = 0
    for (node in nodes) {
        val dp = extractFixedSpacerDp(node, direction) ?: break
        totalDp += dp
        node.sourceLocation?.let { locations.add(it) }
        count++
    }
    val orderedLocations = if (reverseLocations) locations.reversed() else locations
    return EdgeSpacers(totalDp, orderedLocations, count)
}

/**
 * Result of folding intermediate fixed spacers into container gap contributions.
 */
private data class IntermediateSpacersResult(
    val children: List<LayoutNode>,
    val gaps: List<List<SpacerContribution>>,
    val spacerLocations: List<SourceLocation>
)

/**
 * Folds intermediate fixed spacers into gap contributions between content items.
 *
 * [nodes] is guaranteed to have content items at its boundaries, so every fixed spacer
 * encountered is strictly intermediate.
 *
 * @param nodes child nodes to process
 * @param direction primary layout axis of the container
 * @return intermediate desugaring result containing remaining children, gaps, and spacer locations
 */
private fun foldIntermediateSpacers(
    nodes: List<LayoutNode>,
    direction: LayoutDirection,
    onNodeReplaced: ((LayoutNode, LayoutNode) -> Unit)?
): IntermediateSpacersResult {
    val newChildren = mutableListOf<LayoutNode>()
    val gaps = mutableListOf<List<SpacerContribution>>()
    val spacerLocations = mutableListOf<SourceLocation>()
    var currentGap = mutableListOf<SpacerContribution>()

    for (node in nodes) {
        val spacerDp = extractFixedSpacerDp(node, direction)
        if (spacerDp != null) {
            currentGap.add(SpacerContribution(spacerDp, node.sourceLocation))
            node.sourceLocation?.let { spacerLocations.add(it) }
        } else {
            if (newChildren.isNotEmpty()) {
                gaps.add(currentGap)
                currentGap = mutableListOf()
            }
            newChildren.add(node.desugarSpacers(onNodeReplaced))
        }
    }

    return IntermediateSpacersResult(newChildren, gaps, spacerLocations)
}

private data class EdgeSpacers(
    val totalDp: Float,
    val locations: List<SourceLocation>,
    val count: Int
)

private data class DesugaredPadding(
    val values: IrValue<PaddingValues>,
    val locations: Map<PaddingEdge, List<SourceLocation>>
)

/**
 * Adds the dimensions of leading and trailing spacers to the existing padding on the layout axis.
 *
 * @param currentPadding base container padding
 * @param currentLocations existing padding source locations mapped by edge name
 * @param leadingDp accumulated leading spacer dimension in dp
 * @param leadingLocations leading spacer source locations in document order
 * @param trailingDp accumulated trailing spacer dimension in dp
 * @param trailingLocations trailing spacer source locations in document order
 * @param direction primary layout axis of the container
 * @return desugared padding values and updated source locations
 */
private fun applyEdgePadding(
    currentPadding: IrValue<PaddingValues>,
    currentLocations: Map<PaddingEdge, List<SourceLocation>>,
    leadingDp: Float,
    leadingLocations: List<SourceLocation>,
    trailingDp: Float,
    trailingLocations: List<SourceLocation>,
    direction: LayoutDirection
): DesugaredPadding {
    val newLocations = currentLocations.toMutableMap()

    val newPadding = when (direction) {
        LayoutDirection.VERTICAL -> {
            newLocations.appendLocations(PaddingEdge.TOP, leadingLocations)
            newLocations.appendLocations(PaddingEdge.BOTTOM, trailingLocations)
            currentPadding.map { it + PaddingValues(topDp = leadingDp, bottomDp = trailingDp) }
        }
        LayoutDirection.HORIZONTAL -> {
            newLocations.appendLocations(PaddingEdge.START, leadingLocations)
            newLocations.appendLocations(PaddingEdge.END, trailingLocations)
            currentPadding.map { it + PaddingValues(startDp = leadingDp, endDp = trailingDp) }
        }
        LayoutDirection.STACK -> currentPadding
    }

    return DesugaredPadding(newPadding, newLocations)
}

private fun MutableMap<PaddingEdge, List<SourceLocation>>.appendLocations(
    edge: PaddingEdge,
    locations: List<SourceLocation>
) {
    if (locations.isNotEmpty()) {
        this[edge] = (this[edge] ?: emptyList()) + locations
    }
}

/**
 * Replaces an empty container that draws nothing with a [LeafKind.SPACER] leaf.
 * A container qualifies when it has no children, no background, border, corner or elevation,
 * no padding, and is not scrollable, lazy or an overlay. Its size constraints, including a
 * weight, and its source location move to the spacer.
 * A container whose only content was removed by a known condition, e.g. `if (label != null)`
 * with `label = null`, therefore takes part in layout as the space it occupies.
 *
 * @param onNodeReplaced Optional observer notified when the container is replaced.
 * @return The spacer leaf, or this node unchanged.
 */
private fun LayoutNode.asSpacerWhenInvisible(onNodeReplaced: ((LayoutNode, LayoutNode) -> Unit)?): LayoutNode {
    val container = this as? ContainerNode ?: return this
    if (container.children.isNotEmpty() || container.style != StyleProperties() ||
        container.isScrollable || container.isLazyContainer || container.isOverlay
    ) return this
    val padding = container.padding
    val hasNoPadding = padding is IrValue.Absent || (padding is IrValue.Known && padding.value.isZero)
    if (!hasNoPadding) return this
    val spacer = LeafNode(
        kind = LeafKind.SPACER,
        id = container.id,
        name = "Spacer",
        sourceLocation = container.sourceLocation,
        constraints = container.constraints,
        isOptional = container.isOptional
    )
    onNodeReplaced?.invoke(this, spacer)
    return spacer
}
