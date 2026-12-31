package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.diff.engine.folding.CandidatePair
import alanna.diff.engine.folding.DrawnBackdrop
import alanna.diff.engine.folding.foldSingleChildComposeContainer
import alanna.diff.engine.folding.prepareCandidatePair
import alanna.diff.engine.folding.unwrapOrFoldFigmaWrapper
import alanna.diff.engine.pairing.UnorderedPairing.Companion.NAVIGATION_REGION_BONUS
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.hasMatchingLabel
import alanna.diff.shared.isPureDividerWrapper
import alanna.diff.shared.soleContentOf

/**
 * What both aligners need to know about the containers whose children they pair.
 *
 * @property matchHints Design section hints and Compose hints for the whole comparison.
 * @property isBarParent Whether the Compose parent is a top app bar or a marked navigation bar.
 * @property composeDirection Direction of the Compose parent, or absent when the caller does not give it.
 */
internal data class SiblingContext(
    val matchHints: LayoutMatchHints,
    val isBarParent: Boolean = false,
    val composeDirection: IrValue<LayoutDirection> = IrValue.Absent
) {
    /** Folds the wrappers of two children that may belong together, see [prepareCandidatePair]. */
    fun foldPair(figma: LayoutNode, compose: LayoutNode): CandidatePair =
        prepareCandidatePair(figma, compose, matchHints, isBarParent)

    /** Folds the wrappers of the Compose child [compose] against [figma], see [foldSingleChildComposeContainer]. */
    fun foldCompose(compose: LayoutNode, figma: LayoutNode): LayoutNode =
        foldSingleChildComposeContainer(compose, figma, matchHints, isBarParent)
}

/**
 * Holds the pairs found so far between design siblings and one list of Compose siblings, in a frame without
 * Auto Layout. The aligner calls the pairing functions from the strongest to the weakest evidence, and each
 * one only uses siblings that are still free.
 *
 * @property figma Design siblings.
 * @property compose Compose siblings.
 * @property matchedFigma Which design siblings have a partner. Shared with the pairing of an opened wrapper's
 *   children, so a design sibling is never used twice.
 * @property context Hints and parent information.
 */
