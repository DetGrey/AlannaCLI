package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.diff.engine.pairing.UnorderedChildAligner.Companion.MAX_UNORDERED_CHOICE_EXPANSIONS
import alanna.diff.engine.pairing.UnorderedChildAligner.Companion.MIN_PAIRS_IN_OPENED_GROUPS
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.shared.drawsNothing
import alanna.diff.shared.filterVisualComposeNodes
import java.util.IdentityHashMap

/**
 * Deterministic z-order sibling aligner for non-AutoLayout Figma frames (`direction` is `Unknown`)
 * (NFR-06, NFR-07).
 *
 * Executes four top-down steps:
 * - **Step A:** Expand [ChoiceNode]s and unwrap multi-section or better-matching Compose wrappers with
 * [UnorderedWrapperOpener], then group loose design layers into sections with [DesignSectionGrouping].
 * - **Step B:** Pair containers of the same fixed size, greedily pair concrete siblings by descending score, then pair leftover containers
 * that are built alike, then pair by place in the design, and last match [RepeatNode]s, see [UnorderedPairing].
 * - **Step C:** Fallback-unwrap leftover single-section Compose wrappers against unmatched Figma siblings.
 * - **Step D:** Collect all steps deterministically in Compose order, followed by unmatched Figma nodes.
 */
