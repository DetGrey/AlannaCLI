package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import java.util.Locale
import java.util.RandomAccess

/**
 * Deterministic z-order sibling aligner for non-AutoLayout Figma frames (`direction` is `Unknown`)
 * (A.21 Rule 5, NFR-06, NFR-07).
 *
 * Executes four top-down steps:
 * - **Step A:** Expand [ChoiceNode]s and unwrap multi-section or better-matching Compose wrappers.
 * - **Step B:** Greedily pair concrete siblings by descending score, then match [RepeatNode]s.
 * - **Step C:** Fallback-unwrap leftover single-section Compose wrappers against unmatched Figma siblings.
 * - **Step D:** Collect all steps deterministically in Compose order, followed by unmatched Figma nodes.
 */
internal class UnorderedChildAligner(
    private val choiceSelector: ChoiceBranchSelector,
    private val repeatMatcher: RepeatNodeMatcher,
    private val scorer: NodeSimilarityScorer
) {

    /**
     * Aligns [figmaChildren] against [visualCompose] deterministically across z-order layer ordering
     * and records whether any Compose wrapper containers were unwrapped.
     *
     * @param figmaChildren Ordered visible children from a Figma frame lacking Auto Layout.
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves already removed.
     * @return [ChildAlignmentResult] containing ordered alignment steps and wrapper-unwrapping metadata.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        isTopAppBarParent: Boolean = false
    ): ChildAlignmentResult {
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()

        // Step A: Expand ChoiceNodes and pre-unwrap qualifying Compose wrappers (up to depth 2).
        val expandedCompose = expandUnorderedChoices(figma, visualCompose)
        val (resolvedCompose, preUnwrapped) = unwrapMultiSectionWrappers(expandedCompose, figma, depth = 0, matchHints)
        var didUnwrap = preUnwrapped

        val matchedFigma = BooleanArray(figma.size)
        val matchedStepsByComposeIndex = arrayOfNulls<ChildAlignmentStep>(resolvedCompose.size)

        // Step B: Pair concrete siblings greedily by score, then pair RepeatNodes.
        pairConcreteAndRepeatNodes(
            figma = figma,
            compose = resolvedCompose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent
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
     * position-independent sibling matching so non-AutoLayout frames do not lock choices to `figma[0]` (RC-22),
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
     */
    private fun unwrapMultiSectionWrappers(
        nodes: List<LayoutNode>,
        figma: List<LayoutNode>,
        depth: Int,
        matchHints: LayoutMatchHints
    ): Pair<List<LayoutNode>, Boolean> {
        if (depth >= MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH || figma.size < 2) {
            return nodes to false
        }
        var anyUnwrapped = false
        val result = mutableListOf<LayoutNode>()
        for (node in nodes) {
            if (node is ContainerNode && shouldPreUnwrapMultiSectionWrapper(node, figma, depth, matchHints)) {
                anyUnwrapped = true
                val innerVisual = expandUnorderedChoices(figma, filterVisualComposeNodes(node.children))
                val (deeplyUnwrapped, _) = unwrapMultiSectionWrappers(innerVisual, figma, depth + 1, matchHints)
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
     * Figma siblings.
     */
    private fun shouldPreUnwrapMultiSectionWrapper(
        wrapper: ContainerNode,
        figma: List<LayoutNode>,
        depth: Int,
        matchHints: LayoutMatchHints
    ): Boolean {
        val wrapperName = wrapper.name?.trim()?.lowercase(Locale.ROOT)
        // Never unwrap a named domain component when a Figma sibling carries that same non-generic name.
        val hasDirectNonGenericLabelMatch = wrapperName != null &&
            wrapperName !in GENERIC_COMPOSE_CONTAINER_NAMES &&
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
        return matchedIndices.size >= 2
    }

    /**
     * Returns `true` when [wrapper] is a generic container whose best match in [figma] belongs to one
     * of its inner container children (either as a single-child shell or a multi-child wrapper such as
     * `Column { Row(...); LazyVerticalStaggeredGrid(...) }` stealing `Top Navigation`'s match) (RC-19).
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
        if (wrapperName != null && wrapperName !in GENERIC_COMPOSE_CONTAINER_NAMES) return false
        val innerContainers = innerVisual.filterIsInstance<ContainerNode>()
        if (innerContainers.isEmpty()) return false

        // Single-child generic shell: unwrap when the sole inner container beats the wrapper on any Figma sibling.
        val singleInner = innerContainers.singleOrNull()
        if (singleInner != null && innerVisual.size == 1) {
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
     */
    private fun pairConcreteAndRepeatNodes(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchedStepsByComposeIndex: Array<ChildAlignmentStep?>,
        matchHints: LayoutMatchHints,
        isTopAppBarParent: Boolean
    ): Int {
        val concreteMatches = pairConcreteNodes(
            figma = figma,
            compose = compose,
            matchedFigma = matchedFigma,
            matchedStepsByComposeIndex = matchedStepsByComposeIndex,
            matchHints = matchHints,
            isTopAppBarParent = isTopAppBarParent
        )
        val repeatMatches = pairRepeatNodes(figma, compose, matchedFigma, matchedStepsByComposeIndex, matchHints)
        return concreteMatches + repeatMatches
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
        isTopAppBarParent: Boolean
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
                val score = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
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
                // MatchedPair delegates the RepeatNode against figmaContainer.children in IRConformanceDiffVisitor.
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
     * against [repeat]'s template, preventing flat-sibling fallback from swallowing unrelated sections (RC-14).
     */
    private fun filterQualifyingRepeatGroups(
        repeat: RepeatNode,
        rawGroups: List<List<LayoutNode>>
    ): RepeatMatchResult {
        if (rawGroups.isEmpty()) return RepeatMatchResult(emptyList(), 0)
        val minScore = scorer.minimumRepeatTemplateScore(repeat.nodes)
        val qualifying = mutableListOf<List<LayoutNode>>()
        var consumed = 0
        for (group in rawGroups) {
            if (scorer.scoreRepeatTemplateGroup(group, repeat.nodes) < minScore) break
            qualifying.add(group)
            consumed += group.size
        }
        return RepeatMatchResult(qualifying, consumed)
    }

    /**
     * Finds the unmatched multi-child Figma container whose children achieve the highest average
     * template similarity score for [repeat], requiring at least two and at least 50% matched
     * children (RC-14).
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

        val minScore = scorer.minimumRepeatTemplateScore(repeat.nodes)
        var totalGroupScore = 0
        for (group in match.matchedGroups) {
            val groupScore = scorer.scoreRepeatTemplateGroup(group, repeat.nodes)
            if (groupScore < minScore) return null
            totalGroupScore += groupScore
        }

        val averageScoreScaled = (totalGroupScore * 100) / match.matchedGroups.size
        return WrappedRepeatCandidate(
            figmaIndex = figmaIndex,
            averageScoreScaled = averageScoreScaled,
            matchedGroupCount = match.matchedGroups.size
        )
    }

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
        if (remainingDepth <= 0 || matchedFigma.all { it }) return null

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
            isTopAppBarParent = isTopAppBarParent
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

    private data class UnorderedPairCandidate(
        val figmaIndex: Int,
        val composeIndex: Int,
        val score: Int
    )

    private companion object {
        private const val MAX_UNORDERED_CHOICE_EXPANSIONS: Int = 32
        private const val MAX_UNORDERED_WRAPPER_UNWRAP_DEPTH: Int = 2
    }
}
