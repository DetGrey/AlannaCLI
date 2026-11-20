package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode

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
 */
fun LayoutNode.desugarSpacers(): LayoutNode = when (this) {
    is ContainerNode -> desugarContainer()
    is TextNode -> this
    is LeafNode -> this
    is ChoiceNode -> copy(branches = branches.map { branch ->
        branch.copy(nodes = branch.nodes.map { it.desugarSpacers() })
    })
}

/**
 * Turns fixed spacers into padding or gaps when the container layout permits it.
 * Keeps spacers that cannot be represented by those measurements.
 */
private fun ContainerNode.desugarContainer(): ContainerNode {
    if (direction == LayoutDirection.STACK || flow != null || children.isEmpty()) {
        return copy(children = children.map { it.desugarSpacers() })
    }

    // 1. Identify leading fixed spacers (at the start of children)
    val leading = extractEdgeSpacers(children, direction)

    // If all children are fixed spacers, accumulate all of them into leading edge padding
    if (leading.count == children.size) {
        val desugaredPadding = applyEdgePadding(
            currentPadding = padding,
            currentLocations = paddingLocations,
            leadingDp = leading.totalDp,
            leadingLocations = leading.locations,
            trailingDp = 0f,
            trailingLocations = emptyList(),
            direction = direction
        )
        return copy(
            padding = desugaredPadding.values,
            paddingLocations = desugaredPadding.locations,
            children = emptyList()
        )
    }

    // 2. Identify trailing fixed spacers (at the end of children)
    val remainingAfterLeading = children.drop(leading.count)
    val trailing = extractEdgeSpacers(remainingAfterLeading.reversed(), direction)
    val middleNodes = remainingAfterLeading.dropLast(trailing.count)

    // 3. Process intermediate spacers between content items using structured SpacerGap tracking
    val newChildren = mutableListOf<LayoutNode>()
    val gaps = mutableListOf<SpacerGap>()
    var currentGap = SpacerGap()

    for (node in middleNodes) {
        val spacerDp = extractFixedSpacerDp(node, direction)
        if (spacerDp != null) {
            currentGap.totalDp += spacerDp
            currentGap.hasSpacers = true
            node.sourceLocation?.let { currentGap.locations.add(it) }
        } else {
            // When encountering a content node after an existing child, record the completed gap
            if (newChildren.isNotEmpty()) {
                gaps.add(currentGap)
                currentGap = SpacerGap()
            }
            newChildren.add(node.desugarSpacers())
        }
    }

    // 4. Update container spacing if any intermediate spacers were present
    val hadIntermediateSpacers = gaps.any { it.hasSpacers }
    val updatedSpacing = if (hadIntermediateSpacers && gaps.isNotEmpty()) {
        calculateUpdatedSpacing(currentSpacing = spacing, gapDistances = gaps.map { it.totalDp })
    } else {
        spacing
    }

    val updatedSpacingLocations = spacingLocations + gaps.flatMap { it.locations }

    // 5. Update container edge padding from leading and trailing spacers
    val desugaredPadding = applyEdgePadding(
        currentPadding = padding,
        currentLocations = paddingLocations,
        leadingDp = leading.totalDp,
        leadingLocations = leading.locations,
        trailingDp = trailing.totalDp,
        trailingLocations = trailing.locations.reversed(), // Restore top-to-bottom document order
        direction = direction
    )

    return copy(
        spacing = updatedSpacing,
        padding = desugaredPadding.values,
        children = newChildren,
        spacingLocations = updatedSpacingLocations,
        paddingLocations = desugaredPadding.locations
    )
}

/**
 * Extracts fixed dimension in dp along the container's primary axis if [node] is a fixed-size spacer.
 * Returns `null` if [node] is not a spacer, is flexible (e.g. `Modifier.weight(...)`), or [direction] is [LayoutDirection.STACK].
 */