internal class UnorderedPairing(
    private val figma: List<LayoutNode>,
    private val compose: List<LayoutNode>,
    private val matchedFigma: BooleanArray,
    private val context: SiblingContext,
    private val scorer: NodeSimilarityScorer
) {
    private val matchHints = context.matchHints
    private val stepsByComposeIndex = arrayOfNulls<ChildAlignmentStep>(compose.size)
    private val figmaIndexByCompose = IntArray(compose.size) { NO_MATCH }

    /** Whether any function here has paired a sibling. Pairs added with [presetSection] do not count. */
    var hasMatches: Boolean = false
        private set

    /** Returns the step found for the Compose sibling at [composeIndex], or `null` when it is still free. */
    fun stepAt(composeIndex: Int): ChildAlignmentStep? = stepsByComposeIndex[composeIndex]

    /** Pairs a design [section] with its Compose container before the other siblings are paired. */
    fun presetSection(section: DesignSection, figmaIndex: Int) {
        matchedFigma[figmaIndex] = true
        stepsByComposeIndex[section.composeIndex] =
            ChildAlignmentStep.MatchedPair(section.section, compose[section.composeIndex], section.bounds)
    }

    /** Pairs containers with a fixed size by the size of the layers, see [pairSameSize]. */
    fun pairBySize() {
        val freeCompose = compose.mapIndexed { index, node -> node.takeIf { stepsByComposeIndex[index] == null } }
        val freeFigma = figma.mapIndexed { index, layer -> layer.takeIf { !matchedFigma[index] } }
        for ((composeIndex, figmaIndex) in pairSameSize(freeCompose, freeFigma, matchHints)) {
            val (targetFigma, effectiveCompose) = context.foldPair(figma[figmaIndex], compose[composeIndex])
            claim(composeIndex, figmaIndex, ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose))
        }
    }

    /** Returns `true` when at least two siblings, and all those the code always shows, have a partner. */
    fun allRequiredPaired(): Boolean =
        compose.indices.all { compose[it].isOptional || stepsByComposeIndex[it] != null } &&
            stepsByComposeIndex.count { it != null } >= 2

    /**
     * Pairs concrete Compose siblings greedily against free design siblings in descending candidate score order.
     */
    fun pairByEvidence() {
        for (candidate in collectCandidates()) {
            if (matchedFigma[candidate.figmaIndex] || stepsByComposeIndex[candidate.composeIndex] != null) continue
            val (targetFigma, effectiveCompose) =
                context.foldPair(figma[candidate.figmaIndex], compose[candidate.composeIndex])
            claim(candidate.composeIndex, candidate.figmaIndex, ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose))
        }
    }

    /**
     * Pairs the still unmatched containers on both sides that can only belong together by how they
     * are built, e.g. a `Row` of four custom icons and the design layer "Icons" with four icon
     * frames (see [StructuralContainerPairing]). Navigation bars are left out, because they are
     * matched by their role, and so are optional containers, which the design may not show.
     */
    fun pairByStructure(structuralPairing: StructuralContainerPairing) {
        val freeCompose = compose.indices.filter { index ->
            val node = compose[index]
            stepsByComposeIndex[index] == null && node is ContainerNode && !node.isOptional &&
                matchHints.compose.navigationRegion(node) == null
        }
        val freeFigma = figma.indices.filter { index ->
            !matchedFigma[index] && figma[index] is ContainerNode && NavigationRegion.fromLabel(figma[index].name) == null
        }
        fun foldCompose(composeIndex: Int, figmaIndex: Int): ContainerNode? =
            context.foldCompose(compose[composeIndex], figma[figmaIndex]) as? ContainerNode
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
        for (pair in structuralPairing.pair(candidates)) {
            // The pair keeps the background picture, so the visitor can tell that the surface is drawn.
            val pairedCompose = foldCompose(pair.composeIndex, pair.figmaIndex) ?: pair.compose
            claim(pair.composeIndex, pair.figmaIndex, ChildAlignmentStep.MatchedPair(pair.figma, pairedCompose))
        }
    }

    /**
     * Pairs the still unmatched children in [run] with free design siblings by their place in the design,
     * using the children already paired on evidence as anchors. For example, a lazy grid whose promotion
     * card matched "Top Card" pairs its category row with "Categories" just below it (see
     * [PositionalColumnPairing]).
     *
     * @param run Children of one vertical container in source order.
     * @param textsAndLeavesOnly Whether containers and loops are left out, so only texts and leaves next
     *   to a paired child find a layer, e.g. `Text(uiState.title)` above a known heading.
     */
    fun pairByPosition(run: List<LayoutNode>, textsAndLeavesOnly: Boolean, positionalPairing: PositionalColumnPairing) {
        val composeIndices = run.map { node -> compose.indexOfFirst { it === node } }
        if (composeIndices.any { it < 0 }) return
        val anchors = composeIndices.withIndex()
            .filter { (_, composeIndex) -> figmaIndexByCompose[composeIndex] != NO_MATCH }
            .associate { (runIndex, composeIndex) -> runIndex to figmaIndexByCompose[composeIndex] }
        val pairs = positionalPairing.pair(run, figma, anchors, { !matchedFigma[it] }, matchHints, textsAndLeavesOnly)
        for ((runIndex, figmaIndex) in pairs) {
            val composeIndex = composeIndices[runIndex]
            if (stepsByComposeIndex[composeIndex] != null || matchedFigma[figmaIndex]) continue
            val node = compose[composeIndex]
            // A loop is compared item by item with the children of its design frame.
            val (targetFigma, effectiveCompose) = if (node is RepeatNode) CandidatePair(listFrameOf(figma[figmaIndex]), node)
                else context.foldPair(figma[figmaIndex], node)
            claim(composeIndex, figmaIndex, ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose))
        }
    }

    /**
     * Opens the free design groups whose content the code has as siblings, and pairs the content with them, see
     * [findGroupStart]. The distance between the layers in the group is not compared.
     *
     * @param run Children of one container in source order.
     * @param structure Compares the kind of a layer and a Compose node.
     */
    fun pairGroupedLayers(run: List<LayoutNode>, structure: StructuralContainerPairing) {
        val composeIndices = run.map { node -> compose.indexOfFirst { it === node } }.filter { it >= 0 }
        for (figmaIndex in figma.indices) {
            val group = figma[figmaIndex] as? ContainerNode ?: continue
            if (matchedFigma[figmaIndex] || !isPlainColumnGroup(group, matchHints)) continue
            val siblings = composeIndices.map { index ->
                compose[index].takeIf { stepsByComposeIndex[index] == null && !it.isOptional }
            }
            val start = findGroupStart(group, siblings, structure) ?: continue
            for ((offset, layer) in group.children.withIndex()) {
                val composeIndex = composeIndices[start + offset]
                val (targetFigma, effectiveCompose) = context.foldPair(layer, compose[composeIndex])
                claim(composeIndex, figmaIndex, ChildAlignmentStep.MatchedPair(targetFigma, effectiveCompose))
            }
        }
    }

    /**
     * Matches each remaining [RepeatNode] against an unmatched multi-child Figma list container if
     * available, or otherwise against contiguous leftover flat Figma siblings. A loop inside a loop can take the
     * layers in the frames of all free siblings, see [findNestedLoopCells].
     *
     * @param repeatLists Finds the frame or the loose layers that belong to a loop.
     * @param structure Compares the kind of a layer and a Compose node.
     */
    fun pairLoops(repeatLists: RepeatListPairing, structure: StructuralContainerPairing) {
        for ((composeIndex, node) in compose.withIndex()) {
            if (node !is RepeatNode || stepsByComposeIndex[composeIndex] != null) continue

            val freeLayers = figma.indices.filter { !matchedFigma[it] }
            val cells = findNestedLoopCells(node, freeLayers.map { figma[it] }, structure)
            if (cells != null) {
                freeLayers.forEach { matchedFigma[it] = true }
                hasMatches = true
                val innerLoop = node.nodes.single() as RepeatNode
                stepsByComposeIndex[composeIndex] = ChildAlignmentStep.MatchedRepeat(innerLoop, cells.map(::listOf))
                continue
            }

            val listFrameIndex = repeatLists.findListFrame(node, figma, matchedFigma, matchHints)
            if (listFrameIndex != null) {
                // MatchedPair delegates the RepeatNode against figmaContainer.children in IrConformanceDiffVisitor.
                claim(composeIndex, listFrameIndex, ChildAlignmentStep.MatchedPair(figma[listFrameIndex], node))
                continue
            }

            stepsByComposeIndex[composeIndex] = matchItems(node, repeatLists, structure)
        }
    }

    /**
     * Matches [loop] with the free layers: with all of them when nothing else is drawn, see [isOnlyContent], and
     * otherwise with those that pass the structural repeat scoring.
     */
    private fun matchItems(
        loop: RepeatNode,
        repeatLists: RepeatListPairing,
        structure: StructuralContainerPairing
    ): ChildAlignmentStep.MatchedRepeat {
        if (isOnlyContent(loop, structure)) {
            figma.indices.forEach { matchedFigma[it] = true }
            hasMatches = true
            return ChildAlignmentStep.MatchedRepeat(loop, figma.map { listOf(context.foldPair(it, loop.nodes.single()).figma) })
        }
        val freeIndices = figma.indices.filter { !matchedFigma[it] }
        val items = repeatLists.matchLooseItems(loop, freeIndices.map { figma[it] }, matchHints)
        freeIndices.drop(items.skippedCount).take(items.match.consumedFigmaCount).forEach { matchedFigma[it] = true }
        if (items.match.consumedFigmaCount > 0) hasMatches = true
        return ChildAlignmentStep.MatchedRepeat(loop, items.match.matchedGroups)
    }

    /**
     * Returns `true` when [loop] makes everything in the frame, so each layer is one item, e.g.
     * `Box { days.forEach { Day(it) } }` against a frame that only holds alike day frames. It needs at least two
     * frames, and all of them must be built like the item of the loop.
     */
    private fun isOnlyContent(loop: RepeatNode, structure: StructuralContainerPairing): Boolean =
        compose.size == 1 && loop.nodes.size == 1 && figma.size >= 2 && matchedFigma.none { it } &&
            figma.all { it is ContainerNode && structure.isSameKind(it, loop) }

    /**
     * Emits one step sequence per Compose sibling, splicing in the steps of an opened wrapper where present
     * and falling back to the pair found or [unmatchedComposeStep].
     *
     * @param openedWrapperSteps Steps for the children of each wrapper that was opened, by Compose index.
     */
    fun toSteps(openedWrapperSteps: Map<Int, List<ChildAlignmentStep>>): List<ChildAlignmentStep> =
        compose.flatMapIndexed { index, node ->
            openedWrapperSteps[index] ?: listOf(stepsByComposeIndex[index] ?: unmatchedComposeStep(node))
        }

    /** Records [step] as the pair of two free siblings. */
    private fun claim(composeIndex: Int, figmaIndex: Int, step: ChildAlignmentStep) {
        matchedFigma[figmaIndex] = true
        figmaIndexByCompose[composeIndex] = figmaIndex
        stepsByComposeIndex[composeIndex] = step
        hasMatches = true
    }

    /**
     * Collects positive-scoring `(figmaIndex, composeIndex)` candidate pairs sorted deterministically
     * by highest score, then earliest Compose index, then earliest Figma index (NFR-06).
     */
    private fun collectCandidates(): List<PairCandidate> {
        val candidates = mutableListOf<PairCandidate>()
        for ((composeIndex, node) in compose.withIndex()) {
            if (node is RepeatNode || node is ChoiceNode) continue
            for (figmaIndex in figma.indices) {
                if (matchedFigma[figmaIndex]) continue
                val score = scoreCandidate(figma[figmaIndex], node)
                if (score > 0) candidates.add(PairCandidate(figmaIndex, composeIndex, score))
            }
        }
        return candidates.sortedWith(PairCandidate.BEST_FIRST)
    }

    /**
     * Scores one possible pair. Two navigation bars of the same region get [NAVIGATION_REGION_BONUS], and a
     * navigation bar never pairs with a bar of the other region or with a layer that is not named as a bar.
     *
     * @return The score, or `0` when the two do not belong together.
     */
    private fun scoreCandidate(design: LayoutNode, node: LayoutNode): Int {
        val (effectiveFigma, effectiveCompose) = context.foldPair(design, node)
        val designRegion = NavigationRegion.fromLabel(design.name)
        val markedRegion = matchHints.compose.navigationRegion(node)
        val sourceRegion = markedRegion ?: NavigationRegion.fromLabel(node.name)
        if (designRegion != null && sourceRegion != null) {
            if (designRegion != sourceRegion) return 0
            return scorer.scoreNodePair(effectiveFigma, effectiveCompose) + NAVIGATION_REGION_BONUS
        }
        if (markedRegion != null && !hasMatchingLabel(effectiveFigma.name, effectiveCompose.name)) return 0
        val score = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
        // With no structural score, fall back to pairing the only leaf of its kind on each side.
        if (score > 0) return score
        // A line in a box is still the only line on its side, see `boxAroundLine`.
        val isLinePair = isPureDividerWrapper(effectiveFigma) && isPureDividerWrapper(effectiveCompose)
        return soleKindScore(if (isLinePair) soleContentOf(effectiveFigma) else effectiveFigma, effectiveCompose)
    }

    /**
     * Scores two graphic leaves of the same kind that are the only leaves of that kind on each side,
     * e.g. the one icon in a design tab item and the one `Icon` in its Compose `Column`, or the one
     * line in a design list row and the one `HorizontalDivider` in its Compose item. Without a
     * shared name the pair is too weak for unordered matching, but no other pairing is possible.
     * Two containers pair in the same way when each is the only child of its parent, e.g. the inner
     * circle of a badge and the inner `Box` of `Box { Box { Icon() } }`, and so do a design icon and an
     * `Image`, because a custom icon is often shown as an image. That icon and image may have other siblings, as long as
     * they are the only graphics on each side. Two texts pair when each is
     * the only text on its side, e.g. a tab label and `Text(stringResource(tab.labelRes))`, so a
     * changed font size or wording is reported on the pair instead of as a missing text.
     *
     * @param design Design candidate.
     * @param node Compose candidate.
     * @return The pair's similarity score, or `0` when another leaf of the kind, a loop or a branch
     * could also hold the match.
     */
    private fun soleKindScore(design: LayoutNode, node: LayoutNode): Int {
        if ((design is ContainerNode && node is ContainerNode) || isIconShownAsImage(design, node)) {
            val onlyChildren = figma.size == 1 && compose.size == 1
            return if (onlyChildren || areOnlyGraphics(design)) maxOf(scorer.scoreNodePair(design, node), 1) else 0
        }
        if (compose.any { it is RepeatNode || it is ChoiceNode }) return 0
        if (design is TextNode && node is TextNode) {
            return if (hasOneText(figma) && hasOneText(compose)) maxOf(scorer.scoreNodePair(design, node), 1) else 0
        }
        // A padded divider is written as `HorizontalDivider(Modifier.padding(start = 20.dp))`, a leaf in a one-child box.
        val leaf = soleContentOf(node)
        return if (isSoleGraphicPair(design, leaf)) scorer.scoreNodePair(design, leaf) else 0
    }

    /** Returns `true` when [design] and one Compose sibling are the only leaves, and no loop or branch can draw another. */
    private fun areOnlyGraphics(design: LayoutNode): Boolean =
        design is LeafNode && figma.count { it is LeafNode } == 1 &&
            compose.count { soleContentOf(it) is LeafNode } == 1 && compose.none { it is RepeatNode || it is ChoiceNode }

    private fun isIconShownAsImage(design: LayoutNode, node: LayoutNode): Boolean =
        (design as? LeafNode)?.kind == LeafKind.ICON && (node as? LeafNode)?.kind == LeafKind.IMAGE

    private fun hasOneText(siblings: List<LayoutNode>): Boolean = siblings.count { it is TextNode } == 1

    /** Returns `true` when [design] and [leaf] are the only siblings of the same graphic kind on each side. */
    private fun isSoleGraphicPair(design: LayoutNode, leaf: LayoutNode): Boolean =
        design is LeafNode && leaf is LeafNode && design.kind == leaf.kind && design.kind in SOLE_KIND_LEAVES &&
            figma.count { it is LeafNode && it.kind == design.kind } == 1 &&
            compose.count { (soleContentOf(it) as? LeafNode)?.kind == leaf.kind } == 1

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

    private companion object {
        /** Added to the score of two navigation bars of the same region, so they pair before anything else. */
        private const val NAVIGATION_REGION_BONUS: Int = 100

        /** Highest number of one-child groups passed when looking for the frame that holds a list's items. */
        private const val MAX_LIST_WRAPPER_DEPTH: Int = 3

        /** Marks a Compose sibling without a design partner in an index array. */
        private const val NO_MATCH = -1

        /** Leaf kinds that pair without a shared name when each side has only one of them. */
        private val SOLE_KIND_LEAVES = setOf(LeafKind.ICON, LeafKind.IMAGE, LeafKind.DIVIDER)
    }
}

/**
 * A possible pair of siblings with its similarity score.
 *
 * @property figmaIndex Index among the design siblings.
 * @property composeIndex Index among the Compose siblings.
 * @property score Similarity score, higher is better.
 */
internal data class PairCandidate(
    val figmaIndex: Int,
    val composeIndex: Int,
    val score: Int
) {
    companion object {
        /** Highest score first, then the earliest Compose sibling, then the earliest design sibling (NFR-06). */
        val BEST_FIRST: Comparator<PairCandidate> =
            compareByDescending<PairCandidate> { it.score }.thenBy { it.composeIndex }.thenBy { it.figmaIndex }
    }
}
