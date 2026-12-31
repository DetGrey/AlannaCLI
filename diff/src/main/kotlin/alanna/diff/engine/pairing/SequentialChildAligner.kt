package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.diff.engine.folding.isNeutralInnerContainer
import alanna.diff.engine.folding.unwrapUnstyledFigmaLeafWrapper
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.SiblingMatchEvidence
import alanna.diff.engine.scoring.collectSubtreeSignals
import alanna.diff.engine.scoring.compareSiblings
import alanna.diff.engine.scoring.countSharedKnownTexts
import alanna.diff.engine.scoring.hasContainerMatchEvidence
import alanna.diff.engine.scoring.hasKnownText
import alanna.diff.engine.scoring.hasSharedTemplatePrefix
import alanna.diff.engine.scoring.hasSimilarChildCount
import alanna.diff.engine.scoring.isStructurallyCompatible
import alanna.diff.engine.scoring.namesSameComponent
import alanna.diff.shared.ChildCountRange
import alanna.diff.shared.drawsNothing
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isDividerNode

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
    private val soleContentChooser = SoleContentBranchChooser(::align)
    private val hiddenContent = HiddenContentPairing(choiceSelector, soleContentChooser)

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
     * @param context Hints and parent information.
     * @return Deterministic list of alignment steps.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext
    ): List<ChildAlignmentStep> {
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        if (figma.any { it.isOverlay }) {
            return alignHybridWithOverlays(figma, visualCompose, context)
        }
        if (visualCompose.none { it.isOverlay }) {
            return alignSequentialOnly(figma, visualCompose, context)
        }
        val (composeOverlays, composeFlow) = visualCompose.partition { it.isOverlay }
        return alignSequentialOnly(figma, composeFlow, context) +
            composeOverlays.map(::unmatchedComposeStep)
    }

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
     * Content behind a condition that looks empty is one of these flow children, see [HiddenContentPairing].
     * An open dialog or sheet is paired before the other overlays, see [pairOpenModal].
     */
    private fun alignHybridWithOverlays(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext
    ): List<ChildAlignmentStep> {
        val compose = choiceSelector.expandInUnorderedOrOverlayContainer(visualCompose, figma, ChoiceBranchSelector.MAX_OVERLAY_CHOICE_EXPANSIONS)
        val modal = pairOpenModal(figma, compose)
        val restFigma = figma.filterNot { it === modal?.scrim }
        val restCompose = compose.filterNot { it === modal?.compose }
        val overlays = OverlayPairing(context, scorer).pair(restFigma, restCompose)
        val freeCompose = restCompose.filterIndexed { index, _ -> index !in overlays.pairsByComposeIndex }
        val freeOverlays = restFigma.filterIndexed { index, node -> node.isOverlay && index !in overlays.matchedFigma }

        val content = hiddenContent.find(figma, freeCompose, visualCompose, context)
        val flowCompose = listOfNotNull(content?.compose) + freeCompose.filterNot { it.isOverlay }
        // When a screen root holds overlays alongside one single neutral flow wrapper (e.g. a
        // `Content` frame wrapping top bar + body) while Compose already emits flat flow children,
        // unwrap that single wrapper so the first Compose child does not pair with the whole wrapper.
        val flowFigma = content?.let { listOf(it.figma) }
            ?: unwrapSingleNeutralFlowContainer(figma.filterNot { it.isOverlay }, flowCompose, context.matchHints)

        return buildList {
            addAll(overlays.pairsByComposeIndex.values)
            modal?.let { context.foldPair(it.surface, it.compose) }?.let { add(ChildAlignmentStep.MatchedPair(it.figma, it.compose)) }
            addAll(alignSequentialOnly(flowFigma, flowCompose, context))
            overlays.leftoverSiblings.mapTo(this) { ChildAlignmentStep.UnmatchedFigma(it) }
            freeCompose.filter { it.isOverlay }.mapTo(this, ::unmatchedComposeStep)
            freeOverlays.mapTo(this) { ChildAlignmentStep.UnmatchedFigma(it) }
        }
    }

    /**
     * Strict sequential alignment loop for Auto Layout siblings.
     */
    private fun alignSequentialOnly(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val compose = ComposeSiblings(visualCompose)
        var figmaIndex = 0

        while (true) {
            when (val head = compose.firstOrNull() ?: break) {
                is ChoiceNode -> {
                    // Splice the winning branch's visual nodes back at the front so they align in order.
                    compose.removeFirst()
                    val selectedBranch = chooseBranch(head, compose, figma.subList(figmaIndex, figma.size), context)
                    compose.prepend(filterVisualComposeNodes(selectedBranch.nodes))
                }

                is RepeatNode -> {
                    // Reserve enough trailing Figma slots for required Compose siblings declared after the loop.
                    compose.removeFirst()
                    val loop = openTrailingLoopGroup(head, context.composeDirection)
                    val match = repeatMatcher.match(
                        repeat = loop,
                        remainingFigma = figma.subList(figmaIndex, figma.size),
                        requiredTrailingSlots = compose.reservedFigmaSlots,
                        requiredSiblings = compose.requiredNodes(),
                        matchHints = context.matchHints,
                        optionalSiblings = compose.leadingOptionalNodes()
                    )
                    steps.add(ChildAlignmentStep.MatchedRepeat(loop, match.matchedGroups))
                    figmaIndex += match.consumedFigmaCount
                }

                is LeafNode if head.isCompositeControl ->
                    figmaIndex += alignCompositeControl(figma, figmaIndex, compose, head, steps, context)

                else -> figmaIndex += alignSingleNode(figma, figmaIndex, compose, head, steps, context)
            }
        }

        // Any remaining Figma children after Compose siblings are exhausted are reported missing.
        for (index in figmaIndex until figma.size) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figma[index]))
        }
        return pairGapContainers(steps)
    }

    /**
     * Chooses the branch of [choice] that the design draws. When the condition is the last Compose child and one
     * design child is left, the whole content of the branches is compared first, see [SoleContentBranchChooser].
     *
     * @param choice Condition at the head of the queue.
     * @param following Compose siblings after [choice].
     * @param remainingFigma Design siblings without a partner.
     * @param context Hints and parent information.
     */
    private fun chooseBranch(
        choice: ChoiceNode,
        following: ComposeSiblings,
        remainingFigma: List<LayoutNode>,
        context: SiblingContext
    ): ChoiceBranch {
        val soleContentBranch = if (following.firstOrNull() == null) {
            soleContentChooser.choose(choice, remainingFigma.singleOrNull(), context)
        } else {
            null
        }
        return soleContentBranch ?: choiceSelector.selectInContainer(
            choice = choice,
            followingCompose = following.leadingNodes(ChoiceBranchSelector.LOOKAHEAD_SIBLING_WINDOW),
            remainingFigma = remainingFigma,
            hints = context.matchHints.compose
        )
    }

    /**
     * Pairs a composite control leaf (such as a date or time picker) with the leading unmatched
     * design layers while reserving trailing slots for subsequent required Compose siblings.
     */
    private fun alignCompositeControl(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        compose: ComposeSiblings,
        control: LeafNode,
        steps: MutableList<ChildAlignmentStep>,
        context: SiblingContext
    ): Int {
        compose.removeFirst()
        val available = figma.size - figmaIndex
        if (available <= 0) {
            steps.add(unmatchedComposeStep(control))
            return 0
        }
        val reserved = compose.reservedFigmaSlots.toInt().coerceAtMost(available - 1)
        val maxConsume = (available - reserved).coerceAtLeast(1)
        val nextCompose = compose.firstOrNull()
        var consume = 1
        while (consume < maxConsume) {
            val candidateFigma = figma[figmaIndex + consume]
            if (nextCompose != null && compareCandidates(candidateFigma, nextCompose, context).hasSemanticMatch) {
                break
            }
            consume++
        }
        steps.add(ChildAlignmentStep.MatchedPair(figma[figmaIndex], control))
        return consume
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
        context: SiblingContext
    ): Int {
        val figmaNode = figma.getOrNull(figmaIndex)
        if (figmaNode == null) {
            steps.add(unmatchedComposeStep(compose.removeFirst()))
            return 0
        }
        // A plain `Column { Header(); Pager() }` can group what the design lays out as two siblings.
        val spreadChildren = childrenSpreadOverSiblings(figma, figmaIndex, composeNode, compose.nextOrNull(), context)
        if (spreadChildren != null) {
            compose.removeFirst()
            compose.prepend(spreadChildren)
            return 0
        }
        val dividedSteps = alignContentBetweenDividers(figma, figmaIndex, composeNode, context)
        if (dividedSteps != null) {
            compose.removeFirst()
            steps.addAll(dividedSteps)
            return 1
        }

        val nextFigma = figma.getOrNull(figmaIndex + 1)
        val nextCompose = compose.nextOrNull()
        val (effectiveFigma, effectiveCompose) = context.foldPair(figmaNode, composeNode)
        val currentMatch = comparePreparedSiblings(effectiveFigma, effectiveCompose, context.matchHints)
        val matchAfterSkippingCompose = compareCandidates(
            figmaNode,
            if (currentMatch == SiblingMatchEvidence.INCOMPATIBLE_TYPES) matchingBranchStart(figmaNode, nextCompose, context) else nextCompose,
            context
        )
        val matchAfterSkippingFigma = compareCandidates(nextFigma, composeNode, context)

        // A fixed template ending can anchor the next pair across two different leading elements.
        if (currentMatch == SiblingMatchEvidence.INCOMPATIBLE_TYPES && nextCompose is TextNode &&
            !matchAfterSkippingCompose.hasSemanticMatch && !matchAfterSkippingFigma.hasSemanticMatch &&
            compareCandidates(nextFigma, nextCompose, context) == SiblingMatchEvidence.TEMPLATE_SUFFIX_MATCH
        ) {
            val unmatchedFigma = unwrapUnstyledFigmaLeafWrapper(figmaNode, nextCompose, context.matchHints)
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
            (!currentMatch.hasSemanticMatch && matchAfterSkippingCompose >= currentMatch &&
                yieldsLayerToFollower(figmaNode, composeNode, compose, context)) ||
            (effectiveCompose.isOptional && !currentMatch.isCompatibleWithoutConflict &&
                !isOnlyIconOnBothSides(figma, effectiveFigma, effectiveCompose, nextCompose) &&
                !(figmaIndex == figma.lastIndex && nextCompose == null && isPaintedLabelPair(effectiveFigma, effectiveCompose)) &&
                !isCompatibleGenericOptionalContainer(effectiveFigma, effectiveCompose, currentMatch, context.matchHints))
        ) {
            steps.add(unmatchedComposeStep(effectiveCompose))
            return 0
        }

        appendStepsForCurrentPosition(
            steps = steps,
            figma = effectiveFigma,
            compose = effectiveCompose,
            match = currentMatch,
            remainingFigma = figma.subList(figmaIndex + 1, figma.size),
            remainingCompose = compose,
            context = context
        )
        return 1
    }

    /**
     * Returns the first node of a branch in [next] that shares a text or name with [figma], or [next] itself. A
     * condition has no text of its own, so its content is compared instead. For example, in
     * `Row { ... }; if (hasEnd) { Text("To") }` the design text `To` belongs to the condition and not to the row.
     *
     * @param figma Design child at the current position.
     * @param next Compose sibling after the current one.
     * @param context Hints and parent information.
     */
    private fun matchingBranchStart(figma: LayoutNode, next: LayoutNode?, context: SiblingContext): LayoutNode? {
        if (next !is ChoiceNode) return next
        return next.branches.mapNotNull { filterVisualComposeNodes(it.nodes).firstOrNull() }
            .filterNot { it is ChoiceNode || it is RepeatNode }
            .firstOrNull { compareCandidates(figma, it, context).hasSemanticMatch } ?: next
    }

    /**
     * Returns `true` when a container that may be hidden should leave the design layer to a container after it. For
     * example, `if (photo != null) Row { Photo() }; Row { Title(); CloseButton() }` against a design header with a
     * title and a button pairs the header with the second row, which is always shown and scores higher.
     *
     * When the next sibling may be hidden too, all optional siblings up to the first one that is always shown are
     * compared, because the design can draw any of them.
     *
     * @param figma Design child at the current position.
     * @param current Compose child at the current position.
     * @param following Compose siblings after [current].
     * @param context Hints and parent information.
     */
    private fun yieldsLayerToFollower(
        figma: LayoutNode,
        current: LayoutNode,
        following: ComposeSiblings,
        context: SiblingContext
    ): Boolean {
        if (figma !is ContainerNode || current !is ContainerNode || !current.isOptional) return false
        val candidates = following.leadingOptionalNodes().ifEmpty { listOfNotNull(following.firstOrNull()) }
        return candidates.any {
            it is ContainerNode && fitsLayerBetter(figma, it, current, scorer, context.matchHints.compose, context::foldPair)
        }
    }

    /**
     * Returns `true` when an icon is the only design child and [compose] is the icon the code may show there. For
     * example, a card draws a placeholder icon in the design and has `if (image == null) Icon(...)` followed by an
     * image in the code. The names often differ, but there is no other icon to pair with.
     *
     * @param siblings All design children.
     * @param design Design child after its wrappers are folded.
     * @param compose Compose child after its wrappers are folded.
     * @param nextCompose Compose sibling after [compose]. When it is an icon too, it is not known which one is drawn.
     */
    private fun isOnlyIconOnBothSides(
        siblings: List<LayoutNode>,
        design: LayoutNode,
        compose: LayoutNode,
        nextCompose: LayoutNode?
    ): Boolean = siblings.size == 1 && isIcon(design) && isIcon(compose) && !isIcon(nextCompose)

    /**
     * Returns `true` when both nodes paint a background behind a single text, and the text in the code only gets its
     * value when the app runs. For example, a design count such as `[3]` belongs to
     * `if (count > 0) Badge { Text("$count") }` when both are the last child, also when the names differ.
     *
     * @param design Design child after its wrappers are folded.
     * @param compose Compose child after its wrappers are folded.
     */
    private fun isPaintedLabelPair(design: LayoutNode, compose: LayoutNode): Boolean {
        if (design !is ContainerNode || compose !is ContainerNode) return false
        if (design.style.background == IrValue.Absent || compose.style.background == IrValue.Absent) return false
        val composeText = filterVisualComposeNodes(compose.children).singleOrNull() as? TextNode ?: return false
        return design.children.singleOrNull() is TextNode && !hasKnownText(composeText)
    }

    private fun isIcon(node: LayoutNode?): Boolean = (node as? LeafNode)?.kind == LeafKind.ICON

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
     * @param context Hints and parent information.
     * @return The children to align in place of [composeNode], or `null` to keep the container whole.
     */
    private fun childrenSpreadOverSiblings(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        composeNode: LayoutNode,
        nextCompose: LayoutNode?,
        context: SiblingContext
    ): List<LayoutNode>? {
        if (composeNode !is ContainerNode || composeNode.role != ContainerRole.LAYOUT) return null
        if (!composeNode.style.drawsNothing || composeNode.isOverlayOrScrollable) return null
        val children = filterVisualComposeNodes(composeNode.children)
        if (children.size < 2 || figmaIndex + children.size > figma.size) return null
        if (children.any { it is ChoiceNode || it is RepeatNode || it.isOptional }) return null
        val hasPadding = !composeNode.padding.isAbsentOrZero()
        if (hasPadding && children.any { it !is ContainerNode }) return null

        var childrenScore = 0
        for ((offset, child) in children.withIndex()) {
            val (design, compose) = context.foldPair(figma[figmaIndex + offset], child)
            val evidence = comparePreparedSiblings(design, compose, context.matchHints)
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
                val (nextDesign, next) = context.foldPair(figma[figmaIndex + offset], nextCompose)
                if (comparePreparedSiblings(nextDesign, next, context.matchHints).isCompatibleWithoutConflict &&
                    scorer.scoreNodePair(nextDesign, next) >= childScore
                ) {
                    return null
                }
            }
        }
        val (design, whole) = context.foldPair(figma[figmaIndex], composeNode)
        if (childrenScore <= scorer.scoreNodePair(design, whole)) return null
        if (!hasPadding) return children
        return children.mapIndexed { index, child ->
            withParentPadding(child as ContainerNode, composeNode, isFirst = index == 0, isLast = index == children.lastIndex)
        }
    }

    /**
     * Pairs the content of a column that only adds dividers around it, when the design draws the content without
     * lines. `Column { HorizontalDivider(); Row { ... }; HorizontalDivider() }` against a design row pairs the `Row`
     * with the design row and reports the two dividers as extra. The distance to the dividers is not compared.
     *
     * The column is kept whole when the design has a divider or a border of its own at this place, or when the
     * column fits the design layer at least as well as its content does.
     *
     * @param figma Design siblings.
     * @param figmaIndex Index of the design sibling the column would pair with.
     * @param composeNode Compose node at the head of the queue.
     * @param context Hints and parent information.
     * @return One step for each child of the column in source order, or `null` to keep the column whole.
     */
    private fun alignContentBetweenDividers(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        composeNode: LayoutNode,
        context: SiblingContext
    ): List<ChildAlignmentStep>? {
        val design = figma[figmaIndex] as? ContainerNode ?: return null
        val content = contentBetweenDividers(composeNode) ?: return null
        val nearbyLayers = figma.subList((figmaIndex - 1).coerceAtLeast(0), (figmaIndex + 2).coerceAtMost(figma.size))
        if (design.style.border is IrValue.Known || (nearbyLayers + design.children).any(::isDividerNode)) return null

        val pair = context.foldPair(design, content)
        val evidence = comparePreparedSiblings(pair.figma, pair.compose, context.matchHints)
        val isConflict = pair.figma is ContainerNode && pair.compose is ContainerNode &&
            isUnmatchedContainerConflict(pair.figma, pair.compose, evidence)
        if (evidence == SiblingMatchEvidence.INCOMPATIBLE_TYPES || isConflict) return null

        val whole = context.foldPair(design, composeNode)
        val contentScore = scorer.scoreNodePair(pair.figma, pair.compose)
        if (contentScore <= scorer.scoreNodePair(whole.figma, whole.compose)) return null
        return filterVisualComposeNodes((composeNode as ContainerNode).children).map { child ->
            if (child === content) ChildAlignmentStep.MatchedPair(pair.figma, pair.compose) else unmatchedComposeStep(child)
        }
    }

    /** Returns the only child of a plain column, besides one or more dividers, or `null` for any other node. */
    private fun contentBetweenDividers(node: LayoutNode): ContainerNode? {
        if (node !is ContainerNode || node.role != ContainerRole.LAYOUT || node.isOptional) return null
        if (node.direction.knownValue() != LayoutDirection.VERTICAL || node.isOverlayOrScrollable) return null
        if (!node.style.drawsNothing || !node.padding.isAbsentOrZero()) return null
        val (dividers, others) = filterVisualComposeNodes(node.children).partition(::isDividerNode)
        return if (dividers.isEmpty()) null else others.singleOrNull() as? ContainerNode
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
    private fun withParentPadding(
        child: ContainerNode,
        parent: ContainerNode,
        isFirst: Boolean,
        isLast: Boolean
    ): ContainerNode {
        val padding = parent.padding as? IrValue.Known
            ?: return child.copy(padding = parent.padding as? IrValue.Unknown ?: IrValue.Unknown("Parent padding is unknown"))
        val axis = LayoutAxis.of(parent.direction.knownValue())
        // An edge on the layout axis only insets the first or last child.
        val insetEdges = PaddingEdge.entries.filter { edge ->
            when (edge) {
                axis?.startEdge -> isFirst
                axis?.endEdge -> isLast
                else -> true
            }
        }
        val inherited = insetEdges.fold(PaddingValues()) { total, edge ->
            val withLiteral = total.withContribution(edge, IrValue.Known(DimensionValue.Literal(padding.value.baseLiteralDp(edge))))
            padding.value.contributions[edge].orEmpty().fold(withLiteral) { acc, term -> acc.withContribution(edge, term) }
        }
        return child.copy(padding = child.padding.mergeWith(IrValue.Known(inherited)))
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
        val figmaTexts = collectSubtreeSignals(listOf(figma)).texts
        val composeTexts = collectSubtreeSignals(listOf(compose)).texts
        if (figmaTexts.isNotEmpty() && composeTexts.isNotEmpty() &&
            countSharedKnownTexts(figma, compose) == 0
        ) {
            return false
        }
        val composeChildren = filterVisualComposeNodes(compose.children)
        if (figma.children.size == 1 && composeChildren.size == 1) {
            val composeChild = composeChildren.single()
            if (composeChild is LeafNode) {
                val figmaChild = unwrapUnstyledFigmaLeafWrapper(figma.children.single(), composeChild, matchHints)
                if (figmaChild is LeafNode && !isStructurallyCompatible(figmaChild, composeChild)) {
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
        remainingFigma: List<LayoutNode>,
        remainingCompose: ComposeSiblings,
        context: SiblingContext
    ) {
        val nextFigma = remainingFigma.firstOrNull()
        val nextCompose = remainingCompose.firstOrNull()
        if (figma is ContainerNode && compose is ContainerNode) {
            val isConflict = isUnmatchedContainerConflict(figma, compose, match) &&
                !isPairedByPlace(figma, compose, remainingFigma, remainingCompose)
            // Incompatible or semantically conflicting containers without overlap must not descend together.
            if (match == SiblingMatchEvidence.INCOMPATIBLE_TYPES || isConflict) {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
                return
            }
        }

        when {
            match != SiblingMatchEvidence.INCOMPATIBLE_TYPES ->
                steps.add(ChildAlignmentStep.MatchedPair(figma, compose))
            (nextFigma == null && nextCompose == null) ||
                compareCandidates(nextFigma, nextCompose, context).isCompatibleWithoutConflict ->
                steps.add(ChildAlignmentStep.TypeMismatch(figma, compose))
            else -> {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
            }
        }
    }

    /**
     * Returns `true` when two containers with different names belong together because of their place: each side has
     * equally many siblings left, and the two hold about the same number of children. The design layers `Dismiss` and
     * `Confirm` then pair with the two `Button`s in a dialog. When one side has siblings to spare, the names decide.
     *
     * @param figma Design container at the current place.
     * @param compose Compose container at the current place.
     * @param remainingFigma Design siblings after [figma].
     * @param remainingCompose Compose siblings after [compose].
     */
    private fun isPairedByPlace(
        figma: ContainerNode,
        compose: ContainerNode,
        remainingFigma: List<LayoutNode>,
        remainingCompose: ComposeSiblings
    ): Boolean = remainingCompose.fillExactly(remainingFigma.size) && hasSimilarChildCount(figma, compose)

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
        if (hasContainerMatchEvidence(figma, compose) || namesSameComponent(figma.name, compose.name)) return false
        // Material surfaces (Card/Surface/IconButton) and lazy lists carry no layer name of their own, like Row/Box.
        if (compose.role !in GENERIC_AND_SURFACE_ROLES && !compose.isLazyContainer) return true
        // A loop such as `Row { repeat(totalSteps) { Box(...) } }` emits any number of children, so its
        // children cannot be compared by count. The repeat matcher checks the items instead.
        // A loop inside a branch is weaker evidence, so [pairGapContainers] pairs those lists afterwards.
        return compose.children.none { it is RepeatNode } && !hasSimilarChildCount(figma, compose)
    }

    /**
     * Compares two nullable neighbor nodes, returning `INCOMPATIBLE_TYPES` when either side is absent.
     */
    private fun compareCandidates(
        figma: LayoutNode?,
        compose: LayoutNode?,
        context: SiblingContext
    ): SiblingMatchEvidence {
        if (figma == null || compose == null) return SiblingMatchEvidence.INCOMPATIBLE_TYPES
        val pair = context.foldPair(figma, compose)
        return comparePreparedSiblings(pair.figma, pair.compose, context.matchHints)
    }

    /** Retains a pair with different directions when its ordered content identifies the same component. */
    private fun comparePreparedSiblings(
        figma: LayoutNode,
        compose: LayoutNode,
        hints: LayoutMatchHints
    ): SiblingMatchEvidence {
        val evidence = compareSiblings(figma, compose, hints.compose)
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
            if (expected is TextNode && actual is TextNode && hasSharedTemplatePrefix(expected, actual, hints.compose)) {
                matchesLabel = true
            } else if (expected is LeafNode && actual is LeafNode && isStructurallyCompatible(expected, actual)) {
                matchesGraphic = true
            } else if (!compareSiblings(expected, actual, hints.compose).isCompatibleWithoutConflict) return false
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

        /** Returns the required (non-optional) siblings remaining in the queue, in order. */
        fun requiredNodes(): List<LayoutNode> = required.map { it.node }

        /** Returns `true` when every remaining sibling is always shown as one layer, and there are [layerCount] of them. */
        fun fillExactly(layerCount: Int): Boolean =
            pending.size == layerCount && required.size == layerCount && required.all { it.slots == 1L }

        /** Returns the next siblings up to the first one that is always shown. */
        fun leadingOptionalNodes(): List<LayoutNode> = pending.takeWhile { it.isOptional }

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
                    val slots = ChildCountRange.of(node).min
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

    private companion object {
        private const val MAX_DIRECTION_MATCH_CHILDREN: Int = 4

        /** Roles of containers that carry no layer name of their own, such as a row, card or icon button. */
        private val GENERIC_AND_SURFACE_ROLES: Set<ContainerRole> =
            setOf(ContainerRole.LAYOUT, ContainerRole.SURFACE, ContainerRole.ICON_BUTTON)
    }
}