private fun extractFixedSpacerDp(node: LayoutNode, direction: LayoutDirection): Float? {
    if (node !is LeafNode || node.kind != LeafKind.SPACER) return null
    if (node.constraints.weight != IrValue.Absent) return null

    val constraint = when (direction) {
        LayoutDirection.VERTICAL -> node.constraints.vertical
        LayoutDirection.HORIZONTAL -> node.constraints.horizontal
        LayoutDirection.STACK -> return null
    }

    return when (constraint) {
        is SizingRule.FIXED -> constraint.valueDp
        is SizingRule.TokenFixed -> constraint.valueDp
        is SizingRule.FILL, SizingRule.HUG -> null
    }
}

/**
 * Extracts consecutive fixed-size edge spacers from the beginning of [nodes].
 */
private fun extractEdgeSpacers(nodes: List<LayoutNode>, direction: LayoutDirection): EdgeSpacers {
    var totalDp = 0f
    val locations = mutableListOf<SourceLocation>()
    var count = 0
    for (node in nodes) {
        val dp = extractFixedSpacerDp(node, direction) ?: break
        totalDp += dp
        node.sourceLocation?.let { locations.add(it) }
        count++
    }
    return EdgeSpacers(totalDp, locations, count)
}

private data class EdgeSpacers(
    val totalDp: Float,
    val locations: List<SourceLocation>,
    val count: Int
)

private data class SpacerGap(
    var totalDp: Float = 0f,
    val locations: MutableList<SourceLocation> = mutableListOf(),
    var hasSpacers: Boolean = false
)

private data class DesugaredPadding(
    val values: PaddingValues,
    val locations: Map<String, List<SourceLocation>>
)

/**
 * Adds the dimensions of leading and trailing spacers to the existing padding on the layout axis.
 */
private fun applyEdgePadding(
    currentPadding: PaddingValues,
    currentLocations: Map<String, List<SourceLocation>>,
    leadingDp: Float,
    leadingLocations: List<SourceLocation>,
    trailingDp: Float,
    trailingLocations: List<SourceLocation>,
    direction: LayoutDirection
): DesugaredPadding {
    val newLocations = currentLocations.toMutableMap()

    val newPadding = when (direction) {
        LayoutDirection.VERTICAL -> {
            newLocations.appendLocations("top", leadingLocations)
            newLocations.appendLocations("bottom", trailingLocations)
            currentPadding.copy(
                topDp = currentPadding.topDp + leadingDp,
                bottomDp = currentPadding.bottomDp + trailingDp
            )
        }
        LayoutDirection.HORIZONTAL -> {
            newLocations.appendLocations("start", leadingLocations)
            newLocations.appendLocations("end", trailingLocations)
            currentPadding.copy(
                startDp = currentPadding.startDp + leadingDp,
                endDp = currentPadding.endDp + trailingDp
            )
        }
        LayoutDirection.STACK -> currentPadding
    }

    return DesugaredPadding(newPadding, newLocations)
}

private fun MutableMap<String, List<SourceLocation>>.appendLocations(
    edge: String,
    locations: List<SourceLocation>
) {
    if (locations.isNotEmpty()) {
        this[edge] = (this[edge] ?: emptyList()) + locations
    }
}

/**
 * Combines the gaps from removed spacers with the container's existing spacing.
 */
private fun calculateUpdatedSpacing(
    currentSpacing: Spacing,
    gapDistances: List<Float>
): Spacing {
    if (gapDistances.isEmpty()) return currentSpacing

    val effectiveGaps = gapDistances.mapIndexed { index, spacerContribution ->
        val baseDp = when (currentSpacing) {
            is Spacing.Uniform -> currentSpacing.valueDp
            is Spacing.Variable -> currentSpacing.valuesDp.getOrElse(index) { currentSpacing.defaultDp }
            is Spacing.Token -> currentSpacing.defaultDp
        }
        baseDp + spacerContribution
    }

    val firstGap = effectiveGaps.firstOrNull() ?: 0f
    val allEqual = effectiveGaps.all { it == firstGap }

    return if (allEqual) {
        Spacing.Uniform(firstGap)
    } else {
        Spacing.Variable(effectiveGaps)
    }
}
