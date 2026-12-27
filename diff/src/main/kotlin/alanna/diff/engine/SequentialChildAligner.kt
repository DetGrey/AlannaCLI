package alanna.diff.engine

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.mergeWith
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownValue
import alanna.diff.engine.NodeSimilarityScorer.SiblingMatchEvidence
import alanna.diff.engine.SequentialChildAligner.Companion.MAX_GENERIC_CONTAINER_CHILD_DELTA
import java.util.Locale
import kotlin.math.abs

/**
 * Strict sequential sibling aligner used for Auto Layout Figma containers (NFR-06, NFR-07).
 *
 * Aligns children in visual declaration order with 1-element lookahead, [ChoiceNode] splicing,
 * [RepeatNode] grouping, and container cascade protection so incompatible containers are reported
 * unmatched rather than paired blindly.
 */
internal class SequentialChildAligner(
    private val choiceSelector: ChoiceBranchSelector,
    private val repeatMatcher: RepeatNodeMatcher,
    private val scorer: NodeSimilarityScorer
) {

    /**
     * Aligns [figmaChildren] and [visualCompose] sequentially for pure flow containers, or splits
     * out `isOverlay` (`ABSOLUTE`) Figma children for semantic pairing before running strict
     * sequential alignment on all remaining `AUTO` flow siblings.
     *
     * Compose overlays, such as a `ModalBottomSheet`, never take part in the in-order pairing.
     * They pair only with a Figma overlay; without one they are skipped when optional,
     * e.g. `if (showSheet) ModalBottomSheet { ... }`, and reported as extra otherwise.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves already removed.
     * @return Deterministic list of alignment steps.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        isTopAppBarParent: Boolean = false
    ): List<ChildAlignmentStep> {
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        if (figma.any { it.isOverlay }) {
            return alignHybridWithOverlays(figma, visualCompose, matchHints, isTopAppBarParent)
        }
        if (visualCompose.none { it.isOverlay }) {
            return alignSequentialOnly(figma, visualCompose, matchHints, isTopAppBarParent)
        }
        val (composeOverlays, composeFlow) = visualCompose.partition { it.isOverlay }
        return alignSequentialOnly(figma, composeFlow, matchHints, isTopAppBarParent) +
            composeOverlays.map(::unpairedComposeOverlay)
    }

    /** Skips an optional Compose overlay that has no design partner, or reports a required one as extra. */
    private fun unpairedComposeOverlay(compose: LayoutNode): ChildAlignmentStep =
        if (compose.isOptional) ChildAlignmentStep.SkippedOptionalCompose(compose)
        else ChildAlignmentStep.UnmatchedCompose(compose)

    /**
     * Unwraps a single neutral, zero-padded flow container (such as a top-level `Content` frame
     * sitting next to root `ABSOLUTE` overlays) when Compose supplies multiple flat flow siblings.
     */
    private fun unwrapSingleNeutralFlowContainer(
        flowFigma: List<LayoutNode>,
        flowCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): List<LayoutNode> {
        if (flowCompose.size < 2) return flowFigma
        val single = flowFigma.singleOrNull() as? ContainerNode ?: return flowFigma
        if (single.children.size < 2 || !isNeutralInnerContainer(single, matchHints)) return flowFigma
        return single.children
    }

    /**
     * Pairs Figma `isOverlay` (`ABSOLUTE`) children against the highest-scoring matching Compose
     * siblings regardless of z-order, then aligns all non-overlay flow children strictly sequentially.
     */
    private fun alignHybridWithOverlays(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<ChildAlignmentStep> {
        val expandedCompose = expandChoicesForOverlayContainer(figma, visualCompose)
        val overlayMatchedCompose = BooleanArray(expandedCompose.size)
        val overlayMatchedFigma = BooleanArray(figma.size)
        val overlayPairsByComposeIndex = arrayOfNulls<ChildAlignmentStep.MatchedPair>(expandedCompose.size)
        val unmatchedOverlayWrapperSiblings = mutableListOf<ChildAlignmentStep.UnmatchedFigma>()

        val candidates = collectOverlayCandidates(figma, expandedCompose, matchHints, isTopAppBarParent)
        for (candidate in candidates) {
            if (overlayMatchedFigma[candidate.figmaIndex] || overlayMatchedCompose[candidate.composeIndex]) {
                continue
            }
            overlayMatchedFigma[candidate.figmaIndex] = true
            overlayMatchedCompose[candidate.composeIndex] = true
            val resolved = resolveOverlayPair(
                figmaOverlay = figma[candidate.figmaIndex],
                composeNode = expandedCompose[candidate.composeIndex],
                matchHints = matchHints,
                isTopAppBarParent = isTopAppBarParent
            )
            overlayPairsByComposeIndex[candidate.composeIndex] =
                ChildAlignmentStep.MatchedPair(resolved.targetFigma, resolved.targetCompose)
            for (sibling in resolved.unmatchedSiblings) {
                unmatchedOverlayWrapperSiblings.add(ChildAlignmentStep.UnmatchedFigma(sibling))
            }
        }

        val rawFlowFigma = figma.indices
            .filterNot { figma[it].isOverlay }
            .map { figma[it] }
        val flowCompose = expandedCompose.indices
            .filterNot { overlayMatchedCompose[it] || expandedCompose[it].isOverlay }
            .map { expandedCompose[it] }
        // When a screen root holds overlays alongside one single neutral flow wrapper (e.g. a
        // `Content` frame wrapping top bar + body) while Compose already emits flat flow children,
        // unwrap that single wrapper so the first Compose child does not pair with the whole wrapper.
        val flowFigma = unwrapSingleNeutralFlowContainer(rawFlowFigma, flowCompose, matchHints)
        val flowSteps = alignSequentialOnly(flowFigma, flowCompose, matchHints, isTopAppBarParent)

        return buildList {
            for (composeIndex in overlayPairsByComposeIndex.indices) {
                overlayPairsByComposeIndex[composeIndex]?.let(::add)
            }
            addAll(flowSteps)
            addAll(unmatchedOverlayWrapperSiblings)
            for (composeIndex in expandedCompose.indices) {
                val compose = expandedCompose[composeIndex]
                if (compose.isOverlay && !overlayMatchedCompose[composeIndex]) add(unpairedComposeOverlay(compose))
            }
            for (figmaIndex in figma.indices) {
                if (figma[figmaIndex].isOverlay && !overlayMatchedFigma[figmaIndex]) {
                    add(ChildAlignmentStep.UnmatchedFigma(figma[figmaIndex]))
                }
            }
        }
    }

    /**
     * Descends through a direction-mismatched `isOverlay` Figma wrapper (such as a vertical
     * wrapper containing an inner horizontal `AppBar` or bottom bar `Row`) when a direct child
     * container matches [composeNode]'s direction, carries positive semantic evidence, and strictly
     * outscores the outer wrapper, or unwraps an undecorated overlay leaf wrapper around a
     * matching text/leaf sibling. Any other direct siblings inside the wrapper are returned so they
     * are still reported honestly as unmatched Figma nodes.
     *
     * @param figmaOverlay Matched Figma `isOverlay` node.
     * @param composeNode Matched Compose sibling node.
     * @param matchHints Design section hints confirming undecorated frames and shadow layers.
     * @return [ResolvedOverlayPair] naming the final Figma target and any unwrapped leftover siblings.
     */
    private fun resolveOverlayPair(
        figmaOverlay: LayoutNode,
        composeNode: LayoutNode,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): ResolvedOverlayPair {
        val targetOverlay = if (composeNode.isOverlay) unwrapOverlayScrim(figmaOverlay) else figmaOverlay
        val effectiveCompose = foldSingleChildComposeContainer(
            compose = composeNode,
            figma = targetOverlay,
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        )
        if (effectiveCompose is TextNode || effectiveCompose is LeafNode) {
            val unwrapped = unwrapUnstyledFigmaLeafWrapper(
                figma = targetOverlay,
                compose = effectiveCompose,
                matchHints = matchHints,
                allowOuterOverlay = true
            )
            return ResolvedOverlayPair(unwrapped, effectiveCompose, emptyList())
        }
        if (targetOverlay !is ContainerNode || effectiveCompose !is ContainerNode) {
            return ResolvedOverlayPair(targetOverlay, effectiveCompose, emptyList())
        }
        val outerDir = compareIrValue(targetOverlay.direction, effectiveCompose.direction)
        if (outerDir !is IrValueComparison.BothKnown || outerDir.figma == outerDir.compose) {
            val folded = foldSingleChildFigmaContainer(targetOverlay, effectiveCompose, matchHints)
            return ResolvedOverlayPair(folded, effectiveCompose, emptyList())
        }

        val outerScore = scorer.scoreNodePair(targetOverlay, effectiveCompose)
        var bestChildIndex = -1
        var bestChildScore = outerScore

        for (index in targetOverlay.children.indices) {
            val child = targetOverlay.children[index] as? ContainerNode ?: continue
            val childDir = compareIrValue(child.direction, effectiveCompose.direction)
            if (childDir !is IrValueComparison.BothKnown || childDir.figma != childDir.compose) continue
            if (!scorer.hasContainerMatchEvidence(child, effectiveCompose)) continue
            val childScore = scorer.scoreNodePair(child, effectiveCompose)
            if (childScore > bestChildScore) {
                bestChildScore = childScore
                bestChildIndex = index
            }
        }

        if (bestChildIndex < 0) {
            val folded = foldSingleChildFigmaContainer(targetOverlay, effectiveCompose, matchHints)
            return ResolvedOverlayPair(folded, effectiveCompose, emptyList())
        }
        val matchedChild = targetOverlay.children[bestChildIndex]
        // Figma can store padding on a single-child overlay wrapper (e.g. Fixed Bottom Bar 1:187 -> 1:188).
        // Merge it into the child.
        val target = if (targetOverlay.children.size == 1 && matchedChild is ContainerNode) {
            matchedChild.copy(padding = targetOverlay.padding.mergeWith(matchedChild.padding, "Overlay wrapper padding is unknown"))
        } else {
            matchedChild
        }
        val unmatched = targetOverlay.children.filterIndexed { index, _ -> index != bestChildIndex }
        return ResolvedOverlayPair(targetFigma = target, targetCompose = effectiveCompose, unmatchedSiblings = unmatched)
    }

    /**
     * Expands [ChoiceNode]s against the full Auto Layout container (including overlays) using
     * per-sibling position-independent branch scoring so large flow subtrees cannot starve
     * smaller overlays.
     *
     * @param figma Visible direct children of the Figma container.
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves removed.
     * @return Expanded Compose siblings with container-level [ChoiceNode]s resolved.
     */
    private fun expandChoicesForOverlayContainer(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<LayoutNode> {
        val expanded = mutableListOf<LayoutNode>()
        val queue = ArrayDeque(visualCompose)
        var expansions = 0
        while (queue.isNotEmpty()) {
            val head = queue.removeFirst()
            if (head is ChoiceNode && expansions < MAX_OVERLAY_CHOICE_EXPANSIONS) {
                expansions++
                val branch = choiceSelector.selectInUnorderedOrOverlayContainer(head, figma)
                val branchNodes = filterVisualComposeNodes(branch.nodes)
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
     * Collects candidate matches between `isOverlay` Figma children and Compose siblings, sorted
     * deterministically by highest similarity score, then Compose index, then Figma index.
     * Excludes candidates where a Compose sibling matches a non-overlay Figma sibling strictly better.
     *
     * @param figma Visible children from the Figma parent container.
     * @param compose Expanded visual Compose siblings inside the container.
     * @return Sorted list of qualifying overlay pairing candidates.
     */
    private fun collectOverlayCandidates(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<OverlayPairCandidate> {
        val candidates = mutableListOf<OverlayPairCandidate>()
        for (composeIndex in compose.indices) {
            val composeNode = compose[composeIndex]
            // A Compose overlay cannot pair with a flow sibling, so no flow sibling competes for it.
            val bestNonOverlayScore = if (composeNode.isOverlay) 0 else figma.maxOfOrNull { other ->
                if (other.isOverlay) 0 else scoreOverlayCandidate(other, composeNode, matchHints, isTopAppBarParent)
            } ?: 0
            for (figmaIndex in figma.indices) {
                val figmaOverlay = figma[figmaIndex]
                if (!figmaOverlay.isOverlay) continue
                val score = scoreOverlayCandidate(figmaOverlay, composeNode, matchHints, isTopAppBarParent)
                // Do not let an overlay steal a Compose sibling that matches a non-overlay Figma sibling strictly better.
                if (score > 0 && score >= bestNonOverlayScore) {
                    candidates.add(OverlayPairCandidate(figmaIndex, composeIndex, score))
                }
            }
        }
        candidates.sortWith(
            compareByDescending<OverlayPairCandidate> { it.score }
                .thenBy { it.composeIndex }
                .thenBy { it.figmaIndex }
        )
        return candidates
    }

    /**
     * Scores a candidate Figma node (overlay or flow baseline) against [composeNode], unwrapping
     * unstyled single-child overlay leaf wrappers and folding structural Compose/Figma containers first.
     *
     * @param figmaNode Candidate Figma node.
     * @param composeNode Target Compose sibling node.
     * @param matchHints Design section hints confirming undecorated frames and shadow layers.
     * @param isTopAppBarParent Whether the enclosing Compose parent is a Material 3 top app bar.
     * @return Positive similarity score for matching, or `0` when incompatible.
     */
    private fun scoreOverlayCandidate(
        figmaNode: LayoutNode,
        composeNode: LayoutNode,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Int {
        val effectiveCompose = foldSingleChildComposeContainer(
            compose = composeNode,
            figma = figmaNode,
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        )
        val effectiveFigma = resolveOverlayEffectiveFigma(figmaNode, effectiveCompose, matchHints)
        val unorderedScore = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
        if (unorderedScore > 0) return unorderedScore
        if (effectiveFigma is ContainerNode && effectiveCompose is ContainerNode) {
            val evidence = scorer.compareSiblings(effectiveFigma, effectiveCompose, matchHints.compose)
            if (evidence != SiblingMatchEvidence.INCOMPATIBLE_TYPES &&
                evidence != SiblingMatchEvidence.SEMANTIC_CONFLICT &&
                scorer.hasContainerMatchEvidence(effectiveFigma, effectiveCompose)
            ) {
                return scorer.scoreNodePair(effectiveFigma, effectiveCompose)
            }
        }
        return 0
    }

    /**
     * Unwraps undecorated leaf/text wrappers (permitting an `isOverlay` outer shell) or folds
     * single-child structural containers before overlay scoring.
     *
     * @param figmaNode Candidate Figma node.
     * @param composeNode Target Compose sibling node.
     * @param matchHints Design section hints confirming undecorated frames.
     * @return Effective Figma node for similarity scoring.
     */
    private fun resolveOverlayEffectiveFigma(
        figmaNode: LayoutNode,
        composeNode: LayoutNode,
        matchHints: LayoutMatchHints
    ): LayoutNode {
        val unwrapped = if (composeNode.isOverlay) unwrapOverlayScrim(figmaNode) else figmaNode
        return when (composeNode) {
            is TextNode, is LeafNode -> unwrapUnstyledFigmaLeafWrapper(
                figma = unwrapped,
                compose = composeNode,
                matchHints = matchHints,
                allowOuterOverlay = unwrapped.isOverlay
            )
            is ContainerNode -> foldSingleChildFigmaContainer(unwrapped, composeNode, matchHints)
            else -> unwrapped
        }
    }

    /**
     * Unwraps a translucent scrim overlay container (such as a semi-transparent modal backdrop
     * wrapping a single dialog, sheet, or drawer card) to its inner [ContainerNode] child.
     */
    private fun unwrapOverlayScrim(node: LayoutNode): LayoutNode {
        val container = node as? ContainerNode ?: return node
        if (!container.isOverlay || container.children.size != 1) return node
        val child = container.children.single() as? ContainerNode ?: return node
        val fill = container.style.background.knownValue() as? BackgroundStyle.Solid ?: return node
        if (!isTranslucentSolid(fill)) return node
        if (container.style.border.knownValue() != null) return node
        val radius = container.style.cornerRadius.knownValue()
        if (radius != null && !radius.isZero) return node
        return child.copy(isOverlay = true)
    }

    /** Returns `true` when [fill] has an opacity strictly between 0 and 1. */
    private fun isTranslucentSolid(fill: BackgroundStyle.Solid): Boolean {
        val overrideAlpha = fill.alphaOverride.knownValue()
        if (overrideAlpha != null && overrideAlpha > 0f && overrideAlpha < 1f) return true
        val hex = fill.color.hexValue.knownValue()?.removePrefix("#") ?: return false
        if (hex.length != ARGB_HEX_LENGTH) return false
        val alphaByte = hex.substring(0, 2).toIntOrNull(16) ?: return false
        return alphaByte in 1 until OPAQUE_ALPHA_BYTE
    }

    /**
     * Strict sequential alignment loop for Auto Layout siblings.
     */
    private fun alignSequentialOnly(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val compose = ComposeSiblings(visualCompose)
        var figmaIndex = 0

        while (true) {
            when (val head = compose.firstOrNull() ?: break) {
                is ChoiceNode -> {
                    // Splice the winning branch's visual nodes back at the front so they align in order.
                    compose.removeFirst()
                    val selectedBranch = choiceSelector.selectInContainer(
                        choice = head,
                        followingCompose = compose.leadingNodes(ChoiceBranchSelector.LOOKAHEAD_SIBLING_WINDOW),
                        remainingFigma = figma.subList(figmaIndex, figma.size),
                        hints = matchHints.compose
                    )
                    compose.prepend(filterVisualComposeNodes(selectedBranch.nodes))
                }

                is RepeatNode -> {
                    // Reserve enough trailing Figma slots for required Compose siblings declared after the loop.
                    compose.removeFirst()
                    val match = repeatMatcher.match(
                        repeat = head,
                        remainingFigma = figma.subList(figmaIndex, figma.size),
                        requiredTrailingSlots = compose.reservedFigmaSlots,
                        nextRequiredSibling = compose.firstRequiredOrNull(),
                        matchHints = matchHints,
                        nextOptionalSibling = compose.firstOrNull()?.takeIf { it.isOptional }
                    )
                    steps.add(ChildAlignmentStep.MatchedRepeat(head, match.matchedGroups))
                    figmaIndex += match.consumedFigmaCount
                }

                else -> figmaIndex += alignSingleNode(figma, figmaIndex, compose, head, steps, matchHints, isTopAppBarParent)
            }
        }

        // Any remaining Figma children after Compose siblings are exhausted are reported missing.
        for (index in figmaIndex until figma.size) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figma[index]))
        }
        return pairLoneGapContainers(steps)
    }

    /**
     * Pairs the only design container and the only Compose container left between the same two
     * paired neighbours, or between a paired neighbour and the start or end of the list.
     *
     * Example: a design `[Top app bar, Content, Bottom bar]` against Compose
     * `[TopAppBar, LazyColumn, Row]`. The bars pair, but `Content` and `LazyColumn` were both left
     * over because their child counts differ. They hold the same place, so they are compared.
     *
     * The pair is kept apart when both directions are known and differ, or when both sides show
     * known texts and share none. Optional Compose children skipped in the gap do not count.
     *
     * @param steps Steps from in-order alignment.
     * @return [steps] with each such leftover pair replaced by one [ChildAlignmentStep.MatchedPair].
     */
    private fun pairLoneGapContainers(steps: List<ChildAlignmentStep>): List<ChildAlignmentStep> {
        if (steps.none(::isAnchorStep)) return steps
        val result = steps.toMutableList()
        var start = 0
        while (start < result.size) {
            var end = start
            while (end < result.size && !isAnchorStep(result[end])) end++
            val gap = start until end
            val figmaAt = gap.filter { result[it] is ChildAlignmentStep.UnmatchedFigma }
            val composeAt = gap.filter { result[it] is ChildAlignmentStep.UnmatchedCompose }
            if (figmaAt.size == 1 && composeAt.size == 1) {
                val figma = (result[figmaAt.single()] as ChildAlignmentStep.UnmatchedFigma).figma
                val compose = (result[composeAt.single()] as ChildAlignmentStep.UnmatchedCompose).compose
                if (canPairGapContainers(figma, compose)) {
                    result[figmaAt.single()] = ChildAlignmentStep.MatchedPair(figma, compose)
                    result.removeAt(composeAt.single())
                    end--
                }
            }
            start = end + 1
        }
        return result
    }

    /** Returns `true` for a step that pairs design and Compose nodes, which bounds a gap. */
    private fun isAnchorStep(step: ChildAlignmentStep): Boolean = when (step) {
        is ChildAlignmentStep.UnmatchedFigma,
        is ChildAlignmentStep.UnmatchedCompose,
        is ChildAlignmentStep.SkippedOptionalCompose -> false
        else -> true
    }

    /**
     * Returns `true` when two leftover containers in the same gap have no direction or text
     * conflict, e.g. a vertical `Content` frame and a vertical `LazyColumn` whose texts are all
     * runtime values. The child counts must also fit: within [MAX_GENERIC_CONTAINER_CHILD_DELTA],
     * or open because Compose builds the children in a loop, directly or inside an `if` or `when`
     * branch, e.g. `LazyColumn { when (state) { is Loaded -> items(list) { ... } } }`.
     */
    private fun canPairGapContainers(figma: LayoutNode, compose: LayoutNode): Boolean {
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        val figmaDirection = figma.direction.knownValue()
        val composeDirection = compose.direction.knownValue()
        if (figmaDirection != null && composeDirection != null && figmaDirection != composeDirection) return false
        if (!hasOpenChildCount(compose) &&
            abs(figma.children.size - compose.children.size) > MAX_GENERIC_CONTAINER_CHILD_DELTA
        ) return false
        // Only texts Compose always shows can conflict. A text in an `if`/`when` branch, such as
        // `if (count == 1) Text("1 item") else Text("$count items")`, is shown in some states only.
        val figmaTexts = scorer.collectSubtreeSignals(listOf(figma)).texts
        val composeTexts = collectAlwaysShownTexts(compose)
        return figmaTexts.isEmpty() || composeTexts.isEmpty() || composeTexts.any { it in figmaTexts }
    }

    /**
     * Collects the literal texts in [root] that are shown in every state: texts inside `if`/`when`
     * branches and runtime texts such as `Text(item.name)` are left out. The texts are trimmed and
     * lower-cased like [NodeSimilarityScorer.collectSubtreeSignals] does.
     */
    private fun collectAlwaysShownTexts(root: ContainerNode): Set<String> {
        val texts = LinkedHashSet<String>()
        val pending = ArrayDeque<Pair<LayoutNode, Int>>()
        pending.addLast(root to 0)
        while (pending.isNotEmpty() && texts.size < MAX_GAP_TEXTS) {
            val (node, depth) = pending.removeFirst()
            when (node) {
                is TextNode -> if (node.text.isNotBlank() &&
                    node.textSourceKind != TextSourceKind.EXPRESSION &&
                    node.textSourceKind != TextSourceKind.RESOURCE_REFERENCE
                ) texts.add(node.text.trim().lowercase(Locale.ROOT))
                is ContainerNode -> if (depth < MAX_GAP_TEXT_DEPTH) node.children.forEach { pending.addLast(it to depth + 1) }
                is RepeatNode -> if (depth < MAX_GAP_TEXT_DEPTH) node.nodes.forEach { pending.addLast(it to depth + 1) }
                is ChoiceNode, is LeafNode -> Unit
            }
        }
        return texts
    }

    /** Returns `true` when [compose] has a loop as a child, or as a child of one of its `if`/`when` branches. */
    private fun hasOpenChildCount(compose: ContainerNode): Boolean = compose.children.any { child ->
        child is RepeatNode || (child is ChoiceNode && child.branches.any { branch -> branch.nodes.any { it is RepeatNode } })
    }

    /**
     * Aligns the leading non-control-flow [composeNode] at [figmaIndex] using 1-element lookahead
     * and returns the number of Figma children consumed (`0` or `1`).
     */
    private fun alignSingleNode(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        compose: ComposeSiblings,
        composeNode: LayoutNode,
        steps: MutableList<ChildAlignmentStep>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Int {
        val figmaNode = figma.getOrNull(figmaIndex)
        if (figmaNode == null) {
            steps.add(unmatchedComposeStep(compose.removeFirst()))
            return 0
        }
        // A plain `Column { Header(); Pager() }` can group what the design lays out as two siblings.
        val spreadChildren = childrenSpreadOverSiblings(figma, figmaIndex, composeNode, compose.nextOrNull(), matchHints, isTopAppBarParent)
        if (spreadChildren != null) {
            compose.removeFirst()
            compose.prepend(spreadChildren)
            return 0
        }

        val nextFigma = figma.getOrNull(figmaIndex + 1)
        val nextCompose = compose.nextOrNull()
        val effectiveCompose = foldSingleChildComposeContainer(
            compose = composeNode,
            figma = figmaNode,
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        )
        val effectiveFigma = unwrapOrFoldFigmaWrapper(figmaNode, effectiveCompose, matchHints)
        val currentMatch = comparePreparedSiblings(effectiveFigma, effectiveCompose, matchHints)
        val matchAfterSkippingCompose = compareCandidates(figmaNode, nextCompose, matchHints, isTopAppBarParent)
        val matchAfterSkippingFigma = compareCandidates(nextFigma, composeNode, matchHints, isTopAppBarParent)

        // A fixed template ending can anchor the next pair across two different leading elements.
        if (currentMatch == SiblingMatchEvidence.INCOMPATIBLE_TYPES && nextCompose is TextNode &&
            !matchAfterSkippingCompose.hasSemanticMatch && !matchAfterSkippingFigma.hasSemanticMatch &&
            compareCandidates(nextFigma, nextCompose, matchHints, isTopAppBarParent) == SiblingMatchEvidence.TEMPLATE_SUFFIX_MATCH
        ) {
            val unmatchedFigma = unwrapUnstyledFigmaLeafWrapper(figmaNode, nextCompose, matchHints)
            steps.add(ChildAlignmentStep.UnmatchedFigma(unmatchedFigma))
            steps.add(unmatchedComposeStep(compose.removeFirst()))
            return 1
        }

        // If skipping the current Figma node creates a uniquely stronger match, emit UnmatchedFigma and keep composeNode.
        if (isBetterNeighbor(matchAfterSkippingFigma, currentMatch, matchAfterSkippingCompose)) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figmaNode))
            return 1
        }

        compose.removeFirst()
        val remainingFigmaCount = (figma.size - figmaIndex).toLong()
        val yieldsSlotToRequiredSibling = effectiveCompose.isOptional &&
            (effectiveCompose is TextNode || effectiveCompose is LeafNode) &&
            remainingFigmaCount <= compose.reservedFigmaSlots &&
            matchAfterSkippingCompose.isCompatibleWithoutConflict &&
            matchAfterSkippingCompose >= currentMatch
        // If skipping composeNode creates a uniquely stronger match—or an optional node conflicts or
        // would starve following required siblings—advance Compose only.
        if (isBetterNeighbor(matchAfterSkippingCompose, currentMatch, matchAfterSkippingFigma) ||
            yieldsSlotToRequiredSibling ||
            (effectiveCompose.isOptional && !currentMatch.isCompatibleWithoutConflict &&
                !isCompatibleGenericOptionalContainer(effectiveFigma, effectiveCompose, currentMatch, matchHints))
        ) {
            steps.add(unmatchedComposeStep(effectiveCompose))
            return 0
        }

        appendStepsForCurrentPosition(
            steps = steps,
            figma = effectiveFigma,
            compose = effectiveCompose,
            match = currentMatch,
            nextFigma = nextFigma,
            nextCompose = nextCompose,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent
        )
        return 1
    }

    /**
     * Returns the children of [composeNode] when they should be aligned one by one with the design
     * siblings starting at [figmaIndex], instead of the container being paired with one design node.
     * For example, `Column { Row(); LazyColumn() }` against design siblings `Week header` and
     * `Week page`: the row pairs with the header and the list with the page.
     *
     * This holds when all of the following are true:
     * - [composeNode] is a layout container without styling, such as a plain `Column`, `Row` or `Box`.
     * - It has at least two visible children, each a plain node, and enough design siblings remain.
     * - Each child can be paired with the design sibling at its position without a conflict.
     * - The children's scores add up to more than the container's score against the first sibling.
     * - [nextCompose] does not fit one of those later design siblings better than the child does.
     *
     * The container's padding moves to the children it insets (see [withParentPadding]). Its
     * spacing is not compared.
     *
     * @param figma Design siblings.
     * @param figmaIndex Index of the design sibling the container would pair with.
     * @param composeNode Compose node at the head of the queue.
     * @param nextCompose Compose sibling after [composeNode], if any.
     * @param matchHints Hints used to fold wrappers.
     * @param isTopAppBarParent Whether the parent is a top app bar.
     * @return The children to align in place of [composeNode], or `null` to keep the container whole.
     */
    private fun childrenSpreadOverSiblings(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        composeNode: LayoutNode,
        nextCompose: LayoutNode?,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): List<LayoutNode>? {
        if (composeNode !is ContainerNode || composeNode.role != ContainerRole.LAYOUT) return null
        if (!composeNode.style.drawsNothing || composeNode.isOverlay || composeNode.isScrollable) return null
        val children = filterVisualComposeNodes(composeNode.children)
        if (children.size < 2 || figmaIndex + children.size > figma.size) return null
        if (children.any { it is ChoiceNode || it is RepeatNode || it.isOptional }) return null
        val hasPadding = !composeNode.padding.isAbsentOrZero()
        if (hasPadding && children.any { it !is ContainerNode }) return null

        var childrenScore = 0
        for ((offset, child) in children.withIndex()) {
            val (design, compose) = preparePair(figma[figmaIndex + offset], child, matchHints, isTopAppBarParent)
            val evidence = comparePreparedSiblings(design, compose, matchHints)
            if (evidence == SiblingMatchEvidence.INCOMPATIBLE_TYPES) return null
            if (design is ContainerNode && compose is ContainerNode &&
                isUnmatchedContainerConflict(design, compose, evidence)
            ) {
                return null
            }
            val childScore = scorer.scoreNodePair(design, compose)
            childrenScore += childScore
            // The next Compose sibling may be the real partner of a later design sibling.
            if (offset > 0 && nextCompose != null) {
                val (nextDesign, next) = preparePair(figma[figmaIndex + offset], nextCompose, matchHints, isTopAppBarParent)
                if (comparePreparedSiblings(nextDesign, next, matchHints).isCompatibleWithoutConflict &&
                    scorer.scoreNodePair(nextDesign, next) >= childScore
                ) {
                    return null
                }
            }
        }
        val (design, whole) = preparePair(figma[figmaIndex], composeNode, matchHints, isTopAppBarParent)
        if (childrenScore <= scorer.scoreNodePair(design, whole)) return null
        if (!hasPadding) return children
        return children.mapIndexed { index, child ->
            withParentPadding(child as ContainerNode, composeNode, isFirst = index == 0, isLast = index == children.lastIndex)
        }
    }

    /**
     * Adds the padding of an opened [parent] to the edges of [child] that it insets. In a `Column`,
     * the start and end padding inset every child, the top padding only the first and the bottom
     * padding only the last; a `Row` swaps the axes, and a `Box` insets every child on every edge.
     * For example, `Column(Modifier.padding(horizontal = 8.dp)) { Row(); Pager() }` gives both
     * children 8dp more at the start and end. Unknown parent padding makes the child's padding unknown.
     *
     * @param child Child of [parent] that will be aligned on its own.
     * @param parent Opened container.
     * @param isFirst Whether [child] is the first visible child.
     * @param isLast Whether [child] is the last visible child.
     * @return [child] with the inherited padding added.
     */
    private fun withParentPadding(child: ContainerNode, parent: ContainerNode, isFirst: Boolean, isLast: Boolean): ContainerNode {
        val padding = parent.padding as? IrValue.Known
            ?: return child.copy(padding = parent.padding as? IrValue.Unknown ?: IrValue.Unknown("Parent padding is unknown"))
        val direction = parent.direction.knownValue()
        val insetEdges = PaddingEdge.entries.filter { edge ->
            val isHorizontalEdge = edge == PaddingEdge.START || edge == PaddingEdge.END
            val isLeadingEdge = edge == PaddingEdge.START || edge == PaddingEdge.TOP
            // An edge on the layout axis only insets the first or last child.
            val isOnLayoutAxis = when (direction) {
                LayoutDirection.VERTICAL -> !isHorizontalEdge
                LayoutDirection.HORIZONTAL -> isHorizontalEdge
                else -> false
            }
            !isOnLayoutAxis || (isLeadingEdge && isFirst) || (!isLeadingEdge && isLast)
        }
        val inherited = insetEdges.fold(PaddingValues()) { total, edge ->
            val withLiteral = total.withContribution(edge, IrValue.Known(DimensionValue.Literal(padding.value.baseLiteralDp(edge))))
            padding.value.contributions[edge].orEmpty().fold(withLiteral) { acc, term -> acc.withContribution(edge, term) }
        }
        val combined = when (val own = child.padding) {
            is IrValue.Known -> IrValue.Known(own.value + inherited)
            IrValue.Absent -> IrValue.Known(inherited)
            is IrValue.Unknown -> own
        }
        return child.copy(padding = combined)
    }

    /** Folds single-child wrappers on both sides, as [compareCandidates] does, and returns the pair. */
    private fun preparePair(
        figma: LayoutNode,
        compose: LayoutNode,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Pair<LayoutNode, LayoutNode> {
        val effectiveCompose = foldSingleChildComposeContainer(
            compose = compose,
            figma = figma,
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        )
        return unwrapOrFoldFigmaWrapper(figma, effectiveCompose, matchHints) to effectiveCompose
    }

    /**
     * Allows a generic Compose container inside a `ChoiceNode` or conditional guard (such as a `Box`
     * or `IconButton` wrapping an icon) to remain aligned with a descriptive Figma container name
     * (such as `Button - Back to Home`) when neither side carries conflicting known texts or
     * incompatible leaf kinds.
     *
     * @param figma Candidate Figma sibling after wrapper normalization.
     * @param compose Candidate Compose sibling after Compose folding.
     * @param match Current [SiblingMatchEvidence] between [figma] and [compose].
     * @param matchHints Design section hints for checking single-leaf compatibility.
     * @return `true` when both represent compatible unnamed/descriptive icon/layout containers.
     */
    private fun isCompatibleGenericOptionalContainer(
        figma: LayoutNode,
        compose: LayoutNode,
        match: SiblingMatchEvidence,
        matchHints: LayoutMatchHints
    ): Boolean {
        if (match != SiblingMatchEvidence.SEMANTIC_CONFLICT) return false
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        if (compose.name.isNullOrBlank() || compose.role !in GENERIC_AND_SURFACE_ROLES) return false
        if (isUnmatchedContainerConflict(figma, compose, match)) return false
        val figmaTexts = scorer.collectSubtreeSignals(listOf(figma)).texts
        val composeTexts = scorer.collectSubtreeSignals(listOf(compose)).texts
        if (figmaTexts.isNotEmpty() && composeTexts.isNotEmpty() &&
            scorer.countSharedKnownTexts(figma, compose) == 0
        ) {
            return false
        }
        val composeChildren = filterVisualComposeNodes(compose.children)
        if (figma.children.size == 1 && composeChildren.size == 1) {
            val composeChild = composeChildren.single()
            if (composeChild is LeafNode) {
                val figmaChild = unwrapUnstyledFigmaLeafWrapper(figma.children.single(), composeChild, matchHints)
                if (figmaChild is LeafNode && !scorer.isStructurallyCompatible(figmaChild, composeChild)) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Emits the step(s) for `(figma, compose)`, using the following pair or list ends as replacement
     * evidence while blocking blind `MatchedPair` cascades between conflicting containers with zero overlap.
     */
    private fun appendStepsForCurrentPosition(
        steps: MutableList<ChildAlignmentStep>,
        figma: LayoutNode,
        compose: LayoutNode,
        match: SiblingMatchEvidence,
        nextFigma: LayoutNode?,
        nextCompose: LayoutNode?,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ) {
        if (figma is ContainerNode && compose is ContainerNode) {
            // Incompatible or semantically conflicting containers without overlap must not descend together.
            if (match == SiblingMatchEvidence.INCOMPATIBLE_TYPES || isUnmatchedContainerConflict(figma, compose, match)) {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
                return
            }
        }

        when {
            match != SiblingMatchEvidence.INCOMPATIBLE_TYPES ->
                steps.add(ChildAlignmentStep.MatchedPair(figma, compose))
            (nextFigma == null && nextCompose == null) ||
                compareCandidates(nextFigma, nextCompose, matchHints, isTopAppBarParent).isCompatibleWithoutConflict ->
                steps.add(ChildAlignmentStep.TypeMismatch(figma, compose))
            else -> {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
            }
        }
    }

    /**
     * Rejects pairing two conflicting containers when they lack semantic overlap and either
     * carry distinct non-generic names or differ substantially in child count. Allows direction-compatible
     * Compose `Lazy*` list containers carrying a `RepeatNode` (or matching child count delta) to pair
     * with named Figma list sections even when static text is unavailable.
     *
     * @param figma Candidate Figma [ContainerNode].
     * @param compose Candidate Compose [ContainerNode] with compatible direction.
     * @param match Current [SiblingMatchEvidence] between [figma] and [compose].
     * @return `true` when the container pairing must be rejected as an unmatched conflict.
     */
    private fun isUnmatchedContainerConflict(
        figma: ContainerNode,
        compose: ContainerNode,
        match: SiblingMatchEvidence
    ): Boolean {
        if (match != SiblingMatchEvidence.SEMANTIC_CONFLICT) return false
        if (scorer.hasContainerMatchEvidence(figma, compose)) return false
        if (compose.role in LAZY_ROLES) {
            val hasRepeat = compose.children.any { it is RepeatNode }
            return !hasRepeat && abs(figma.children.size - compose.children.size) > MAX_GENERIC_CONTAINER_CHILD_DELTA
        }
        // Material surfaces (Card/Surface/IconButton) carry no layer name of their own, like Row/Box.
        if (compose.role !in GENERIC_AND_SURFACE_ROLES) return true
        // A loop such as `Row { repeat(totalSteps) { Box(...) } }` emits any number of children, so its
        // single RepeatNode cannot be compared by child count. The repeat matcher checks the items instead.
        if (compose.children.any { it is RepeatNode }) return false
        // Generic Compose containers (e.g. Row) can still pair if their child counts are close.
        return abs(figma.children.size - compose.children.size) > MAX_GENERIC_CONTAINER_CHILD_DELTA
    }

    /**
     * Compares two nullable neighbor nodes, returning `INCOMPATIBLE_TYPES` when either side is absent.
     */
    private fun compareCandidates(
        figma: LayoutNode?,
        compose: LayoutNode?,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): SiblingMatchEvidence {
        if (figma == null || compose == null) return SiblingMatchEvidence.INCOMPATIBLE_TYPES
        val effectiveCompose = foldSingleChildComposeContainer(
            compose = compose,
            figma = figma,
            matchHints = matchHints,
            isTopAppBarSlot = isTopAppBarParent
        )
        return comparePreparedSiblings(unwrapOrFoldFigmaWrapper(figma, effectiveCompose, matchHints), effectiveCompose, matchHints)
    }

    /** Retains a pair with different directions when its ordered content identifies the same component. */
    private fun comparePreparedSiblings(
        figma: LayoutNode,
        compose: LayoutNode,
        hints: LayoutMatchHints
    ): SiblingMatchEvidence {
        val evidence = scorer.compareSiblings(figma, compose, hints.compose)
        if (evidence != SiblingMatchEvidence.INCOMPATIBLE_TYPES) return evidence
        if (figma !is ContainerNode || compose !is ContainerNode) return evidence
        if (matchesContentAcrossDirections(figma, compose, hints)) return SiblingMatchEvidence.ORDERED_CONTENT_MATCH
        return evidence
    }

    /** Requires a fixed text label and a compatible graphic in the same child order. */
    private fun matchesContentAcrossDirections(figma: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): Boolean {
        val designDirection = figma.direction.knownValue() ?: return false
        val composeDirection = compose.direction.knownValue() ?: return false
        if (designDirection == composeDirection || designDirection == LayoutDirection.STACK ||
            composeDirection == LayoutDirection.STACK
        ) return false
        val designChildren = figma.children
        val composeChildren = filterVisualComposeNodes(compose.children)
        if (designChildren.size != composeChildren.size || designChildren.size !in 2..MAX_DIRECTION_MATCH_CHILDREN) return false

        var matchesLabel = false
        var matchesGraphic = false
        for (index in designChildren.indices) {
            val actual = composeChildren[index]
            val expected = unwrapUnstyledFigmaLeafWrapper(designChildren[index], actual, hints)
            if (expected is TextNode && actual is TextNode && scorer.hasSharedTemplatePrefix(expected, actual, hints.compose)) {
                matchesLabel = true
            } else if (expected is LeafNode && actual is LeafNode && scorer.isStructurallyCompatible(expected, actual)) {
                matchesGraphic = true
            } else if (!scorer.compareSiblings(expected, actual, hints.compose).isCompatibleWithoutConflict) return false
        }
        return matchesLabel && matchesGraphic
    }

    /**
     * Returns `true` when [candidate] provides uniquely stronger alignment evidence than both
     * [current] and [other], ensuring type-only matches only shift away from incompatible pairs.
     */
    private fun isBetterNeighbor(
        candidate: SiblingMatchEvidence,
        current: SiblingMatchEvidence,
        other: SiblingMatchEvidence
    ): Boolean {
        val canRealign = candidate.hasSemanticMatch ||
            (current == SiblingMatchEvidence.INCOMPATIBLE_TYPES && candidate == SiblingMatchEvidence.TYPE_ONLY)
        return canRealign && candidate > maxOf(current, other)
    }

    /**
     * Tracks unconsumed Compose siblings and their reserved trailing Figma slots as selected choice branches splice in.
     */
    private class ComposeSiblings(children: List<LayoutNode>) {
        private val pending = ArrayDeque<LayoutNode>()
        private val required = ArrayDeque<RequiredSibling>()

        var reservedFigmaSlots: Long = 0
            private set

        init {
            prepend(children)
        }

        /** Returns the next unconsumed Compose sibling without removing it, or `null` if empty. */
        fun firstOrNull(): LayoutNode? = pending.firstOrNull()

        /** Returns the second unconsumed Compose sibling for 1-element lookahead, or `null` if unavailable. */
        fun nextOrNull(): LayoutNode? = pending.getOrNull(1)

        /** Returns the earliest required (non-optional) sibling remaining in the queue, or `null` if none. */
        fun firstRequiredOrNull(): LayoutNode? = required.firstOrNull()?.node

        /** Returns up to [count] leading unconsumed siblings for choice branch lookahead. */
        fun leadingNodes(count: Int): List<LayoutNode> = pending.take(count)

        /**
         * Splices [nodes] to the front of the queue in source order and adds their minimum required Figma slots.
         */
        fun prepend(nodes: List<LayoutNode>) {
            // Iterate backwards with addFirst so nodes keep their original source order at the head of pending.
            val iterator = nodes.listIterator(nodes.size)
            while (iterator.hasPrevious()) {
                val node = iterator.previous()
                pending.addFirst(node)
                if (!node.isOptional) {
                    val slots = RepeatNodeMatcher.minimumRequiredSlots(node)
                    required.addFirst(RequiredSibling(node, slots))
                    reservedFigmaSlots += slots
                }
            }
        }

        /**
         * Consumes and returns the leading sibling, subtracting its contribution from [reservedFigmaSlots].
         */
        fun removeFirst(): LayoutNode {
            val node = pending.removeFirst()
            if (!node.isOptional) reservedFigmaSlots -= required.removeFirst().slots
            return node
        }

        /**
         * A Compose sibling that must be matched, with the number of design slots it needs.
         */
        private data class RequiredSibling(val node: LayoutNode, val slots: Long)
    }

    /**
     * A possible overlay pair with its similarity score.
     */
    private data class OverlayPairCandidate(
        val figmaIndex: Int,
        val composeIndex: Int,
        val score: Int
    )

    /**
     * The chosen overlay pair and the siblings left unmatched.
     */
    private data class ResolvedOverlayPair(
        val targetFigma: LayoutNode,
        val targetCompose: LayoutNode,
        val unmatchedSiblings: List<LayoutNode>
    )

    private companion object {
        private const val MAX_GENERIC_CONTAINER_CHILD_DELTA: Int = 2
        /** Depth and count limits for the always-shown texts read in a gap container. */
        private const val MAX_GAP_TEXT_DEPTH: Int = 8
        private const val MAX_GAP_TEXTS: Int = 32
        private const val MAX_DIRECTION_MATCH_CHILDREN: Int = 4
        private const val MAX_OVERLAY_CHOICE_EXPANSIONS: Int = 32
        private const val ARGB_HEX_LENGTH: Int = 8
        private const val OPAQUE_ALPHA_BYTE: Int = 0xFF

        /** Roles of containers that carry no layer name of their own, such as a row, card or icon button. */
        private val GENERIC_AND_SURFACE_ROLES: Set<ContainerRole> =
            setOf(ContainerRole.LAYOUT, ContainerRole.SURFACE, ContainerRole.ICON_BUTTON)

        /** Roles of lazy lists and grids, whose child count depends on their items. */
        private val LAZY_ROLES: Set<ContainerRole> = setOf(ContainerRole.LAZY_LIST, ContainerRole.LAZY_GRID)
    }
}
