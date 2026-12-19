package alanna.diff.engine

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.UnorderedChildAligner.Companion.MAX_UNORDERED_CHOICE_EXPANSIONS
import alanna.diff.engine.UnorderedChildAligner.Companion.MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Deterministic z-order sibling aligner for non-AutoLayout Figma frames (`direction` is `Unknown`)
 * (NFR-06, NFR-07).
 *
 * Executes four top-down steps:
 * - **Step A:** Expand [ChoiceNode]s and unwrap multi-section or better-matching Compose wrappers,
 * then group loose design layers into sections with [DesignSectionGrouping].
 * - **Step B:** Greedily pair concrete siblings by descending score, then pair leftover containers
 * that are built alike, then pair by place in the design, and last match [RepeatNode]s.
 * - **Step C:** Fallback-unwrap leftover single-section Compose wrappers against unmatched Figma siblings.
 * - **Step D:** Collect all steps deterministically in Compose order, followed by unmatched Figma nodes.
 */
internal class UnorderedChildAligner(
    private val choiceSelector: ChoiceBranchSelector,
    private val repeatMatcher: RepeatNodeMatcher,
    private val scorer: NodeSimilarityScorer
) {
    private val positionalPairing = PositionalColumnPairing(scorer)
    private val structuralPairing = StructuralContainerPairing(scorer)

    /**
     * Aligns [figmaChildren] against [visualCompose] deterministically across z-order layer ordering
     * and records whether any Compose wrapper containers were unwrapped.
     *
     * @param figmaChildren Ordered visible children from a Figma frame lacking Auto Layout.
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves already removed.
     * @param composeDirection Direction of the Compose parent. The children of a vertical parent can
     *   also be paired by their place in the design.
     * @return [ChildAlignmentResult] containing ordered alignment steps and wrapper-unwrapping metadata.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        isTopAppBarParent: Boolean = false,
        composeDirection: IrValue<LayoutDirection> = IrValue.Absent
    ): ChildAlignmentResult {
        val layers = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()

        // Step A: Expand ChoiceNodes and pre-unwrap qualifying Compose wrappers (up to depth 2).
        val expandedCompose = expandUnorderedChoices(layers, visualCompose)
        // A padded `Row` whose children sit side by side as loose layers keeps its padding as a row section.
        // Each design layer belongs to at most one row section.
        val rowSections = mutableListOf<Pair<ContainerNode, DesignSection>>()
        val closedRows = IdentityHashMap<LayoutNode, Unit>()
        val rowMembers = IdentityHashMap<LayoutNode, Unit>()
        for (node in expandedCompose) {
            val row = node as? ContainerNode ?: continue
            val found = findRowSection(row, layers.filterNot { it in rowMembers }, matchHints) ?: continue
            rowSections += found
            closedRows[row] = Unit
            found.second.members.forEach { rowMembers[it] = Unit }
        }
        // Children of each opened vertical container, which can also be paired by their place in the design.
        val verticalRuns = mutableListOf<List<LayoutNode>>()
        val (resolvedCompose, preUnwrapped) =
            unwrapMultiSectionWrappers(expandedCompose, layers, depth = 0, matchHints, closedRows, verticalRuns)
        var didUnwrap = preUnwrapped
        // The parent's own children, with opened columns replaced by their children. The children of an
        // opened row lie side by side and have no order from top to bottom, so they are left out.
        val topToBottom = IdentityHashMap<LayoutNode, Unit>()
        (expandedCompose + verticalRuns.flatten()).forEach { topToBottom[it] = Unit }
        val parentRun = if (composeDirection.knownValue() != LayoutDirection.VERTICAL) emptyList()
            else resolvedCompose.filter { it in topToBottom }
        val rowIndices = rowSections.map { (row, _) -> resolvedCompose.indexOfFirst { it === row } }
        check(rowIndices.none { it < 0 }) { "A closed row must stay among the Compose siblings" }

        // Step A2: Group loose design layers into one section per Compose container that spans them,
        // e.g. a picture, heading and body text placed separately in the screen frame for one `Column`.
        val sections = DesignSectionGrouping.group(layers.filterNot { it in rowMembers }, resolvedCompose, matchHints)
            .filterNot { it.composeIndex in rowIndices } +
            rowSections.mapIndexed { index, (_, section) -> section.copy(composeIndex = rowIndices[index]) }
        val groupedLayers = IdentityHashMap<LayoutNode, Unit>()
        sections.forEach { section -> section.members.forEach { groupedLayers[it] = Unit } }
        val figma = layers.filterNot { it in groupedLayers } + sections.map { it.section }

        val matchedFigma = BooleanArray(figma.size)
        val matchedStepsByComposeIndex = arrayOfNulls<ChildAlignmentStep>(resolvedCompose.size)
        sections.forEachIndexed { offset, section ->
            matchedFigma[figma.size - sections.size + offset] = true
            matchedStepsByComposeIndex[section.composeIndex] =
                ChildAlignmentStep.MatchedPair(section.section, resolvedCompose[section.composeIndex], section.bounds)
        }
        if (sections.isNotEmpty()) didUnwrap = true

        // Step B: Pair concrete siblings greedily by score, then pair RepeatNodes.
        pairConcreteAndRepeatNodes(
            figma = figma,
            compose = resolvedCompose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent,
            verticalRuns = verticalRuns,
            parentRun = parentRun,
            pairsByStructure = true
        )

        // Step C: Fallback-unwrap still-unmatched wrappers if any inner child matches leftover Figma siblings.
        val unwrappedStepsByComposeIndex = unwrapRemainingSingleWrappers(
            resolvedCompose = resolvedCompose,
            figma = figma,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent
        )
        if (unwrappedStepsByComposeIndex.any { it != null }) {
            didUnwrap = true
        }

        // Step D: Emit final steps deterministically in Compose order, followed by unmatched Figma siblings.
        val steps = collectOrderedResultSteps(
            resolvedCompose = resolvedCompose,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            unwrappedStepsByComposeIndex = unwrappedStepsByComposeIndex,
            figma = figma,
            matchedFigma = matchedFigma
        )
        return ChildAlignmentResult(steps = steps, unwrappedComposeWrappers = didUnwrap)
    }

    // region Step A — ChoiceNode expansion and multi-section wrapper pre-unwrapping

    /**
     * Expands [ChoiceNode]s in [visualCompose] up to [MAX_UNORDERED_CHOICE_EXPANSIONS] using
     * position-independent sibling matching so non-AutoLayout frames do not lock choices to `figma[0]`,
     * filtering out non-visual `Spacer` leaves produced inside selected branches.
     *
     * @param figma Visible direct children of the Figma container.
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves removed.
     * @return Expanded Compose siblings with container-level [ChoiceNode]s resolved.
     */
    private fun expandUnorderedChoices(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<LayoutNode> {
        val expanded = mutableListOf<LayoutNode>()
        val queue = ArrayDeque(visualCompose)
        var expansions = 0
        while (queue.isNotEmpty()) {
            val head = queue.removeFirst()
            if (head is ChoiceNode && expansions < MAX_UNORDERED_CHOICE_EXPANSIONS) {
                expansions++
                val branch = choiceSelector.selectInUnorderedOrOverlayContainer(head, figma)
                val branchNodes = filterVisualComposeNodes(branch.nodes)
                // Push reversed so selected branch nodes keep source order and nested choices expand first.
                for (i in branchNodes.indices.reversed()) {
                    queue.addFirst(branchNodes[i])
                }
            } else {
                expanded.add(head)
            }
        }
        return expanded
    }

    /**
     * Recursively promotes inner children of qualifying wrapper containers up to [MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH].
     * The promoted children of each opened vertical container are added to [verticalRuns] in source order.
     */
    private fun unwrapMultiSectionWrappers(
        nodes: List<LayoutNode>,
        figma: List<LayoutNode>,
        depth: Int,
        matchHints: LayoutMatchHints,
        closedRows: IdentityHashMap<LayoutNode, Unit> = IdentityHashMap(),
        verticalRuns: MutableList<List<LayoutNode>>? = null
    ): Pair<List<LayoutNode>, Boolean> {
        if (depth >= MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH || figma.size < 2) {
            return nodes to false
        }
        var anyUnwrapped = false
        val result = mutableListOf<LayoutNode>()
        for (node in nodes) {
            if (node is ContainerNode && node !in closedRows &&
                shouldPreUnwrapMultiSectionWrapper(node, figma, depth, matchHints)
            ) {
                anyUnwrapped = true
                val innerVisual = expandUnorderedChoices(figma, filterVisualComposeNodes(node.children))
                val (deeplyUnwrapped, _) =
                    unwrapMultiSectionWrappers(innerVisual, figma, depth + 1, matchHints, verticalRuns = verticalRuns)
                if (node.direction.knownValue() == LayoutDirection.VERTICAL) verticalRuns?.add(deeplyUnwrapped)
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
        figma: List<LayoutNode>,
        depth: Int,
        matchHints: LayoutMatchHints
    ): Boolean {
        if (!canOpenWrapper(wrapper, matchHints) && !canOpenPaddedWrapperInFlatGroup(wrapper, figma, matchHints)) {
            return false
        }
        val wrapperName = wrapper.name?.trim()?.lowercase(Locale.ROOT)
        // Never unwrap a named domain component when a Figma sibling carries that same non-generic name.
        val hasDirectNonGenericLabelMatch = wrapperName != null &&
            wrapper.role != ContainerRole.LAYOUT &&
            figma.any { scorer.hasMatchingLabel(it.name, wrapper.name) }
        if (hasDirectNonGenericLabelMatch) return false

        val innerVisual = expandUnorderedChoices(figma, filterVisualComposeNodes(wrapper.children))
        if (hasInnerContainerOutscoringWrapper(wrapper, wrapperName, innerVisual, figma)) {
            return true
        }

        val matchedIndices = HashSet<Int>()
        collectInnerDistinctFigmaMatches(
            nodes = innerVisual,
            figma = figma,
            remainingDepth = MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH - depth,
            matchedIndices = matchedIndices,
            matchHints = matchHints
        )
        if (matchedIndices.size >= 2) return true
        return opensByPosition(wrapper, innerVisual, figma, matchHints)
    }

    /**
     * Returns `true` when [wrapper] is a vertical container whose children can take more than one
     * design sibling by their place in the design (see [PositionalColumnPairing]). The child that
     * matches a sibling best on evidence, e.g. a shared text, is the anchor, and at least one other
     * child must find a layer from it.
     *
     * @param wrapper Candidate Compose wrapper.
     * @param innerVisual Expanded visual children of [wrapper].
     * @param figma Design siblings.
     * @param matchHints Hints holding the design bounds.
     */
    private fun opensByPosition(
        wrapper: ContainerNode,
        innerVisual: List<LayoutNode>,
        figma: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): Boolean {
        if (wrapper.direction.knownValue() != LayoutDirection.VERTICAL) return false
        var anchor: Pair<Int, Int>? = null
        var bestScore = 0
        for ((childIndex, child) in innerVisual.withIndex()) {
            if (child is RepeatNode || child is ChoiceNode) continue
            for ((figmaIndex, design) in figma.withIndex()) {
                val effectiveCompose = foldSingleChildComposeContainer(child, design, matchHints)
                val effectiveFigma = unwrapOrFoldFigmaWrapper(design, effectiveCompose, matchHints)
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
     * @param figma Visible children of the enclosing non-AutoLayout Figma parent.
     * @return `true` if unwrapping exposes an inner container that strictly outscores [wrapper].
     */
    private fun hasInnerContainerOutscoringWrapper(
        wrapper: ContainerNode,
        wrapperName: String?,
        innerVisual: List<LayoutNode>,
        figma: List<LayoutNode>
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
        figma: List<LayoutNode>,
        remainingDepth: Int,
        matchedIndices: MutableSet<Int>,
        matchHints: LayoutMatchHints
    ) {
        if (remainingDepth <= 0) return
        for (node in nodes) {
            when (node) {
                is RepeatNode -> {
                    for (figmaIndex in figma.indices) {
                        val figmaContainer = figma[figmaIndex] as? ContainerNode ?: continue
                        if (scoreWrappedRepeatCandidate(node, figmaContainer, figmaIndex, matchHints) != null) {
                            matchedIndices.add(figmaIndex)
                        }
                    }
                }
                is ContainerNode -> {
                    var matchedDirectly = false
                    for (figmaIndex in figma.indices) {
                        val effectiveCompose = foldSingleChildComposeContainer(node, figma[figmaIndex], matchHints)
                        val effectiveFigma = unwrapOrFoldFigmaWrapper(figma[figmaIndex], effectiveCompose, matchHints)
                        if (scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose) > 0) {
                            matchedIndices.add(figmaIndex)
                            matchedDirectly = true
                        }
                    }
                    // Descend only if this container did not directly claim a Figma section (e.g. nested LazyGrid).
                    if (!matchedDirectly && remainingDepth > 1) {
                        collectInnerDistinctFigmaMatches(
                            nodes = expandUnorderedChoices(figma, filterVisualComposeNodes(node.children)),
                            figma = figma,
                            remainingDepth = remainingDepth - 1,
                            matchedIndices = matchedIndices,
                            matchHints = matchHints
                        )
                    }
                }
                is ChoiceNode -> Unit
                else -> {
                    for (figmaIndex in figma.indices) {
                        val effectiveFigma = unwrapOrFoldFigmaWrapper(figma[figmaIndex], node, matchHints)
                        if (scorer.scoreForUnorderedMatch(effectiveFigma, node) > 0) {
                            matchedIndices.add(figmaIndex)
                        }
                    }
                }
            }
        }
    }

    // endregion

    // region Step B — Greedy 1:1 pairing and RepeatNode matching

    /**
     * Pairs concrete Compose siblings greedily first, then matches any remaining [RepeatNode]s,
     * returning the total number of matched Compose slots.
     *
     * @param verticalRuns Children of each opened vertical container, which can pair by their place in the design.
     * @param parentRun Children of a vertical parent. Only its texts and leaves pair by their place.
     * @param pairsByStructure Whether leftover containers may pair on how they are built. This is off
     *   for the children of a wrapper that is only opened when one of them has evidence for a match.
     */
    private fun pairConcreteAndRepeatNodes(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean,
        verticalRuns: List<List<LayoutNode>> = emptyList(),
        parentRun: List<LayoutNode> = emptyList(),
        pairsByStructure: Boolean = false
    ): Int {
        val figmaIndexByCompose = IntArray(compose.size) { NO_MATCH }
        val concreteMatches = pairConcreteNodes(
            figma = figma,
            compose = compose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent,
            figmaIndexByCompose = figmaIndexByCompose
        )
        val structuralMatches = if (!pairsByStructure) 0 else pairContainersByStructure(
            figma = figma,
            compose = compose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            figmaIndexByCompose = figmaIndexByCompose,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent
        )
        val pairByPosition = { runs: List<List<LayoutNode>>, textsAndLeavesOnly: Boolean ->
            pairRunsByPosition(
                runs = runs,
                textsAndLeavesOnly = textsAndLeavesOnly,
                figma = figma,
                compose = compose,
                matchedFigma = matchedFigma,
                matchedStepsByComposeIndex = matchedStepsByComposeIndex,
                figmaIndexByCompose = figmaIndexByCompose,
                matchHints = matchHints,
                isTopAppBarParent = isTopAppBarParent
            )
        }
        val positionalMatches = pairByPosition(verticalRuns, false) + pairByPosition(listOf(parentRun), true)
        val repeatMatches = pairRepeatNodes(figma, compose, matchedFigma, matchedStepsByComposeIndex, matchHints)
        return concreteMatches + structuralMatches + positionalMatches + repeatMatches
    }

    /**
     * Pairs the still unmatched containers on both sides that can only belong together by how they
     * are built, e.g. a `Row` of four custom icons and the design layer "Icons" with four icon
     * frames (see [StructuralContainerPairing]). Navigation bars are left out, because they are
     * matched by their role, and so are optional containers, which the design may not show.
     *
     * @return The number of new pairs.
     */
    private fun pairContainersByStructure(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        figmaIndexByCompose: IntArray,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Int {
        val freeCompose = compose.indices.filter { index ->
            val node = compose[index]
            matchedStepsByComposeIndex[index] == null && node is ContainerNode && !node.isOptional &&
                matchHints.compose.navigationRegion(node) == null
        }
        val freeFigma = figma.indices.filter { index ->
            !matchedFigma[index] && figma[index] is ContainerNode && NavigationRegion.fromLabel(figma[index].name) == null
        }
        fun foldCompose(composeIndex: Int, figmaIndex: Int): ContainerNode? = foldSingleChildComposeContainer(
            compose = compose[composeIndex],
            figma = figma[figmaIndex],
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        ) as? ContainerNode
        val candidates = freeCompose.flatMap { composeIndex ->
            freeFigma.mapNotNull { figmaIndex ->
                // The design's background shape is already left out, so a background picture is too.
                val effectiveCompose = foldCompose(composeIndex, figmaIndex)
                    ?.let { DrawnBackdrop.withoutPicture(figma[figmaIndex], it, matchHints) }
                    ?: return@mapNotNull null
                val effectiveFigma = unwrapOrFoldFigmaWrapper(figma[figmaIndex], effectiveCompose, matchHints)
                    as? ContainerNode ?: return@mapNotNull null
                StructuralContainerPairing.Candidate(composeIndex, figmaIndex, effectiveCompose, effectiveFigma)
            }
        }
        val pairs = structuralPairing.pair(candidates)
        for (pair in pairs) {
            matchedFigma[pair.figmaIndex] = true
            figmaIndexByCompose[pair.composeIndex] = pair.figmaIndex
            // The pair keeps the background picture, so the visitor can tell that the surface is drawn.
            val pairedCompose = foldCompose(pair.composeIndex, pair.figmaIndex) ?: pair.compose
            matchedStepsByComposeIndex[pair.composeIndex] = ChildAlignmentStep.MatchedPair(pair.figma, pairedCompose)
        }
        return pairs.size
    }

    /**
     * Pairs the still unmatched children of each opened vertical container with free design siblings
     * by their place in the design, using the children already paired on evidence as anchors.
     * For example, a lazy grid whose promotion card matched "Top Card" pairs its category row with
     * "Categories" just below it (see [PositionalColumnPairing]).
     *
     * @param textsAndLeavesOnly Whether containers and loops are left out, so only texts and leaves next
     *   to a paired child find a layer, e.g. `Text(uiState.title)` above a known heading.
     * @return The number of new pairs.
     */
    private fun pairRunsByPosition(
        runs: List<List<LayoutNode>>,
        textsAndLeavesOnly: Boolean,
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        figmaIndexByCompose: IntArray,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Int {
        var matchedCount = 0
        for (run in runs) {
            val composeIndices = run.map { node -> compose.indexOfFirst { it === node } }
            if (composeIndices.any { it < 0 }) continue
            val anchors = composeIndices.withIndex()
                .filter { (_, composeIndex) -> figmaIndexByCompose[composeIndex] != NO_MATCH }
                .associate { (runIndex, composeIndex) -> runIndex to figmaIndexByCompose[composeIndex] }
            val pairs = positionalPairing.pair(run, figma, anchors, { !matchedFigma[it] }, matchHints, textsAndLeavesOnly)
            for ((runIndex, figmaIndex) in pairs) {
                val composeIndex = composeIndices[runIndex]
                if (matchedStepsByComposeIndex[composeIndex] != null || matchedFigma[figmaIndex]) continue
                val node = compose[composeIndex]
                // A loop is compared item by item with the children of its design frame.
                val effectiveCompose = if (node is RepeatNode) node else foldSingleChildComposeContainer(
                    compose = node,
                    figma = figma[figmaIndex],
                    matchHints = matchHints,
                    isTopAppBarSlot = isTopAppBarParent
                )
                val targetFigma = if (node is RepeatNode) listFrameOf(figma[figmaIndex])
                    else unwrapOrFoldFigmaWrapper(figma[figmaIndex], effectiveCompose, matchHints)
                matchedFigma[figmaIndex] = true
                figmaIndexByCompose[composeIndex] = figmaIndex
                matchedStepsByComposeIndex[composeIndex] = ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose)
                matchedCount++
            }
        }
        return matchedCount
    }

    /**
     * Returns the frame that holds the repeated items of a design list. A list is often wrapped in
     * groups with one child each, e.g. "Items" holding only "Group 23" with the six product cards.
     * The loop is then compared with the cards in "Group 23".
     */
    private fun listFrameOf(design: LayoutNode): LayoutNode {
        var current = design
        repeat(MAX_LIST_WRAPPER_DEPTH) {
            val inner = (current as? ContainerNode)?.children?.singleOrNull() as? ContainerNode ?: return current
            current = inner
        }
        return current
    }

    /**
     * Pairs concrete Compose siblings greedily against unmatched [figma] nodes in descending candidate score order.
     */
    private fun pairConcreteNodes(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean,
        figmaIndexByCompose: IntArray? = null
    ): Int {
        var matchedCount = 0
        val candidates = collectUnorderedCandidates(figma, compose, matchedFigma, matchHints, isTopAppBarParent)
        for (candidate in candidates) {
            if (matchedFigma[candidate.figmaIndex] || matchedStepsByComposeIndex[candidate.composeIndex] != null) {
                continue
            }
            matchedFigma[candidate.figmaIndex] = true
            val rawFigma = figma[candidate.figmaIndex]
            val effectiveCompose = foldSingleChildComposeContainer(
                compose = compose[candidate.composeIndex],
                figma = rawFigma,
                matchHints = matchHints,
                isTopAppBarSlot = isTopAppBarParent
            )
            val targetFigma = unwrapOrFoldFigmaWrapper(rawFigma, effectiveCompose, matchHints)
            matchedStepsByComposeIndex[candidate.composeIndex] =
                ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose)
            figmaIndexByCompose?.set(candidate.composeIndex, candidate.figmaIndex)
            matchedCount++
        }
        return matchedCount
    }

    /**
     * Collects positive-scoring `(figmaIndex, composeIndex)` candidate pairs sorted deterministically
     * by highest score, then earliest Compose index, then earliest Figma index (NFR-06).
     */
    private fun collectUnorderedCandidates(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<UnorderedPairCandidate> {
        val candidates = mutableListOf<UnorderedPairCandidate>()
        for (composeIndex in compose.indices) {
            val composeNode = compose[composeIndex]
            if (composeNode is RepeatNode || composeNode is ChoiceNode) continue
            for (figmaIndex in figma.indices) {
                if (matchedFigma[figmaIndex]) continue
                val effectiveCompose = foldSingleChildComposeContainer(
                    compose = composeNode,
                    figma = figma[figmaIndex],
                    matchHints = matchHints,
                    isTopAppBarSlot = isTopAppBarParent
                )
                val effectiveFigma = unwrapOrFoldFigmaWrapper(figma[figmaIndex], effectiveCompose, matchHints)
                val designRegion = NavigationRegion.fromLabel(figma[figmaIndex].name)
                val sourceRegion = matchHints.compose.navigationRegion(composeNode) ?: NavigationRegion.fromLabel(composeNode.name)
                if (designRegion != null && sourceRegion != null && designRegion != sourceRegion) continue
                if (matchHints.compose.navigationRegion(composeNode) != null && designRegion == null &&
                    !scorer.hasMatchingLabel(effectiveFigma.name, effectiveCompose.name)
                ) continue
                val score = if (designRegion != null && designRegion == sourceRegion) {
                    scorer.scoreNodePair(effectiveFigma, effectiveCompose) + 100
                } else {
                    val unorderedScore = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
                    // With no structural score, fall back to pairing the only leaf of its kind on each side.
                    if (unorderedScore > 0) unorderedScore else soleKindScore(effectiveFigma, effectiveCompose, figma, compose)
                }
                if (score > 0) {
                    candidates.add(UnorderedPairCandidate(figmaIndex, composeIndex, score))
                }
            }
        }
        candidates.sortWith(
            compareByDescending<UnorderedPairCandidate> { it.score }
                .thenBy { it.composeIndex }
                .thenBy { it.figmaIndex }
        )
        return candidates
    }

    /**
     * Scores two graphic leaves of the same kind that are the only leaves of that kind on each side,
     * e.g. the one icon in a design tab item and the one `Icon` in its Compose `Column`, or the one
     * line in a design list row and the one `HorizontalDivider` in its Compose item. Without a
     * shared name the pair is too weak for unordered matching, but no other pairing is possible.
     * Two containers pair in the same way when each is the only child of its parent, e.g. the inner
     * circle of a badge and the inner `Box` of `Box { Box { Icon() } }`, and so do a design icon and an
     * `Image`, because a custom icon is often shown as an image. Two texts pair when each is
     * the only text on its side, e.g. a tab label and `Text(stringResource(tab.labelRes))`, so a
     * changed font size or wording is reported on the pair instead of as a missing text.
     *
     * @param figma Design candidate.
     * @param compose Compose candidate.
     * @param figmaSiblings All design children of the parent.
     * @param composeSiblings All Compose children of the parent.
     * @return The pair's similarity score, or `0` when another leaf of the kind, a loop or a branch
     * could also hold the match.
     */
    private fun soleKindScore(
        figma: LayoutNode,
        compose: LayoutNode,
        figmaSiblings: List<LayoutNode>,
        composeSiblings: List<LayoutNode>
    ): Int {
        val onlyChildren = figmaSiblings.size == 1 && composeSiblings.size == 1
        val isIconShownAsImage = (figma as? LeafNode)?.kind == LeafKind.ICON && (compose as? LeafNode)?.kind == LeafKind.IMAGE
        if ((figma is ContainerNode && compose is ContainerNode) || isIconShownAsImage) {
            return if (onlyChildren) maxOf(scorer.scoreNodePair(figma, compose), 1) else 0
        }
        if (composeSiblings.any { it is RepeatNode || it is ChoiceNode }) return 0
        if (figma is TextNode && compose is TextNode) {
            val onlyTexts = figmaSiblings.count { it is TextNode } == 1 && composeSiblings.count { it is TextNode } == 1
            return if (onlyTexts) maxOf(scorer.scoreNodePair(figma, compose), 1) else 0
        }
        // A padded divider is written as `HorizontalDivider(Modifier.padding(start = 20.dp))`, a leaf in a one-child box.
        val composeLeaf = soleContentOf(compose)
        if (figma !is LeafNode || composeLeaf !is LeafNode || figma.kind != composeLeaf.kind) return 0
        if (figma.kind !in SOLE_KIND_LEAVES) return 0
        val designCount = figmaSiblings.count { it is LeafNode && it.kind == figma.kind }
        val composeCount = composeSiblings.count { (soleContentOf(it) as? LeafNode)?.kind == composeLeaf.kind }
        return if (designCount == 1 && composeCount == 1) scorer.scoreNodePair(figma, composeLeaf) else 0
    }

    /**
     * Matches each remaining [RepeatNode] against an unmatched multi-child Figma list container if
     * available, or otherwise against contiguous leftover flat Figma siblings.
     */
    private fun pairRepeatNodes(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        matchHints: LayoutMatchHints
    ): Int {
        var matchedCount = 0
        for (composeIndex in compose.indices) {
            val node = compose[composeIndex]
            if (node !is RepeatNode || matchedStepsByComposeIndex[composeIndex] != null) continue

            val wrappedListMatchIndex = findBestWrappedRepeatContainerIndex(node, figma, matchedFigma, matchHints)
            if (wrappedListMatchIndex != null) {
                matchedFigma[wrappedListMatchIndex] = true
                // MatchedPair delegates the RepeatNode against figmaContainer.children in IrConformanceDiffVisitor.
                matchedStepsByComposeIndex[composeIndex] =
                    ChildAlignmentStep.MatchedPair(figma[wrappedListMatchIndex], node)
                matchedCount++
                continue
            }

            // Fallback: match against flat leftover Figma siblings only for groups passing structural repeat scoring.
            val remainingFigmaIndices = figma.indices.filter { !matchedFigma[it] }
            val remainingFigmaNodes = remainingFigmaIndices.map { figma[it] }
            val rawMatch = repeatMatcher.match(
                repeat = node,
                remainingFigma = remainingFigmaNodes,
                requiredTrailingSlots = 0L,
                nextRequiredSibling = null,
                matchHints = matchHints
            )
            val qualifiedMatch = filterQualifyingRepeatGroups(node, rawMatch.matchedGroups)
            for (consumedOffset in 0 until qualifiedMatch.consumedFigmaCount) {
                matchedFigma[remainingFigmaIndices[consumedOffset]] = true
            }
            if (qualifiedMatch.consumedFigmaCount > 0) {
                matchedCount++
            }
            matchedStepsByComposeIndex[composeIndex] = ChildAlignmentStep.MatchedRepeat(node, qualifiedMatch.matchedGroups)
        }
        return matchedCount
    }

    /**
     * Retains only the leading prefix of [rawGroups] whose items satisfy [NodeSimilarityScorer.scoreRepeatTemplateGroup]
     * against [repeat]'s template, preventing flat-sibling fallback from swallowing unrelated sections.
     */
    private fun filterQualifyingRepeatGroups(
        repeat: RepeatNode,
        rawGroups: List<List<LayoutNode>>
    ): RepeatMatchResult {
        if (rawGroups.isEmpty()) return RepeatMatchResult(emptyList(), 0)
        val qualifying = mutableListOf<List<LayoutNode>>()
        var consumed = 0
        for (group in rawGroups) {
            val minScore = scorer.minimumRepeatTemplateScore(repeat.nodes, group)
            if (scorer.scoreRepeatTemplateGroup(group, repeat.nodes) < minScore) break
            qualifying.add(group)
            consumed += group.size
        }
        return RepeatMatchResult(qualifying, consumed)
    }

    /**
     * Finds the unmatched multi-child Figma container whose children achieve the highest average
     * template similarity score for [repeat], requiring at least two and at least 50% matched
     * children.
     */
    private fun findBestWrappedRepeatContainerIndex(
        repeat: RepeatNode,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchHints: LayoutMatchHints
    ): Int? {
        var bestCandidate: WrappedRepeatCandidate? = null
        for (figmaIndex in figma.indices) {
            if (matchedFigma[figmaIndex]) continue
            val figmaContainer = figma[figmaIndex] as? ContainerNode ?: continue
            val candidate = scoreWrappedRepeatCandidate(repeat, figmaContainer, figmaIndex, matchHints) ?: continue
            if (bestCandidate == null || isBetterWrappedRepeatCandidate(candidate, bestCandidate)) {
                bestCandidate = candidate
            }
        }
        return bestCandidate?.figmaIndex
    }

    /**
     * Scores [figmaContainer] as a container wrapping repeated iterations of [repeat], returning
     * `null` if fewer than 2 children or less than 50% of its children match above threshold.
     */
    private fun scoreWrappedRepeatCandidate(
        repeat: RepeatNode,
        figmaContainer: ContainerNode,
        figmaIndex: Int,
        matchHints: LayoutMatchHints
    ): WrappedRepeatCandidate? {
        val totalChildren = figmaContainer.children.size
        if (totalChildren < 2) return null

        val match = repeatMatcher.match(
            repeat = repeat,
            remainingFigma = figmaContainer.children,
            requiredTrailingSlots = 0L,
            nextRequiredSibling = null,
            matchHints = matchHints
        )
        if (match.matchedGroups.size < 2 || match.consumedFigmaCount * 2 < totalChildren) {
            return null
        }

        var totalGroupScore = 0
        for (group in match.matchedGroups) {
            val groupScore = scorer.scoreRepeatTemplateGroup(group, repeat.nodes)
            if (groupScore < scorer.minimumRepeatTemplateScore(repeat.nodes, group)) return null
            totalGroupScore += groupScore
        }

        val averageScoreScaled = (totalGroupScore * 100) / match.matchedGroups.size
        return WrappedRepeatCandidate(
            figmaIndex = figmaIndex,
            averageScoreScaled = averageScoreScaled,
            matchedGroupCount = match.matchedGroups.size
        )
    }

    /**
     * Orders wrapped repeat candidates by average score, then by matched groups, then by the
     * earlier design position.
     */
    private fun isBetterWrappedRepeatCandidate(
        candidate: WrappedRepeatCandidate,
        incumbent: WrappedRepeatCandidate
    ): Boolean {
        if (candidate.averageScoreScaled != incumbent.averageScoreScaled) {
            return candidate.averageScoreScaled > incumbent.averageScoreScaled
        }
        if (candidate.matchedGroupCount != incumbent.matchedGroupCount) {
            return candidate.matchedGroupCount > incumbent.matchedGroupCount
        }
        return candidate.figmaIndex < incumbent.figmaIndex
    }

    /**
     * A design wrapper that may hold a repeated list, with its average match score.
     */
    private data class WrappedRepeatCandidate(
        val figmaIndex: Int,
        val averageScoreScaled: Int,
        val matchedGroupCount: Int
    )

    // endregion

    // region Step C — Fallback unwrapping for leftover single-section wrappers

    /**
     * Attempts fallback unwrapping of still-unmatched Compose wrapper containers when unmatched Figma
     * nodes remain, returning per-index replacement steps only for wrappers whose inner nodes match.
     */
    private fun unwrapRemainingSingleWrappers(
        resolvedCompose: List<LayoutNode>,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Array<List<ChildAlignmentStep>?> {
        val unwrappedStepsByComposeIndex = arrayOfNulls<List<ChildAlignmentStep>>(resolvedCompose.size)
        if (matchedFigma.all { it }) return unwrappedStepsByComposeIndex

        for (composeIndex in resolvedCompose.indices) {
            if (matchedStepsByComposeIndex[composeIndex] != null) continue
            val wrapper = resolvedCompose[composeIndex] as? ContainerNode ?: continue
            unwrappedStepsByComposeIndex[composeIndex] = tryMatchRemainingWrapper(
                wrapper = wrapper,
                figma = figma,
                matchedFigma = matchedFigma,
                remainingDepth = MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH,
                matchHints = matchHints,
                isTopAppBarParent = isTopAppBarParent
            )
        }
        return unwrappedStepsByComposeIndex
    }

    /**
     * Matches inner children of an unmatched [wrapper] against still-unmatched [figma] siblings up to
     * [remainingDepth], returning replacement steps or `null` if zero inner matches are found.
     */
    private fun tryMatchRemainingWrapper(
        wrapper: ContainerNode,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        remainingDepth: Int,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<ChildAlignmentStep>? {
        if (remainingDepth <= 0 || matchedFigma.all { it } || !canOpenWrapper(wrapper, matchHints)) return null

        val unmatchedFigmaView = figma.indices.filter { !matchedFigma[it] }.map { figma[it] }
        val innerCompose = expandUnorderedChoices(unmatchedFigmaView, filterVisualComposeNodes(wrapper.children))
        if (innerCompose.isEmpty()) return null

        val innerMatchedSteps = arrayOfNulls<ChildAlignmentStep>(innerCompose.size)
        val matchedCount = pairConcreteAndRepeatNodes(
            figma = figma,
            compose = innerCompose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = innerMatchedSteps,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent,
            parentRun = if (wrapper.direction.knownValue() == LayoutDirection.VERTICAL) innerCompose else emptyList()
        )
        val nestedUnwrappedSteps = arrayOfNulls<List<ChildAlignmentStep>>(innerCompose.size)
        var nestedMatches = 0

        if (remainingDepth > 1 && matchedFigma.any { !it }) {
            for (i in innerCompose.indices) {
                if (innerMatchedSteps[i] != null) continue
                val childContainer = innerCompose[i] as? ContainerNode ?: continue
                val childSteps = tryMatchRemainingWrapper(
                    childContainer,
                    figma,
                    matchedFigma,
                    remainingDepth - 1,
                    matchHints,
                    isTopAppBarParent = false
                )
                if (childSteps != null) {
                    nestedUnwrappedSteps[i] = childSteps
                    nestedMatches++
                }
            }
        }

        // Leave completely unmatched wrappers intact rather than exploding them into inner leaf warnings.
        if (matchedCount == 0 && nestedMatches == 0) {
            return null
        }

        return buildComposeSteps(innerCompose, innerMatchedSteps, nestedUnwrappedSteps)
    }

    // endregion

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
     * @param figma Design siblings the wrapper's children are paired with.
     * @param hints Comparison hints holding the marked navigation regions.
     */
    private fun canOpenPaddedWrapperInFlatGroup(
        wrapper: ContainerNode,
        figma: List<LayoutNode>,
        hints: LayoutMatchHints
    ): Boolean =
        wrapper.direction.knownValue() == LayoutDirection.HORIZONTAL &&
            wrapper.padding is IrValue.Known && figma.none { it is ContainerNode } &&
            canOpenWrapper(wrapper.copy(padding = IrValue.Absent), hints)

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
     * @param figma Design siblings, all plain layers.
     * @param hints Design hints holding the layer bounds.
     * @return The row and its section, whose compose index is set by the caller, or `null`.
     */
    private fun findRowSection(
        row: ContainerNode,
        figma: List<LayoutNode>,
        hints: LayoutMatchHints
    ): Pair<ContainerNode, DesignSection>? {
        if (!canOpenPaddedWrapperInFlatGroup(row, figma, hints)) return null
        val claimed = IdentityHashMap<LayoutNode, Unit>()
        for (child in expandUnorderedChoices(figma, filterVisualComposeNodes(row.children))) {
            val best = figma.filterNot { it in claimed }
                .map { layer -> layer to scorer.scoreForUnorderedMatch(unwrapOrFoldFigmaWrapper(layer, child, hints), child) }
                .filter { (_, score) -> score > 0 }
                .maxByOrNull { (_, score) -> score }
                ?.first ?: continue
            claimed[best] = Unit
        }
        if (claimed.size < 2) return null
        // Layers in drawing order, placed from left to right.
        val placed = figma.filter { it in claimed }
            .map { layer -> layer to (hints.findDesignBounds(layer) ?: return null) }
            .sortedBy { (_, bounds) -> bounds.left }
        val members = placed.map { it.first }
        val unknownSize = IrValue.Unknown("A section of loose layers has no own size")
        val section = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            // Named after its first and last design layer, e.g. "Icon – Chevron".
            name = "${members.first().name ?: "Layer"} – ${members.last().name ?: "Layer"}",
            spacing = IrValue.Unknown("A row of loose layers has no own spacing"),
            padding = IrValue.Unknown("A section of loose layers has no own padding"),
            alignment = Alignment(
                primary = IrValue.Unknown("A section of loose layers has no own alignment"),
                counter = IrValue.Unknown("A section of loose layers has no own alignment")
            ),
            constraints = SizingConstraints(horizontal = unknownSize, vertical = unknownSize),
            children = members
        )
        val bounds = placed.map { it.second }
        val union = DesignBounds(
            left = bounds.minOf { it.left },
            top = bounds.minOf { it.top },
            right = bounds.maxOf { it.right },
            bottom = bounds.maxOf { it.bottom }
        )
        return row to DesignSection(section, members, composeIndex = -1, bounds = union)
    }

    /** Keeps visual or positional owners in the tree even when their children resemble other regions. */
    private fun canOpenWrapper(wrapper: ContainerNode, hints: LayoutMatchHints): Boolean =
        hints.compose.navigationRegion(wrapper) == null && wrapper.style.drawsNothing &&
            wrapper.constraints.offset is IrValue.Absent && !wrapper.constraints.hasSelfAlignment &&
            wrapper.constraints.minimumInteractiveSizeDp is IrValue.Absent &&
            wrapper.padding !is IrValue.Unknown &&
            wrapper.padding.knownValue()?.let { it == PaddingValues() } != false

    // region Step D — Deterministic step assembly

    /**
     * Collects aligned Compose steps (including unwrapped wrappers) followed by all unmatched Figma children.
     */
    private fun collectOrderedResultSteps(
        resolvedCompose: List<LayoutNode>,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        unwrappedStepsByComposeIndex: Array<List<ChildAlignmentStep>?>,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray
    ): List<ChildAlignmentStep> = buildList {
        addAll(buildComposeSteps(resolvedCompose, matchedStepsByComposeIndex, unwrappedStepsByComposeIndex))
        for (figmaIndex in figma.indices) {
            if (!matchedFigma[figmaIndex]) {
                add(ChildAlignmentStep.UnmatchedFigma(figma[figmaIndex]))
            }
        }
    }

    /**
     * Emits one step sequence per slot in [composeNodes], splicing [unwrappedStepsByIndex] where present
     * and falling back to [matchedStepsByIndex] or [unmatchedComposeStep].
     */
    private fun buildComposeSteps(
        composeNodes: List<LayoutNode>,
        matchedStepsByIndex: Array<ChildAlignmentStep?>,
        unwrappedStepsByIndex: Array<List<ChildAlignmentStep>?>
    ): List<ChildAlignmentStep> = buildList {
        for (index in composeNodes.indices) {
            val unwrapped = unwrappedStepsByIndex[index]
            if (unwrapped != null) {
                addAll(unwrapped)
            } else {
                add(matchedStepsByIndex[index] ?: unmatchedComposeStep(composeNodes[index]))
            }
        }
    }

    // endregion

    /**
     * A possible design/Compose pair with its similarity score.
     */
    private data class UnorderedPairCandidate(
        val figmaIndex: Int,
        val composeIndex: Int,
        val score: Int
    )

    private companion object {
        private const val MAX_UNORDERED_CHOICE_EXPANSIONS: Int = 32
        private const val MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH: Int = 2

        /** Highest number of one-child groups passed when looking for the frame that holds a list's items. */
        private const val MAX_LIST_WRAPPER_DEPTH: Int = 3

        /** Marks a Compose sibling without a design partner in an index array. */
        private const val NO_MATCH = -1

        /** Leaf kinds that pair without a shared name when each side has only one of them. */
        private val SOLE_KIND_LEAVES = setOf(LeafKind.ICON, LeafKind.IMAGE, LeafKind.DIVIDER)
    }
}
