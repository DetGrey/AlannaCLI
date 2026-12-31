package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.prepareCandidatePair
import alanna.diff.engine.folding.unwrapOrFoldFigmaWrapper
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.hasMatchingLabel
import alanna.diff.engine.scoring.matchKey
import alanna.diff.shared.drawsNothing
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isBackdropLayer
import java.util.IdentityHashMap

/** How many Compose wrappers may be opened inside each other when their children pair with design siblings. */
internal const val MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH: Int = 2

/**
 * Opens Compose wrappers whose children pair better with the design siblings than the wrapper itself, before
 * the siblings of a frame without Auto Layout are paired. For example, `Column { Header(); LazyColumn() }`
 * against the loose design siblings "Header" and "List" is replaced by its two children.
 *
 * @property figma Design siblings of the frame.
 * @property matchHints Design hints and Compose hints.
 * @property expandChoices Replaces the choices among Compose children (second parameter) with the branches
 *   that fit the given design siblings (first parameter).
 */
internal class UnorderedWrapperOpener(
    private val figma: List<LayoutNode>,
    private val matchHints: LayoutMatchHints,
    private val scorer: NodeSimilarityScorer,
    private val positionalPairing: PositionalColumnPairing,
    private val repeatLists: RepeatListPairing,
    private val expandChoices: (List<LayoutNode>, List<LayoutNode>) -> List<LayoutNode>
) {
    private val openedVerticalRuns = mutableListOf<List<LayoutNode>>()

    /** Children of each opened vertical container, which can also be paired by their place in the design. */
    val verticalRuns: List<List<LayoutNode>>
        get() = openedVerticalRuns

    /**
     * Finds the padded rows among [compose] whose children lie side by side as loose design layers. Such a row
     * keeps its padding as a row section. Each design layer belongs to at most one row section.
     *
     * @param compose Compose siblings with their choices replaced.
     * @return Each row with its section, in Compose order. The caller sets the section's compose index.
     */
    fun findRowSections(compose: List<LayoutNode>): List<Pair<ContainerNode, DesignSection>> {
        val rowMembers = IdentityHashMap<LayoutNode, Unit>()
        return compose.filterIsInstance<ContainerNode>().mapNotNull { row ->
            findRowSection(row, figma.filterNot { it in rowMembers })
                ?.also { (_, section) -> section.members.forEach { rowMembers[it] = Unit } }
        }
    }

    /**
     * Recursively promotes inner children of qualifying wrapper containers up to [MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH].
     * The promoted children of each opened vertical container are added to [verticalRuns] in source order.
     *
     * @param nodes Compose siblings.
     * @param depth Number of wrappers already opened around [nodes].
     * @param closedRows Rows that keep their padding as a row section and are not opened.
     * @return The siblings with opened wrappers replaced by their children, and whether any was opened.
     */
    fun unwrapMultiSectionWrappers(
        nodes: List<LayoutNode>,
        depth: Int,
        closedRows: IdentityHashMap<LayoutNode, Unit> = IdentityHashMap()
    ): Pair<List<LayoutNode>, Boolean> {
        if (depth >= MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH || figma.size < 2) {
            return nodes to false
        }
        var anyUnwrapped = false
        val result = mutableListOf<LayoutNode>()
        for (node in nodes) {
            if (node is ContainerNode && node !in closedRows &&
                shouldPreUnwrapMultiSectionWrapper(node, depth)
            ) {
                anyUnwrapped = true
                val (deeplyUnwrapped, _) = unwrapMultiSectionWrappers(visualChildrenOf(node), depth + 1)
                if (node.direction.knownValue() == LayoutDirection.VERTICAL) openedVerticalRuns.add(deeplyUnwrapped)
                result.addAll(deeplyUnwrapped)
            } else {
                result.add(node)
            }
        }
        return result to anyUnwrapped
    }

    /**
     * Returns `true` when [wrapper] should unwrap before greedy pairing because either its sole inner
     * container strictly outscores [wrapper] itself or its descendants match at least two distinct
     * Figma siblings. A wrapper with padding is only opened when the design siblings are all plain
     * layers, see [canOpenPaddedWrapperInFlatGroup].
     */
    private fun shouldPreUnwrapMultiSectionWrapper(
        wrapper: ContainerNode,
        depth: Int
    ): Boolean {
        if (!canOpenWrapper(wrapper, matchHints) && !canOpenPaddedWrapperInFlatGroup(wrapper, figma)) {
            return false
        }
        if (hasOneLayerOfSameSize(wrapper, figma, matchHints)) return false
        val wrapperName = wrapper.name?.matchKey()
        // Never unwrap a named domain component when a Figma sibling carries that same non-generic name.
        val hasDirectNonGenericLabelMatch = wrapperName != null &&
            wrapper.role != ContainerRole.LAYOUT &&
            figma.any { hasMatchingLabel(it.name, wrapper.name) }
        if (hasDirectNonGenericLabelMatch) return false

        val innerVisual = visualChildrenOf(wrapper)
        if (hasInnerContainerOutscoringWrapper(wrapper, wrapperName, innerVisual)) {
            return true
        }

        val matchedIndices = HashSet<Int>()
        collectInnerDistinctFigmaMatches(
            nodes = innerVisual,
            remainingDepth = MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH - depth,
            matchedIndices = matchedIndices
        )
        if (matchedIndices.size >= 2) return true
        return opensByPosition(wrapper, innerVisual)
    }

    /**
     * Returns `true` when [wrapper] is a vertical container whose children can take more than one
     * design sibling by their place in the design (see [PositionalColumnPairing]). The child that
     * matches a sibling best on evidence, e.g. a shared text, is the anchor, and at least one other
     * child must find a layer from it.
     *
     * @param wrapper Candidate Compose wrapper.
     * @param innerVisual Expanded visual children of [wrapper].
     */
    private fun opensByPosition(
        wrapper: ContainerNode,
        innerVisual: List<LayoutNode>
    ): Boolean {
        if (wrapper.direction.knownValue() != LayoutDirection.VERTICAL) return false
        var anchor: Pair<Int, Int>? = null
        var bestScore = 0
        for ((childIndex, child) in innerVisual.withIndex()) {
            if (child is RepeatNode || child is ChoiceNode) continue
            for ((figmaIndex, design) in figma.withIndex()) {
                val (effectiveFigma, effectiveCompose) = prepareCandidatePair(design, child, matchHints)
                val score = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
                if (score > bestScore) {
                    bestScore = score
                    anchor = childIndex to figmaIndex
                }
            }
        }
        val (childIndex, figmaIndex) = anchor ?: return false
        return positionalPairing.pair(innerVisual, figma, mapOf(childIndex to figmaIndex), { true }, matchHints).isNotEmpty()
    }

    /**
     * Returns `true` when [wrapper] is a generic container whose best match in [figma] belongs to one
     * of its inner container children (either as a single-child shell or a multi-child wrapper such as
     * `Column { Row(...); LazyVerticalStaggeredGrid(...) }` stealing `Top Navigation`'s match).
     *
     * @param wrapper Candidate Compose wrapper container.
     * @param wrapperName Lowercased trimmed name of [wrapper], or `null` if unnamed.
     * @param innerVisual Expanded visual child nodes inside [wrapper].
     * @return `true` if unwrapping exposes an inner container that strictly outscores [wrapper].
     */
    private fun hasInnerContainerOutscoringWrapper(
        wrapper: ContainerNode,
        wrapperName: String?,
        innerVisual: List<LayoutNode>
    ): Boolean {
        if (wrapperName != null && wrapper.role != ContainerRole.LAYOUT) return false
        val innerContainers = innerVisual.filterIsInstance<ContainerNode>()
        if (innerContainers.isEmpty()) return false

        // Single-child generic shell: unwrap when the sole inner container beats the wrapper on any Figma sibling.
        // A `Box` with a background layer behind one container, e.g.
        // `Box { Canvas(Modifier.matchParentSize()); Column { ... } }`, is such a shell too. The background
        // layer is kept as a sibling, so it can still pair with a design background.
        val singleInner = innerContainers.singleOrNull()
        val isShellAroundInner = innerVisual.size == 1 ||
            (wrapper.direction.knownValue() == LayoutDirection.STACK && innerVisual.filterNot(::isBackdropLayer) == listOf(singleInner))
        if (singleInner != null && isShellAroundInner) {
            return figma.any { figmaChild ->
                val innerScore = scorer.scoreForUnorderedMatch(figmaChild, singleInner)
                innerScore > 0 && innerScore > scorer.scoreForUnorderedMatch(figmaChild, wrapper)
            }
        }

        // Multi-child generic wrapper: unwrap when its top positive Figma candidate is strictly better matched by an inner container.
        var bestFigma: LayoutNode? = null
        var bestWrapperScore = 0
        for (figmaChild in figma) {
            val wrapperScore = scorer.scoreForUnorderedMatch(figmaChild, wrapper)
            if (wrapperScore > bestWrapperScore) {
                bestWrapperScore = wrapperScore
                bestFigma = figmaChild
            }
        }
        val targetFigma = bestFigma ?: return false
        return innerContainers.any { inner ->
            scorer.scoreForUnorderedMatch(targetFigma, inner) > bestWrapperScore
        }
    }

    /**
     * Collects distinct indices in [figma] matched by [nodes] up to [remainingDepth] wrapper hops.
     */
    private fun collectInnerDistinctFigmaMatches(
        nodes: List<LayoutNode>,
        remainingDepth: Int,
        matchedIndices: MutableSet<Int>
    ) {
        if (remainingDepth <= 0) return
        for (node in nodes) {
            val matched = figma.indices.filter { matchesDesignSibling(it, node) }
            matchedIndices.addAll(matched)
            // Descend only if this container did not directly claim a Figma section (e.g. nested LazyGrid).
            if (node is ContainerNode && matched.isEmpty() && remainingDepth > 1) {
                collectInnerDistinctFigmaMatches(visualChildrenOf(node), remainingDepth - 1, matchedIndices)
            }
        }
    }

    /** Returns `true` when the design sibling at [figmaIndex] fits [node], or holds the items of the loop [node]. */
    private fun matchesDesignSibling(figmaIndex: Int, node: LayoutNode): Boolean = when (node) {
        is ChoiceNode -> false
        is RepeatNode -> (figma[figmaIndex] as? ContainerNode)
            ?.let { repeatLists.scoreListFrame(node, it, figmaIndex, matchHints) } != null
        is ContainerNode -> {
            val (effectiveFigma, effectiveCompose) = prepareCandidatePair(figma[figmaIndex], node, matchHints)
            scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose) > 0
        }
        else -> scorer.scoreForUnorderedMatch(unwrapOrFoldFigmaWrapper(figma[figmaIndex], node, matchHints), node) > 0
    }

    /**
     * Returns `true` for a `Row` that only adds known padding, when every design sibling is a plain
     * layer such as a text, icon or line. A design group without Auto Layout often holds the layers of
     * a list row side by side, e.g. `Text, Line, Icon, Icon`, while Compose nests them as
     * `Column { Row(Modifier.padding(20.dp)) { Icon; Text; Icon }; Divider }`. No design container can
     * take the padded `Row` then. [findRowSection] first tries to group the layers into a row section
     * that keeps the padding. When that fails, the `Row` is opened and its children pair with the
     * layers, and its padding is not compared.
     * A padded vertical wrapper stays closed: [DesignSectionGrouping] can turn loose layers into a
     * vertical section for it and compare the padding with the layer positions.
     *
     * @param wrapper Compose container that would be opened.
     * @param layers Design siblings the wrapper's children are paired with.
     */
    private fun canOpenPaddedWrapperInFlatGroup(
        wrapper: ContainerNode,
        layers: List<LayoutNode>
    ): Boolean =
        wrapper.direction.knownValue() == LayoutDirection.HORIZONTAL &&
            wrapper.padding is IrValue.Known && layers.none { it is ContainerNode } &&
            canOpenWrapper(wrapper.copy(padding = IrValue.Absent), matchHints)

    /**
     * Groups the loose design layers that the children of a padded `Row` pair with into one row section,
     * so the row's padding can be compared. A design group without Auto Layout often holds the layers
     * of a list row side by side, e.g. `Text, Line, Icon, Icon`, while Compose nests them as
     * `Column { Row(Modifier.padding(20.dp)) { Icon; Text; Icon }; Divider }`. The section then holds
     * `Icon, Text, Icon` from left to right and pairs with the `Row`, while `Line` pairs with the divider.
     *
     * Each row child takes the best-scoring free layer. The section is only formed when at least two
     * children find a layer and every such layer has known bounds. Otherwise the `Row` is opened as
     * before, see [canOpenPaddedWrapperInFlatGroup].
     *
     * @param row Compose container that may become a row section.
     * @param layers Free design siblings, all plain layers.
     * @return The row and its section, whose compose index is set by the caller, or `null`.
     */
    private fun findRowSection(
        row: ContainerNode,
        layers: List<LayoutNode>
    ): Pair<ContainerNode, DesignSection>? {
        if (!canOpenPaddedWrapperInFlatGroup(row, layers)) return null
        val claimed = IdentityHashMap<LayoutNode, Unit>()
        for (child in expandChoices(layers, filterVisualComposeNodes(row.children))) {
            val best = layers.filterNot { it in claimed }
                .map { layer -> layer to scorer.scoreForUnorderedMatch(unwrapOrFoldFigmaWrapper(layer, child, matchHints), child) }
                .filter { (_, score) -> score > 0 }
                .maxByOrNull { (_, score) -> score }
                ?.first ?: continue
            claimed[best] = Unit
        }
        if (claimed.size < 2) return null
        // Layers in drawing order, placed from left to right.
        val placed = layers.filter { it in claimed }
            .map { layer -> layer to (matchHints.findDesignBounds(layer) ?: return null) }
            .sortedBy { (_, bounds) -> bounds.left }
        val members = placed.map { it.first }
        val section = looseLayerSection(
            layers = members,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown("A row of loose layers has no own spacing")
        )
        return row to DesignSection(section, members, composeIndex = -1, bounds = DesignBounds.enclosing(placed.map { it.second }))
    }

    /** Returns the drawn children of [container] with their choices replaced by the best branches. */
    private fun visualChildrenOf(container: ContainerNode): List<LayoutNode> =
        expandChoices(figma, filterVisualComposeNodes(container.children))
}

/** Keeps visual or positional owners in the tree even when their children resemble other regions. */
internal fun canOpenWrapper(wrapper: ContainerNode, hints: LayoutMatchHints): Boolean =
    hints.compose.navigationRegion(wrapper) == null && wrapper.style.drawsNothing &&
        wrapper.constraints.offset is IrValue.Absent && !wrapper.constraints.hasSelfAlignment &&
        wrapper.constraints.minimumInteractiveSizeDp is IrValue.Absent &&
        wrapper.padding !is IrValue.Unknown &&
        wrapper.padding.knownValue()?.let { it == PaddingValues() } != false
