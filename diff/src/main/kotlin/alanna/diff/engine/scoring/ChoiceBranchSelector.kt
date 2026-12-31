package alanna.diff.engine.scoring

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.matchesInAnyTheme
import alanna.diff.shared.filledFieldTextColumn
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isDividerNode
import alanna.diff.shared.isPureDividerWrapper
import alanna.diff.shared.isTextFieldChoice

/**
 * Deterministically selects the best-matching [ChoiceBranch] from a [ChoiceNode] against
 * the concrete Figma IR tree (NFR-06, NFR-07).
 *
 * Supports branches containing 0 (empty alternative), 1, or multiple ordered [LayoutNode]s,
 * as well as optional choices (`ChoiceNode.isOptional == true`). Uses bounded subtree content
 * overlap from [NodeSimilarityScorer] as a deterministic tie-breaker when non-empty branches
 * score identically on leading positions, falling back to declaration order on exact ties.
 */
class ChoiceBranchSelector(
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) {

    /**
     * Selects the best branch when [choice] is matched directly against a single target [figmaNode]
     * without surrounding siblings (e.g. at the tree root, inside a repeat item template, or inside
     * a nested single-node choice branch).
     *
     * @param figmaNode Target Figma IR node to compare each branch against.
     * @param choice [ChoiceNode] from Compose IR.
     * @return The winning [ChoiceBranch] (or an empty branch if `choice.branches` is empty).
     */
    fun selectForSingleNode(
        figmaNode: LayoutNode,
        choice: ChoiceNode
    ): ChoiceBranch = selectBestBranch(
        choice = choice,
        figmaWindow = listOf(figmaNode)
    ) { branch ->
        scoreSingleNodeBranch(figmaNode, branch)
    }

    /**
     * Selects the best branch when [choice] appears inside a container's child list.
     *
     * Evaluates each candidate branch spliced together with [followingCompose] siblings against
     * [remainingFigma] so empty branches (`nodes = []`) win cleanly whenever the remaining
     * siblings align directly with the current Figma position.
     *
     * @param choice The [ChoiceNode] encountered at the current Compose child index.
     * @param followingCompose Compose sibling nodes declared immediately after [choice].
     * @param remainingFigma Unconsumed Figma sibling nodes starting at the current Figma child index.
     * @param hints Compose hints holding the fixed words of text templates.
     * @return The winning [ChoiceBranch] whose nodes will be spliced into the container traversal.
     */
    fun selectInContainer(
        choice: ChoiceNode,
        followingCompose: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hints: ComposeMatchHints = ComposeMatchHints.EMPTY
    ): ChoiceBranch {
        val lookaheadSiblings = followingCompose.take(LOOKAHEAD_SIBLING_WINDOW)
        val figmaWindow = remainingFigma.take(MAX_COMPARISON_WINDOW)
        filledFieldBranch(choice, remainingFigma.firstOrNull())?.let { return it }
        val candidates = candidateBranches(choice)
        val hasEmptyAlternative = candidates.any { it.nodes.isEmpty() }
        return selectBestBranch(
            candidates = candidates,
            figmaWindow = figmaWindow
        ) { branch ->
            scoreContainerBranch(branch, lookaheadSiblings, remainingFigma, hasEmptyAlternative, hints)
        }
    }

    /**
     * Returns the filled branch of a text field when [design] shows both a label and a value. The texts alone can
     * point to the empty branch, because its placeholder may have the same words as the design's label.
     */
    private fun filledFieldBranch(choice: ChoiceNode, design: LayoutNode?): ChoiceBranch? {
        if (design !is ContainerNode || !isTextFieldChoice(choice)) return null
        return choice.branches.first().takeIf { filledFieldTextColumn(design) != null }
    }

    /**
     * Replaces each [ChoiceNode] in [visualCompose] with the nodes of the branch that fits [figma] best, for a
     * container whose children are not paired in order. The position of a design child does not count, so the
     * choice is not tied to the first design child, and a large subtree cannot win over a small overlay.
     * Residual `Spacer` leaves in the chosen branch are left out.
     *
     * Example: `[if (loading) Spinner() else Card(), Button()]` becomes `[Card(), Button()]` when the design
     * shows the card.
     *
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves removed.
     * @param figma Visible direct children of the Figma container.
     * @param maxExpansions Highest number of choices to replace. Later choices are kept as they are.
     * @return Compose siblings in source order with the choices replaced.
     */
    internal fun expandInUnorderedOrOverlayContainer(
        visualCompose: List<LayoutNode>,
        figma: List<LayoutNode>,
        maxExpansions: Int
    ): List<LayoutNode> {
        val expanded = mutableListOf<LayoutNode>()
        val queue = ArrayDeque(visualCompose)
        var expansions = 0
        while (queue.isNotEmpty()) {
            val head = queue.removeFirst()
            if (head is ChoiceNode && expansions < maxExpansions) {
                expansions++
                val branch = selectInUnorderedOrOverlayContainer(head, figma)
                // Added at the front, so the branch keeps its source order and nested choices are replaced first.
                queue.addAll(0, filterVisualComposeNodes(branch.nodes))
            } else {
                expanded.add(head)
            }
        }
        return expanded
    }

    /**
     * Selects the best branch of [choice] inside unordered (non-AutoLayout) or hybrid overlay
     * containers without anchoring to `figma[0]`, scanning each direct Figma sibling with its own
     * signal budget so large siblings cannot starve smaller overlays or trailing nodes.
     *
     * @param choice [ChoiceNode] whose branches are being evaluated.
     * @param figmaSiblings Visible direct children of the enclosing Figma container.
     * @return The winning [ChoiceBranch] (or an empty branch if `choice.branches` is empty).
     */
    internal fun selectInUnorderedOrOverlayContainer(
        choice: ChoiceNode,
        figmaSiblings: List<LayoutNode>
    ): ChoiceBranch {
        val candidates = candidateBranches(choice)
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())

        val hasEmptyAlternative = candidates.any { it.nodes.isEmpty() }
        val hasCompetingContentBranch = candidates.any { containsVisualContent(it.nodes) }
        val perChildSignals = figmaSiblings.map { collectSubtreeSignals(listOf(it)) }

        return highestScoring(candidates) { branch ->
            scoreUnorderedOrOverlayBranch(
                branch, figmaSiblings, perChildSignals, hasEmptyAlternative, hasCompetingContentBranch
            )
        }
    }

    /**
     * Scores a candidate [branch] across all [figmaSiblings] using direct unordered node scores and
     * per-sibling bounded subtree overlap, penalizing non-matching optional branches below `0` so
     * an empty alternative wins cleanly when no Figma sibling corresponds to the branch.
     *
     * @param branch Candidate [ChoiceBranch] under evaluation.
     * @param figmaSiblings Visible direct children of the Figma container.
     * @param perChildSignals Independently extracted [SubtreeSignals] per sibling.
     * @param hasEmptyAlternative True when [ChoiceNode] also permits rendering zero nodes.
     * @param hasCompetingContentBranch True when another branch in the same choice has texts, icons, or images.
     * @return Deterministic integer score for ranking [branch].
     */
    private fun scoreUnorderedOrOverlayBranch(
        branch: ChoiceBranch,
        figmaSiblings: List<LayoutNode>,
        perChildSignals: List<SubtreeSignals>,
        hasEmptyAlternative: Boolean,
        hasCompetingContentBranch: Boolean
    ): Int {
        if (branch.nodes.isEmpty()) return 0
        val semanticOverlap = branch.nodes.sumOf { branchNode ->
            perChildSignals.maxOfOrNull { figmaSignals ->
                scoreSemanticSubtreeOverlap(listOf(branchNode), figmaSignals)
            } ?: 0
        }
        val directBest = branch.nodes.sumOf { branchNode ->
            figmaSiblings.maxOfOrNull { figmaNode -> scorer.scoreForUnorderedMatch(figmaNode, branchNode) } ?: 0
        }
        // A container that pairs directly with a design sibling is related, e.g. an empty
        // `Box(Modifier.border(...))` read as the design's ring ellipse.
        if (hasEmptyAlternative && branch.nodes.all { it is ContainerNode } && semanticOverlap <= 0 && directBest <= 0) {
            return UNRELATED_OPTIONAL_CONTAINER_SCORE
        }
        val overlap = branch.nodes.sumOf { branchNode ->
            perChildSignals.maxOfOrNull { figmaSignals ->
                scoreSubtreeOverlap(listOf(branchNode), figmaSignals)
            } ?: 0
        }
        val total = directBest + overlap + loadingBranchPenalty(branch, figmaSiblings, hasCompetingContentBranch)
        return if (hasEmptyAlternative && total <= 0) EMPTY_SINGLE_NODE_BRANCH_SCORE else total
    }

    /**
     * Evaluates all candidate branches of [choice] using [scoreBranch] and selects the highest-scoring
     * branch, resolving ties deterministically via bounded subtree overlap against [figmaWindow].
     */
    private inline fun selectBestBranch(
        choice: ChoiceNode,
        figmaWindow: List<LayoutNode>,
        scoreBranch: (ChoiceBranch) -> Int
    ): ChoiceBranch = selectBestBranch(candidateBranches(choice), figmaWindow, scoreBranch)

    private inline fun selectBestBranch(
        candidates: List<ChoiceBranch>,
        figmaWindow: List<LayoutNode>,
        scoreBranch: (ChoiceBranch) -> Int
    ): ChoiceBranch {
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())
        val hasCompetingContentBranch = candidates.any { containsVisualContent(it.nodes) }

        return highestScoring(candidates, { branch, best -> breaksTieBySubtreeOverlap(branch, best, figmaWindow) }) { branch ->
            scoreBranch(branch) + loadingBranchPenalty(
                branch = branch,
                figmaWindow = figmaWindow,
                hasCompetingContentBranch = hasCompetingContentBranch,
                contentTarget = figmaWindow.take(branch.nodes.size)
            )
        }
    }

    /**
     * Returns the branch in [candidates] with the highest score. Between equal scores the first declared branch
     * wins, unless [breaksTie] prefers the later one.
     *
     * @param candidates Branches to choose from, at least one.
     * @param breaksTie Whether a later branch replaces the best one so far when both score the same.
     * @param score Score of one branch.
     */
    private inline fun highestScoring(
        candidates: List<ChoiceBranch>,
        breaksTie: (ChoiceBranch, ChoiceBranch) -> Boolean = { _, _ -> false },
        score: (ChoiceBranch) -> Int
    ): ChoiceBranch {
        var best = candidates.first()
        var bestScore = score(best)
        for (index in 1 until candidates.size) {
            val branch = candidates[index]
            val branchScore = score(branch)
            if (branchScore > bestScore || (branchScore == bestScore && breaksTie(branch, best))) {
                best = branch
                bestScore = branchScore
            }
        }
        return best
    }

    /**
     * Deprioritizes loading or contentless skeleton branches when the Figma target contains real
     * visual content (texts, icons, or images) and the branch has no semantic text overlap with it.
     *
     * @param contentTarget Subset of [figmaWindow] that [branch] occupies, used to avoid penalizing
     * an intentionally empty container branch when only later siblings contain visual content.
     */
    private fun loadingBranchPenalty(
        branch: ChoiceBranch,
        figmaWindow: List<LayoutNode>,
        hasCompetingContentBranch: Boolean,
        contentTarget: List<LayoutNode> = figmaWindow
    ): Int {
        if (branch.nodes.isEmpty() || figmaWindow.isEmpty()) return 0
        val figmaSignals = collectSubtreeSignals(figmaWindow)
        if (scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals) > 0) {
            return 0
        }
        if (branch.isLoading && containsVisualContent(figmaWindow)) return LOADING_BRANCH_PENALTY
        if (hasCompetingContentBranch &&
            !containsVisualContent(branch.nodes) &&
            containsVisualContent(contentTarget)
        ) {
            return CONTENTLESS_SKELETON_PENALTY
        }
        return 0
    }

    /**
     * Returns true when any node in [nodes] (within [remainingDepth] levels) is a text, icon, or image.
     */
    private fun containsVisualContent(nodes: List<LayoutNode>, remainingDepth: Int = MAX_CONTENT_SCAN_DEPTH): Boolean {
        if (remainingDepth <= 0) return false
        for (node in nodes) {
            val hasContent = when (node) {
                is TextNode -> true
                is LeafNode -> node.kind == LeafKind.ICON || node.kind == LeafKind.IMAGE || node.kind == LeafKind.CONTROL
                is ContainerNode -> containsVisualContent(node.children, remainingDepth - 1)
                is RepeatNode -> containsVisualContent(node.nodes, remainingDepth - 1)
                is ChoiceNode -> node.branches.any { containsVisualContent(it.nodes, remainingDepth - 1) }
            }
            if (hasContent) return true
        }
        return false
    }

    /**
     * Returns all declared branches with non-visual `Spacer` leaves stripped (so a spacer-only
     * fallback branch like `else Spacer(...)` acts as an empty visual alternative), plus an
     * implicit empty alternative when `choice.isOptional` is true and no empty branch exists.
     */
    private fun candidateBranches(choice: ChoiceNode): List<ChoiceBranch> {
        val visualBranches = choice.branches.map { branch ->
            val visual = filterVisualComposeNodes(branch.nodes)
            if (visual.size == branch.nodes.size) branch else branch.copy(nodes = visual)
        }
        if (!choice.isOptional || visualBranches.any { it.nodes.isEmpty() }) {
            return visualBranches
        }
        return visualBranches + ChoiceBranch(emptyList())
    }

    /**
     * Scores a branch against one design node. A branch with several nodes, e.g. an early
     * return guard, is compared with the design node's children.
     */
    private fun scoreSingleNodeBranch(figmaNode: LayoutNode, branch: ChoiceBranch): Int {
        if (branch.nodes.isEmpty()) return EMPTY_SINGLE_NODE_BRANCH_SCORE
        val baseScore = when {
            branch.nodes.size == 1 -> scorer.scoreNodePair(figmaNode, branch.nodes.single())
            // Multi-node branch (e.g. early return guard): compare against Figma container children if available
            figmaNode is ContainerNode -> scorer.scoreSequence(figmaNode.children, branch.nodes)
            else -> scorer.scoreNodePair(figmaNode, branch.nodes.first())
        }
        val figmaSignals = collectSubtreeSignals(listOf(figmaNode))
        return baseScore + scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals)
    }

    /**
     * Scores a branch against the next design siblings. A branch of containers only wins over
     * an empty alternative when there is genuine semantic evidence against the front design node
     * (beyond generic container/type overlap), and not when the next required Compose sibling fits
     * the front design node strictly better.
     */
    private fun scoreContainerBranch(
        branch: ChoiceBranch,
        lookaheadSiblings: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hasEmptyAlternative: Boolean,
        hints: ComposeMatchHints
    ): Int {
        if (hasEmptyAlternative && isUnrelatedOptionalBranch(branch, lookaheadSiblings, remainingFigma, hints)) {
            return UNRELATED_OPTIONAL_CONTAINER_SCORE
        }
        val branchNodes = repeatLoopItem(branch.nodes, lookaheadSiblings, remainingFigma)
        val spliced = branchNodes.take(MAX_COMPARISON_WINDOW) + lookaheadSiblings
        val windowSize = maxOf(spliced.size, remainingFigma.size)
            .coerceAtMost(MAX_COMPARISON_WINDOW)
        val sequenceScore = scorer.scoreSequence(remainingFigma, spliced, maxWindow = windowSize)
        if (hasEmptyAlternative) return sequenceScore
        val figmaSignals = collectSubtreeSignals(remainingFigma.take(MAX_COMPARISON_WINDOW))
        return sequenceScore +
            scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals) * COMPETING_BRANCH_SEMANTIC_MULTIPLIER
    }

    /**
     * Writes the only loop in [nodes] out as one item for each design layer it can take, so the branch is scored
     * for all of them. `items(rows) { Row(it) }` against four design rows gives four items. Without this the loop
     * counts as one node, and a branch with four different elements would score higher.
     *
     * The branch is returned unchanged when it has no loop or several, when the loop's item has several nodes, or
     * when the loop has a known count.
     *
     * @param nodes Nodes of the branch.
     * @param lookaheadSiblings Compose siblings after the choice. Those always shown keep a design layer each.
     * @param remainingFigma Design layers left for the branch and the siblings.
     */
    private fun repeatLoopItem(
        nodes: List<LayoutNode>,
        lookaheadSiblings: List<LayoutNode>,
        remainingFigma: List<LayoutNode>
    ): List<LayoutNode> {
        val loop = nodes.singleOrNull { it is RepeatNode } as? RepeatNode ?: return nodes
        val item = loop.nodes.singleOrNull() ?: return nodes
        if (loop.count is IrValue.Known) return nodes
        val loopIndex = nodes.indexOf(loop)
        val otherNodes = nodes.size - 1 + lookaheadSiblings.count { !it.isOptional }
        val itemCount = (minOf(remainingFigma.size, MAX_COMPARISON_WINDOW) - otherNodes).coerceAtLeast(1)
        val items = List(itemCount) { index -> withContentOf(item, remainingFigma.getOrNull(loopIndex + index)) }
        return nodes.take(loopIndex) + items + nodes.drop(loopIndex + 1)
    }

    /**
     * Returns [item] with the children of its only, unstyled child when that child has the direction of [layer] and
     * [item] itself does not, e.g. `Card { Row { Text(...); Icon(...) } }` against a horizontal design card. The
     * children can then be scored against the children of [layer]. Otherwise [item] is returned unchanged.
     */
    private fun withContentOf(item: LayoutNode, layer: LayoutNode?): LayoutNode {
        if (item !is ContainerNode || layer !is ContainerNode) return item
        val inner = filterVisualComposeNodes(item.children).singleOrNull() as? ContainerNode ?: return item
        val opensToLayer = inner.style.isUnset && inner.direction == layer.direction && item.direction != layer.direction
        return if (opensToLayer) item.copy(direction = inner.direction, children = inner.children) else item
    }

    /**
     * Returns `true` when an optional [branch] of containers, e.g. a closed modal, a padded divider or a
     * selection bar, has nothing in common with the design layers it would take. Leaving it out then keeps the
     * first layer free for the next sibling.
     */
    private fun isUnrelatedOptionalBranch(
        branch: ChoiceBranch,
        lookaheadSiblings: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hints: ComposeMatchHints
    ): Boolean {
        if (branch.nodes.isEmpty() || branch.nodes.any { it !is ContainerNode }) return false
        val front = remainingFigma.firstOrNull() ?: return true
        if (branch.nodes.all { isPureDividerWrapper(it) } && !isDividerNode(front)) return true
        if (!hasContainerBranchSemanticEvidence(branch.nodes, remainingFigma, hints)) return true
        val nextRequired = lookaheadSiblings.firstOrNull { !it.isOptional }
        return nextRequired != null && fitsNextSiblingBetter(front, branch, nextRequired)
    }

    /**
     * Returns `true` when only [nextRequired] shares a text or name with the design layer [front], and it scores
     * at least as high against the layer as the optional [branch] does.
     */
    private fun fitsNextSiblingBetter(front: LayoutNode, branch: ChoiceBranch, nextRequired: LayoutNode): Boolean {
        val frontSignals = collectSubtreeSignals(listOf(front))
        return scoreSemanticSubtreeOverlap(branch.nodes, frontSignals) == 0 &&
            scoreSemanticSubtreeOverlap(listOf(nextRequired), frontSignals) > 0 &&
            scorer.scoreNodePair(front, nextRequired) >= scorer.scoreNodePair(front, branch.nodes.first())
    }

    /**
     * Checks whether any container in [branchNodes] shares name or known text signals with the
     * leading Figma nodes it would occupy, justifying its selection over an empty branch. The fixed
     * words of a template count too, e.g. `"$deals deals found"` against "4 deals found".
     */
    private fun hasContainerBranchSemanticEvidence(
        branchNodes: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hints: ComposeMatchHints
    ): Boolean {
        if (remainingFigma.isEmpty()) return false
        for (composeNode in branchNodes) {
            if (composeNode !is ContainerNode) return true
            val hasEvidence = remainingFigma.any { design ->
                design is ContainerNode && (hasContainerMatchEvidence(design, composeNode) ||
                    countTextEvidence(design, composeNode, hints) > 0)
            }
            if (hasEvidence) return true
        }
        val figmaSignals = collectSubtreeSignals(remainingFigma)
        return scoreSubtreeOverlap(branchNodes, figmaSignals) > 0
    }

    /**
     * Breaks ties deterministically between two non-empty branches using bounded descendant overlap,
     * falling back to repeat-template similarity, single-container state fit, text style and whether the design
     * shows pictures only when overlap ties.
     * Strict '>' preserves declaration-order priority when all signals are equal (NFR-06).
     */
    private fun breaksTieBySubtreeOverlap(
        candidate: ChoiceBranch,
        incumbent: ChoiceBranch,
        figmaNodes: List<LayoutNode>
    ): Boolean {
        if (candidate.nodes.isEmpty() || incumbent.nodes.isEmpty() || figmaNodes.isEmpty()) {
            return false
        }
        val figmaSignals = collectSubtreeSignals(figmaNodes)
        val candidateOverlap = scoreSubtreeOverlap(candidate.nodes, figmaSignals)
        val incumbentOverlap = scoreSubtreeOverlap(incumbent.nodes, figmaSignals)
        if (candidateOverlap != incumbentOverlap) return candidateOverlap > incumbentOverlap

        val candidateRepeat = scoreRepeatTemplateFit(candidate.nodes, figmaNodes)
        val incumbentRepeat = scoreRepeatTemplateFit(incumbent.nodes, figmaNodes)
        if (candidateRepeat != incumbentRepeat) return candidateRepeat > incumbentRepeat

        val candidateState = scoreContainerStateFit(candidate.nodes, figmaNodes)
        val incumbentState = scoreContainerStateFit(incumbent.nodes, figmaNodes)
        if (candidateState != incumbentState) return candidateState > incumbentState

        val candidateStyle = scoreTextStyleFit(candidate.nodes, figmaNodes)
        val incumbentStyle = scoreTextStyleFit(incumbent.nodes, figmaNodes)
        if (candidateStyle != incumbentStyle) return candidateStyle > incumbentStyle

        return fitsPictureOnlyDesign(candidate, figmaNodes) && !fitsPictureOnlyDesign(incumbent, figmaNodes)
    }

    /**
     * Counts how many of the colour and font weight a branch with one text shares with the design text it would take.
     * This separates branches that show the same text in two styles, e.g.
     * `if (selected) Text(label, fontWeight = FontWeight.Bold) else Text(label)`.
     */
    private fun scoreTextStyleFit(branchNodes: List<LayoutNode>, figmaNodes: List<LayoutNode>): Int {
        val text = branchNodes.singleOrNull() as? TextNode ?: return 0
        val design = figmaNodes.firstOrNull() as? TextNode ?: return 0
        val designColor = design.color.knownValue()
        val designWeight = design.fontWeight.knownValue()
        val sameColor = designColor != null && text.color.knownValue()?.matchesInAnyTheme(designColor) == true
        val sameWeight = designWeight != null && text.fontWeight.knownValue() == designWeight
        return listOf(sameColor, sameWeight).count { it }
    }

    /**
     * Returns `true` when both [branch] and the design layers it would take shown icons or images and no text.
     * For `if (label != null) TextButton { Text(label) } else IconButton { Icon(...) }`, a design layer with only
     * an icon then fits the second branch.
     */
    private fun fitsPictureOnlyDesign(branch: ChoiceBranch, figmaNodes: List<LayoutNode>): Boolean =
        holdsOnlyPictures(figmaNodes.take(branch.nodes.size)) && holdsOnlyPictures(branch.nodes)

    /** Returns `true` when [nodes] hold at least one icon or image and no text. */
    private fun holdsOnlyPictures(nodes: List<LayoutNode>): Boolean {
        var hasPicture = false
        var hasText = false
        forEachBoundedNode(nodes, MAX_CONTENT_SCAN_DEPTH, { !hasText }) { node ->
            when (node) {
                is TextNode -> hasText = true
                is LeafNode -> if (node.kind == LeafKind.ICON || node.kind == LeafKind.IMAGE) hasPicture = true
                else -> Unit
            }
        }
        return hasPicture && !hasText
    }

    /**
     * Scores how closely [RepeatNode] templates in [branchNodes] (either directly or inside a
     * single container) match the corresponding items in [figmaNodes].
     */
    private fun scoreRepeatTemplateFit(branchNodes: List<LayoutNode>, figmaNodes: List<LayoutNode>): Int {
        val (templates, figmaItems) = extractRepeatComparisonTargets(branchNodes, figmaNodes) ?: return 0
        if (templates.isEmpty() || figmaItems.isEmpty()) return 0
        val sampledItems = figmaItems.take(MAX_COMPARISON_WINDOW)
        return templates.sumOf { template ->
            sampledItems.maxOfOrNull { figmaItem -> scorer.scoreNodePair(figmaItem, template) } ?: 0
        }
    }

    private fun extractRepeatComparisonTargets(
        branchNodes: List<LayoutNode>,
        figmaNodes: List<LayoutNode>
    ): Pair<List<LayoutNode>, List<LayoutNode>>? {
        val directTemplates = branchNodes.filterIsInstance<RepeatNode>().flatMap { it.nodes }
        if (directTemplates.isNotEmpty()) return directTemplates to figmaNodes
        val composeContainer = branchNodes.singleOrNull() as? ContainerNode ?: return null
        val figmaContainer = figmaNodes.firstOrNull() as? ContainerNode ?: return null
        val nestedTemplates = composeContainer.children.filterIsInstance<RepeatNode>().flatMap { it.nodes }
        if (nestedTemplates.isEmpty()) return null
        return nestedTemplates to figmaContainer.children
    }

    /**
     * Scores how closely a single-container branch matches the leading Figma container's emptiness
     * and solid background colour, separating empty and populated states of custom controls.
     */
    private fun scoreContainerStateFit(branchNodes: List<LayoutNode>, figmaNodes: List<LayoutNode>): Int {
        val composeContainer = branchNodes.singleOrNull() as? ContainerNode ?: return 0
        val figmaContainer = figmaNodes.firstOrNull() as? ContainerNode ?: return 0
        var score = 0
        if (figmaContainer.children.isEmpty() == composeContainer.children.isEmpty()) {
            score += 1
        }
        val figmaBg = figmaContainer.style.background.knownValue() as? BackgroundStyle.Solid
        val composeBg = composeContainer.style.background.knownValue() as? BackgroundStyle.Solid
        if (figmaBg != null && composeBg != null && composeBg.color.matchesInAnyTheme(figmaBg.color)) {
            score += 1
        }
        return score
    }

    companion object {
        internal const val LOOKAHEAD_SIBLING_WINDOW: Int = 3

        /** Highest number of conditions replaced among siblings that are not paired in order. */
        internal const val MAX_OVERLAY_CHOICE_EXPANSIONS: Int = 32
        private const val MAX_COMPARISON_WINDOW: Int = 8
        private const val MAX_CONTENT_SCAN_DEPTH: Int = 8
        private const val EMPTY_SINGLE_NODE_BRANCH_SCORE: Int = -1
        private const val LOADING_BRANCH_PENALTY: Int = -500
        private const val CONTENTLESS_SKELETON_PENALTY: Int = -250
        private const val UNRELATED_OPTIONAL_CONTAINER_SCORE: Int = -1000
        private const val COMPETING_BRANCH_SEMANTIC_MULTIPLIER: Int = 2
    }
}