internal class UnorderedChildAligner(
    private val choiceSelector: ChoiceBranchSelector,
    repeatMatcher: RepeatNodeMatcher,
    private val scorer: NodeSimilarityScorer
) {
    private val positionalPairing = PositionalColumnPairing()
    private val structuralPairing = StructuralContainerPairing()
    private val repeatLists = RepeatListPairing(repeatMatcher)

    /**
     * Aligns [figmaChildren] against [visualCompose] deterministically across z-order layer ordering
     * and records whether any Compose wrapper containers were unwrapped. When nothing pairs, design groups that draw
     * nothing are opened, see [openFreeGroups]. The groups stay when fewer than [MIN_PAIRS_IN_OPENED_GROUPS] layers
     * inside them find a partner.
     *
     * @param figmaChildren Ordered visible children from a Figma frame lacking Auto Layout.
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves already removed.
     * @param context Hints and parent information.
     * @param composeDirection Direction of the Compose parent. The children of a vertical parent can
     *   also be paired by their place in the design.
     * @return [ChildAlignmentResult] containing ordered alignment steps and wrapper-unwrapping metadata.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext,
        composeDirection: IrValue<LayoutDirection> = IrValue.Absent
    ): ChildAlignmentResult {
        val whole = alignLayers(figmaChildren, visualCompose, context, composeDirection)
        if (countPairs(whole) > 0) return whole
        val layers = openFreeGroups(figmaChildren, visualCompose, context.matchHints) ?: return whole
        val opened = alignLayers(layers, visualCompose, context, composeDirection)
        return if (countPairs(opened) >= MIN_PAIRS_IN_OPENED_GROUPS) opened.copy(unwrappedComposeWrappers = true) else whole
    }

    private fun countPairs(result: ChildAlignmentResult): Int = result.steps.count { it is ChildAlignmentStep.MatchedPair }

    /** Runs the four steps of this class on [figmaChildren] as they are, see [align] for the parameters. */
    private fun alignLayers(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext,
        composeDirection: IrValue<LayoutDirection>
    ): ChildAlignmentResult {
        val layers = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()

        // Step A: Replace choices, open qualifying Compose wrappers and group loose layers into sections.
        val siblings = resolveComposeSiblings(layers, visualCompose, context.matchHints, composeDirection)
        val sections = siblings.sections
        val groupedLayers = IdentityHashMap<LayoutNode, Unit>()
        sections.forEach { section -> section.members.forEach { groupedLayers[it] = Unit } }
        val figma = layers.filterNot { it in groupedLayers } + sections.map { it.section }

        // Step B: Pair on size, then on evidence, then on structure, then on place in the design, and last pair loops.
        val matchedFigma = BooleanArray(figma.size)
        val pairing = UnorderedPairing(figma, siblings.compose, matchedFigma, context, scorer)
        sections.forEachIndexed { offset, section ->
            pairing.presetSection(section, figmaIndex = figma.size - sections.size + offset)
        }
        pairing.pairBySize()
        pairing.pairByEvidence()
        pairing.pairByStructure(structuralPairing)
        siblings.verticalRuns.forEach { pairing.pairByPosition(it, textsAndLeavesOnly = false, positionalPairing) }
        pairing.pairByPosition(siblings.parentRun, textsAndLeavesOnly = true, positionalPairing)
        (siblings.verticalRuns + listOf(siblings.parentRun)).forEach { pairing.pairGroupedLayers(it, structuralPairing) }
        pairing.pairLoops(repeatLists, structuralPairing)

        // Step C: Fallback-unwrap still-unmatched wrappers if any inner child matches leftover Figma siblings.
        val openedWrapperSteps =
            openRemainingWrappers(siblings.compose, pairing, figma, matchedFigma, context, MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH)

        // Step D: Emit final steps deterministically in Compose order, followed by unmatched Figma siblings.
        val steps = pairing.toSteps(openedWrapperSteps) +
            figma.filterIndexed { index, _ -> !matchedFigma[index] }.map { ChildAlignmentStep.UnmatchedFigma(it) }
        return ChildAlignmentResult(
            steps = steps,
            unwrappedComposeWrappers = siblings.didUnwrap || sections.isNotEmpty() || openedWrapperSteps.isNotEmpty()
        )
    }

    /**
     * Prepares the Compose siblings for pairing (step A): choices are replaced by their best branch, wrappers
     * around several design siblings are opened, and loose design layers are grouped into one section per
     * Compose container that spans them, e.g. a picture, heading and body text placed separately in the
     * screen frame for one `Column`.
     */
    private fun resolveComposeSiblings(
        layers: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints,
        composeDirection: IrValue<LayoutDirection>
    ): ResolvedSiblings {
        val opener = UnorderedWrapperOpener(layers, matchHints, scorer, positionalPairing, repeatLists, ::expandUnorderedChoices)
        val expandedCompose = expandUnorderedChoices(layers, visualCompose)
        // A padded `Row` whose children sit side by side as loose layers keeps its padding as a row section.
        val rowSections = opener.findRowSections(expandedCompose)
        val closedRows = IdentityHashMap<LayoutNode, Unit>()
        val rowMembers = IdentityHashMap<LayoutNode, Unit>()
        for ((row, section) in rowSections) {
            closedRows[row] = Unit
            section.members.forEach { rowMembers[it] = Unit }
        }
        val (compose, didUnwrap) = opener.unwrapMultiSectionWrappers(expandedCompose, depth = 0, closedRows)
        // The parent's own children, with opened columns replaced by their children. The children of an
        // opened row lie side by side and have no order from top to bottom, so they are left out.
        val topToBottom = IdentityHashMap<LayoutNode, Unit>()
        (expandedCompose + opener.verticalRuns.flatten()).forEach { topToBottom[it] = Unit }
        val parentRun = if (composeDirection.knownValue() != LayoutDirection.VERTICAL) emptyList()
            else compose.filter { it in topToBottom }
        val rowIndices = rowSections.map { (row, _) -> compose.indexOfFirst { it === row } }
        check(rowIndices.none { it < 0 }) { "A closed row must stay among the Compose siblings" }

        val sections = DesignSectionGrouping.group(layers.filterNot { it in rowMembers }, compose, matchHints)
            .filterNot { it.composeIndex in rowIndices } +
            rowSections.mapIndexed { index, (_, section) -> section.copy(composeIndex = rowIndices[index]) }
        return ResolvedSiblings(compose, sections, opener.verticalRuns, parentRun, didUnwrap)
    }

    /** Replaces the choices in [visualCompose] with their best branches, up to [MAX_UNORDERED_CHOICE_EXPANSIONS]. */
    private fun expandUnorderedChoices(figma: List<LayoutNode>, visualCompose: List<LayoutNode>): List<LayoutNode> =
        choiceSelector.expandInUnorderedOrOverlayContainer(visualCompose, figma, MAX_UNORDERED_CHOICE_EXPANSIONS)

    /**
     * Opens the Compose wrappers that are still without a partner, when unmatched design siblings remain and
     * at least one child of the wrapper finds one (step C). Wrappers without such a child stay whole, so they
     * are reported as one extra container instead of one finding per child.
     *
     * @param compose Compose siblings.
     * @param pairing Pairs already found for [compose].
     * @param figma Design siblings.
     * @param matchedFigma Which design siblings have a partner. Updated when a child finds one.
     * @param context Hints and parent information.
     * @param remainingDepth Number of wrappers that may still be opened inside each other.
     * @return Steps for the children of each opened wrapper, by the wrapper's index in [compose].
     */
    private fun openRemainingWrappers(
        compose: List<LayoutNode>,
        pairing: UnorderedPairing,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        context: SiblingContext,
        remainingDepth: Int
    ): Map<Int, List<ChildAlignmentStep>> {
        val opened = LinkedHashMap<Int, List<ChildAlignmentStep>>()
        for ((index, node) in compose.withIndex()) {
            if (pairing.stepAt(index) != null || node !is ContainerNode) continue
            openRemainingWrapper(node, figma, matchedFigma, context, remainingDepth)?.let { opened[index] = it }
        }
        return opened
    }

    /**
     * Matches inner children of an unmatched [wrapper] against still-unmatched [figma] siblings up to
     * [remainingDepth], returning replacement steps or `null` if zero inner matches are found. A padded box needs a
     * partner for every child, see [openPaddedBox].
     */
    private fun openRemainingWrapper(
        wrapper: ContainerNode,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        context: SiblingContext,
        remainingDepth: Int
    ): List<ChildAlignmentStep>? {
        if (matchedFigma.all { it }) return null
        if (!canOpenWrapper(wrapper, context.matchHints)) return openPaddedBox(wrapper, figma, matchedFigma, context)
        if (remainingDepth <= 0) return null

        val freeFigma = figma.filterIndexed { index, _ -> !matchedFigma[index] }
        val innerCompose = expandUnorderedChoices(freeFigma, filterVisualComposeNodes(wrapper.children))
        if (innerCompose.isEmpty()) return null

        // The wrapper is only opened when a child has evidence for a match. Pairs on structure are added afterwards.
        val pairing = UnorderedPairing(figma, innerCompose, matchedFigma, context, scorer)
        pairing.pairByEvidence()
        if (wrapper.direction.knownValue() == LayoutDirection.VERTICAL) {
            pairing.pairByPosition(innerCompose, textsAndLeavesOnly = true, positionalPairing)
        }
        pairing.pairLoops(repeatLists, structuralPairing)
        val nested = openRemainingWrappers(
            innerCompose, pairing, figma, matchedFigma, context.copy(isBarParent = false), remainingDepth - 1
        )

        // Leave completely unmatched wrappers intact rather than exploding them into inner leaf warnings.
        if (!pairing.hasMatches && nested.isEmpty()) return null
        pairing.pairByStructure(structuralPairing)
        return pairing.toSteps(nested)
    }

    /**
     * Opens a box whose padding is the only thing that keeps it from being opened, when every child the code always
     * shows finds a layer. The design places these layers directly in the screen, e.g.
     * `Box(Modifier.padding(horizontal = 16.dp)) { Days(); Times() }` against two loose frames. The padding is
     * moved to the children that fill the width and draw nothing, so it is still compared.
     *
     * @param wrapper Unmatched Compose container.
     * @param figma Design siblings.
     * @param matchedFigma Which design siblings have a partner. Only updated when the box is opened.
     * @param context Hints and parent information.
     * @return Steps for the children, or `null` when the box stays whole.
     */
    private fun openPaddedBox(
        wrapper: ContainerNode,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        context: SiblingContext
    ): List<ChildAlignmentStep>? {
        if (wrapper.direction.knownValue() != LayoutDirection.STACK || wrapper.padding !is IrValue.Known) return null
        if (!canOpenWrapper(wrapper.copy(padding = IrValue.Absent), context.matchHints)) return null

        val matched = matchedFigma.copyOf()
        val freeFigma = figma.filterIndexed { index, _ -> !matched[index] }
        val children = expandUnorderedChoices(freeFigma, filterVisualComposeNodes(wrapper.children)).map { child ->
            val fillsWidth = child is ContainerNode && child.style.drawsNothing &&
                child.constraints.horizontal.knownValue() is SizingRule.FILL
            if (fillsWidth) child.copy(padding = child.padding.mergeWith(wrapper.padding)) else child
        }
        val pairing = UnorderedPairing(figma, children, matched, context, scorer)
        pairing.pairBySize()
        pairing.pairByEvidence()
        pairing.pairByStructure(structuralPairing)
        if (!pairing.allRequiredPaired()) return null
        matched.copyInto(matchedFigma)
        return pairing.toSteps(emptyMap())
    }

    /**
     * Compose siblings prepared for pairing.
     *
     * @property compose Siblings with choices replaced and wrappers opened.
     * @property sections Sections of loose design layers, each with the index of its container in [compose].
     * @property verticalRuns Children of each opened vertical container.
     * @property parentRun Children of a vertical parent that follow each other from top to bottom.
     * @property didUnwrap Whether any wrapper was opened.
     */
    private class ResolvedSiblings(
        val compose: List<LayoutNode>,
        val sections: List<DesignSection>,
        val verticalRuns: List<List<LayoutNode>>,
        val parentRun: List<LayoutNode>,
        val didUnwrap: Boolean
    )

    private companion object {
        private const val MAX_UNORDERED_CHOICE_EXPANSIONS: Int = 32

        /** Lowest number of pairs that shows that the code has the content of opened design groups as siblings. */
        private const val MIN_PAIRS_IN_OPENED_GROUPS: Int = 2
    }
}
