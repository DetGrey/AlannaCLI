package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectDirectSuggestedTokenWarnings
import alanna.diff.engine.folding.stripChildDesignShadowLayers
import alanna.diff.engine.folding.stripDesignShadowLayers
import alanna.diff.engine.folding.unwrapSingleChildRootShell
import alanna.diff.engine.folding.withRootViewportDimensions
import alanna.diff.engine.folding.wrapRootOfSoleContent
import alanna.diff.engine.pairing.ChildAlignmentResult
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.ChildAlignmentStrategy
import alanna.diff.engine.pairing.HoistedOverlays
import alanna.diff.engine.pairing.RepeatListPairing
import alanna.diff.engine.pairing.RepeatNodeMatcher
import alanna.diff.engine.pairing.ScaffoldContentAlignment
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.engine.pairing.SiblingMarginAlignment
import alanna.diff.engine.pairing.VisibleGapAlignment
import alanna.diff.engine.pairing.pairScaffoldBody
import alanna.diff.engine.preparation.PreparedContainerPair
import alanna.diff.engine.preparation.hasCenteredTextSlot
import alanna.diff.engine.preparation.prepareContainerPair
import alanna.diff.engine.preparation.resolveDesignForRules
import alanna.diff.engine.preparation.unwrapStyledChildWithMissingTextSlot
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.NodePairEvaluator
import alanna.diff.shared.PairScope
import alanna.diff.shared.ValidationContext

/**
 * Walks the Figma and Compose layout trees together (Terence Parr's External Visitor,
 * Pattern 13).
 *
 * Uses [ChoiceBranchSelector] to pick the same branch for the same inputs, whether the choice
 * is at the root or inside the tree. Matches [RepeatNode] templates to consecutive Figma
 * children, checks the repeat count when it is known, and reports each finding once per repeat.
 *
 * Uses a stack of pending work to handle deep trees. It also checks children inside Figma
 * frames without Auto Layout, where the direction is unknown (NFR-07).
 *
 * The steps before and after the walk have their own files: [HoistedOverlays] and [unwrapSingleChildRootShell]
 * prepare the root, [prepareContainerPair] folds wrappers, [contextForChildren] describes the parent, and
 * [buildMissingNode] and its neighbours build the findings about the structure.
 *
 * Calls [nodePairEvaluator] to check node pairs and adds the findings to [DiagnosticCollector].
 */
class IrConformanceDiffVisitor(
    private val nodePairEvaluator: NodePairEvaluator = NodePairEvaluator.NO_OP,
    private val childAlignmentStrategy: ChildAlignmentStrategy = SequentialChildAlignmentStrategy(),
    private val choiceBranchSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatNodeMatcher: RepeatNodeMatcher = RepeatNodeMatcher()
) {
    private val repeatListPairing = RepeatListPairing(repeatNodeMatcher)

    /**
     * Synchronously traverses [figma] and [compose] using [context], collecting all emitted [LayoutDiagnostic] findings into [collector].
     *
     * @param figma Root or subtree node from canonical Figma IR.
     * @param compose Root or subtree node from canonical Compose IR.
     * @param context Settings and parent information for the layout checks.
     * @param collector Records the findings for this run.
     */
    fun visit(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        Traversal().run(figma, compose, context, collector)
    }

    /**
     * Holds the work for one visit. Checking a node adds its children to the stack, so the
     * visitor can reach them without making a new method call for every level of the tree.
     */
    private inner class Traversal {
        private val pending = ArrayDeque<() -> Unit>()
        private lateinit var hoistedOverlays: HoistedOverlays

        /**
         * Schedules the root pair to the stack and runs the most recently added task until the stack is empty.
         */
        fun run(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val effectiveCompose = wrapRootOfSoleContent(figma, unwrapSingleChildRootShell(figma, compose))
            hoistedOverlays = HoistedOverlays(effectiveCompose, figma)
            val viewport = withRootViewportDimensions(figma, context)
            val rootContext = viewport.copy(
                parent = viewport.parent.copy(composeMaxWidthDp = context.parent.composeMaxWidthDp ?: viewport.run.rootWidthDp)
            )
            schedulePair(figma, effectiveCompose, rootContext, collector)
            while (pending.isNotEmpty()) {
                pending.removeLast().invoke()
            }
        }

        /**
         * Schedules a pair to the stack. When its turn comes, pick a branch, match a repeat, or check
         * the nodes directly, depending on the Compose node.
         */
        private fun schedulePair(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            pending.addLast {
                when (compose) {
                    is ChoiceNode -> visitSingleChoice(figma, compose, context, collector)
                    is RepeatNode -> visitSingleRepeat(figma, compose, context, collector)
                    else -> visitConcretePair(figma, compose, context, collector)
                }
            }
        }

        /**
         * Picks the [ChoiceNode] branch that best matches the Figma node and adds its work to the stack.
         */
        private fun visitSingleChoice(
            figma: LayoutNode,
            choice: ChoiceNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val branch = choiceBranchSelector.selectForSingleNode(figma, choice).nodes
            if (branch.isEmpty()) return
            if (branch.size == 1 || figma !is ContainerNode) {
                schedulePair(figma, branch.first(), context, collector)
                return
            }
            scheduleAlignedChildren(stripDesignShadowLayers(figma, context.run.matchHints), choice, branch, context, collector)
        }

        /**
         * Resolves a [RepeatNode] when it appears directly as the target (e.g. a top-level loop).
         * Match the template against the container's children or use its first node for a single Figma node.
         * The container's fill is compared with the fill of each loop item, see [surfaceShells]. Each item
         * then knows the bounds of that painted card, see `ValidationContext.loopItemSurface`.
         */
        private fun visitSingleRepeat(
            figma: LayoutNode,
            repeat: RepeatNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            if (figma is ContainerNode) {
                val contentFigma = stripDesignShadowLayers(figma, context.run.matchHints)
                val shells = surfaceShells(contentFigma, repeat)
                shells?.let { (design, item) ->
                    collector.addAll(nodePairEvaluator.evaluate(design, item, context))
                }
                val alignableChildren = stripChildDesignShadowLayers(contentFigma.children, context.run.matchHints)
                val match = repeatNodeMatcher.match(repeat, alignableChildren, 0L, emptyList(), context.run.matchHints)
                val childContext = context.withParent(
                    direction = contentFigma.direction,
                    containerLabel = contentFigma.name ?: repeat.name,
                    siblingCount = contentFigma.children.size,
                    parentFigmaPrimaryAlignment = contentFigma.alignment.primary
                ).copy(pair = PairScope(loopItemSurface = shells?.let { context.run.matchHints.findDesignBounds(contentFigma) }))
                scheduleMatchedRepeat(contentFigma, repeat, match.matchedGroups, childContext, collector)
            } else {
                val head = repeat.nodes.firstOrNull() ?: return
                schedulePair(figma, head, context, collector)
            }
        }

        /**
         * Checks the Figma node against a Compose layout node such as text, an icon, or a container.
         * Pairs with a Compose choice or repeat are handled before reaching this method.
         * If both nodes are containers, aligns their children first so wrapper-unwrapping metadata
         * can suppress false root child-count mismatches on non-AutoLayout Figma frames.
         */
        private fun visitConcretePair(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            emitActiveSuggestedTokenWarnings(compose, context, collector)
            if (figma is ContainerNode && compose is ContainerNode) {
                visitContainerPair(figma, compose, context, collector)
                return
            }
            collector.addAll(nodePairEvaluator.evaluate(figma, compose, context))
        }

        /**
         * Checks two containers: folds wrappers on both sides, pairs their children, runs the rules on
         * the containers and schedules the child pairs.
         */
        private fun visitContainerPair(
            figma: ContainerNode,
            compose: ContainerNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            // Design Kit fields wrap [styled input box, supporting text container] in an undecorated
            // vertical frame; when Compose renders a flat styled field without supportingText, pair
            // the styled box directly and report the supporting text as one MISSING finding.
            unwrapStyledChildWithMissingTextSlot(figma, compose, context.run.matchHints)?.let { (primaryBox, missingAux) ->
                collector.add(buildMissingNode(missingAux, compose))
                visitContainerPair(primaryBox, compose, context, collector)
                return
            }
            val prepared = prepareContainerPair(figma, hoistedOverlays.withoutHoistedChildren(compose), context)
            val effectiveCompose = prepared.compose
            val contentFigma = prepared.contentFigma
            val alignment = childAlignmentStrategy.alignWithMetadata(
                figmaChildren = stripChildDesignShadowLayers(contentFigma.children, context.run.matchHints),
                composeChildren = hoistedOverlays.childrenOf(compose, effectiveCompose, effectiveCompose.children),
                figmaDirection = contentFigma.direction,
                matchHints = context.run.matchHints,
                // A custom bar such as `AppTopBar { Row { Box(weight) ... } }` needs slot folding while
                // its children are paired, not only after, or a changed label breaks the slot pairing.
                isBarParent = isBarContainer(compose, context.run.matchHints) ||
                    isBarContainer(effectiveCompose, context.run.matchHints),
                composeDirection = effectiveCompose.direction
            )
            val siblingMargins = SiblingMarginAlignment.align(effectiveCompose, alignment.steps, context)
            val steps = siblingMargins?.steps ?: if (effectiveCompose.role == ContainerRole.SCAFFOLD)
                pairScaffoldBody(ScaffoldContentAlignment.align(alignment.steps, effectiveCompose, context.run.matchHints))
                else alignment.steps
            val evaluationContext = if (
                hoistedOverlays.addsContentButtonTo(compose, effectiveCompose) ||
                skipsChildCount(prepared, alignment, steps, context.run.matchHints.compose)
            ) {
                context.copy(pair = context.pair.copy(skipChildCountCheck = true))
            } else {
                context
            }
            // Sibling margins have already compared their own gaps.
            val visibleGaps = if (siblingMargins == null) VisibleGapAlignment.align(contentFigma, effectiveCompose, steps) else null
            val comparedFigma = visibleGaps?.design ?: contentFigma
            val comparedSteps = visibleGaps?.steps ?: steps
            val centeredSlot = hasCenteredTextSlot(comparedFigma, effectiveCompose, comparedSteps, context)
            val designForRules = resolveDesignForRules(comparedFigma, compose, effectiveCompose, context, centeredSlot)
            collector.addAll(nodePairEvaluator.evaluate(designForRules, effectiveCompose, evaluationContext))
            siblingMargins?.gaps?.let(collector::addAll)
            scheduleAlignedSteps(comparedFigma, effectiveCompose, comparedSteps, context, collector, centeredSlot)
        }

        /**
         * Returns `true` when the child counts of a pair are expected to differ, so they are not compared.
         * Folded wrappers and a reported missing label change the count, and so does a bottom bar that the
         * design keeps inside the content frame. An unread modifier may draw some of the design's pictures.
         */
        private fun skipsChildCount(
            prepared: PreparedContainerPair,
            alignment: ChildAlignmentResult,
            steps: List<ChildAlignmentStep>,
            hints: ComposeMatchHints
        ): Boolean = alignment.unwrappedComposeWrappers ||
            steps.any { step ->
                step is ChildAlignmentStep.UnmatchedFigma &&
                    (step.figma === prepared.missingLabel || mayBeDrawnByUnreadModifier(step.figma, prepared.compose))
            } ||
            hasNestedBottomBar(prepared.contentFigma, steps, alignment, hints)

        /**
         * Detects an aligned bottom bar whose Figma section is nested under the content frame.
         */
        private fun hasNestedBottomBar(
            figma: ContainerNode,
            steps: List<ChildAlignmentStep>,
            originalAlignment: ChildAlignmentResult,
            hints: ComposeMatchHints
        ): Boolean {
            if (steps === originalAlignment.steps) return false
            return steps.any { step ->
                step is ChildAlignmentStep.MatchedPair && hints.isBottomBar(step.compose) &&
                    figma.children.none { it === step.figma }
            }
        }

        /**
         * Visits the real content container, then compares the visible sections in their resolved order.
         */
        private fun visitGroupedContent(
            step: ChildAlignmentStep.GroupedContent,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            emitActiveSuggestedTokenWarnings(step.compose, context, collector)
            val contentFigma = stripDesignShadowLayers(step.figma, context.run.matchHints)
            val alignableStep = step.copy(
                figma = contentFigma,
                figmaChildren = stripChildDesignShadowLayers(step.figmaChildren, context.run.matchHints)
            )
            val children = alignGroupedChildren(alignableStep, context.run.matchHints)
            // The original frame's direct child count is unrelated to the number of visible list items.
            collector.addAll(nodePairEvaluator.evaluate(contentFigma, alignableStep.compose, context.copy(pair = context.pair.copy(skipChildCountCheck = true))))
            alignableStep.orderMismatch?.let(collector::add)
            val missing = alignableStep.unpairedSections.map { ChildAlignmentStep.UnmatchedFigma(it) }
            scheduleAlignedSteps(
                contentFigma, alignableStep.compose, children + missing,
                context.copy(pair = context.pair.copy(sectionSpacing = alignableStep.sectionSpacing)), collector
            )
        }

        /**
         * Keeps a unique template-based pair and matches its remaining siblings using the resolved order.
         */
        private fun alignGroupedChildren(
            step: ChildAlignmentStep.GroupedContent,
            matchHints: LayoutMatchHints
        ): List<ChildAlignmentStep> {
            val figma = step.figmaChildren
            val compose = step.compose.children
            val direction = step.siblingDirection
            val fixed = step.fixedPair ?: return childAlignmentStrategy.alignWithMetadata(
                figmaChildren = figma,
                composeChildren = compose,
                figmaDirection = direction,
                matchHints = matchHints
            ).steps
            if (direction is IrValue.Unknown) {
                return listOf(fixed) + childAlignmentStrategy.alignWithMetadata(
                    figmaChildren = figma.filter { it !== fixed.figma },
                    composeChildren = compose.filter { it !== fixed.compose },
                    figmaDirection = direction,
                    matchHints = matchHints
                ).steps
            }

            val figmaIndex = figma.indexOfFirst { it === fixed.figma }
            val composeIndex = compose.indexOfFirst { it === fixed.compose }
            return buildList {
                addAll(
                    childAlignmentStrategy.alignWithMetadata(
                        figmaChildren = figma.subList(0, figmaIndex),
                        composeChildren = compose.subList(0, composeIndex),
                        figmaDirection = direction,
                        matchHints = matchHints
                    ).steps
                )
                add(fixed)
                addAll(
                    childAlignmentStrategy.alignWithMetadata(
                        figmaChildren = figma.subList(figmaIndex + 1, figma.size),
                        composeChildren = compose.subList(composeIndex + 1, compose.size),
                        figmaDirection = direction,
                        matchHints = matchHints
                    ).steps
                )
            }
        }

        /**
         * Emits `SUGGESTED_DIMENSION_TOKEN_WARNING` diagnostics only for Compose nodes actually
         * visited in the active branch, skipping any warning already supplied in [ValidationContext].
         */
        private fun emitActiveSuggestedTokenWarnings(
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val warnings = compose.collectDirectSuggestedTokenWarnings()
            if (warnings.isEmpty()) return
            val existingPreDiffWarnings = context.run.preDiffWarnings
                .filterIsInstance<PreDiffWarning.SuggestedDimensionToken>()
                .toSet()
            for (warning in warnings) {
                if (warning !in existingPreDiffWarnings) {
                    collector.add(PreDiffDiagnosticMapper.map(warning))
                }
            }
        }

        /**
         * Aligns and schedules the children of a container pair onto the stack in reverse order.
         */
        private fun scheduleAlignedChildren(
            parentFigma: ContainerNode,
            parentCompose: LayoutNode,
            composeChildren: List<LayoutNode>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val alignableChildren = stripChildDesignShadowLayers(parentFigma.children, context.run.matchHints)
            val steps = childAlignmentStrategy.alignWithMetadata(
                figmaChildren = alignableChildren,
                composeChildren = hoistedOverlays.childrenOf(parentCompose, parentCompose, composeChildren),
                figmaDirection = parentFigma.direction,
                matchHints = context.run.matchHints
            ).steps
            scheduleAlignedSteps(parentFigma, parentCompose, steps, context, collector)
        }

        /**
         * Pushes precomputed [steps] to the stack in reverse order so the earliest sibling is visited first.
         */
        private fun scheduleAlignedSteps(
            parentFigma: ContainerNode,
            parentCompose: LayoutNode,
            steps: List<ChildAlignmentStep>,
            context: ValidationContext,
            collector: DiagnosticCollector,
            centeredTextSlot: Boolean = false
        ) {
            val childContext = contextForChildren(parentFigma, parentCompose, context)
            val pairedContext = contextForPairedChildren(childContext, parentFigma, parentCompose, context, centeredTextSlot)
            val lastFlowStep = steps.lastOrNull { step ->
                step is ChildAlignmentStep.MatchedPair && !step.compose.isOverlay && !step.figma.isOverlay
            }
            val iterator = steps.listIterator(steps.size)
            while (iterator.hasPrevious()) {
                when (val step = iterator.previous()) {
                    is ChildAlignmentStep.MatchedPair -> {
                        // A section of loose design layers carries its own bounds.
                        val pairContext = pairedContext.copy(
                            pair = pairedContext.pair.copy(
                                sectionBounds = step.designBounds ?: pairedContext.pair.sectionBounds,
                                isLastFlowChild = step === lastFlowStep
                            )
                        )
                        schedulePair(step.figma, step.compose, pairContext, collector)
                    }
                    is ChildAlignmentStep.GroupedContent -> pending.addLast {
                        visitGroupedContent(step, childContext, collector)
                    }
                    is ChildAlignmentStep.MatchedRepeat -> pending.addLast {
                        scheduleMatchedRepeat(parentFigma, step.repeat, step.figmaGroups, childContext, collector)
                    }
                    is ChildAlignmentStep.TypeMismatch -> pending.addLast {
                        collector.add(buildTypeMismatch(step.figma, step.compose))
                    }
                    is ChildAlignmentStep.UnmatchedFigma -> pending.addLast {
                        if (mayBeDrawnByUnreadModifier(step.figma, parentCompose)) {
                            context.noteNotCompared(LAYER_PROPERTY, UNREAD_MODIFIER_REASON, step.figma, parentCompose)
                        } else {
                            collector.add(buildMissingNode(step.figma, parentCompose))
                        }
                    }
                    is ChildAlignmentStep.UnmatchedCompose -> pending.addLast {
                        collector.add(buildExtraNode(parentFigma, step.compose))
                    }
                    is ChildAlignmentStep.SkippedOptionalCompose -> Unit
                }
            }
        }

        /**
         * Returns the fills of a design container and of the single container a loop draws per item,
         * as two empty containers that only hold the background. A design often draws a list as one
         * card, e.g. a white rectangle behind four row groups, while Compose paints each item with
         * `Modifier.background(Color.White)`. Only the colour is compared: the corners differ on
         * purpose, as the first and last items are rounded on one side only.
         *
         * @param figma Design container paired with the loop.
         * @param repeat Compose loop.
         * @return The design and item shells, or `null` when either side has no known background.
         */
        private fun surfaceShells(figma: ContainerNode, repeat: RepeatNode): Pair<ContainerNode, ContainerNode>? {
            val item = repeat.nodes.singleOrNull() as? ContainerNode ?: return null
            if (figma.style.background !is IrValue.Known || item.style.background !is IrValue.Known) return null
            fun shell(node: ContainerNode) = ContainerNode(
                direction = IrValue.Absent,
                spacing = IrValue.Absent,
                padding = IrValue.Absent,
                id = node.id,
                name = node.name,
                sourceLocation = node.sourceLocation,
                style = StyleProperties(background = node.style.background),
                role = node.role
            )
            return shell(figma) to shell(item)
        }

        /**
         * Checks the repeat count when it is known, then adds each group to the stack for checking.
         * The groups share a set of findings already reported for this repeat. When the repeat ends with a loop
         * that took several layers, those layers are compared with the inner loop, see [scheduleInnerLoop].
         */
        private fun scheduleMatchedRepeat(
            parentFigma: ContainerNode,
            repeat: RepeatNode,
            matchedGroups: List<List<LayoutNode>>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            collector.addAll(buildRepeatFindings(parentFigma, repeat, matchedGroups))

            val seenKeys = LinkedHashSet<DiagnosticCollector.DiagnosticKey>()
            for (groupIndex in matchedGroups.indices.reversed()) {
                val group = matchedGroups[groupIndex]
                pending.addLast {
                    val iterationCollector = DiagnosticCollector()
                    // Add the merge first so all node checks in this group run before it.
                    pending.addLast {
                        collector.addAllDeduplicated(iterationCollector.diagnostics(), seenKeys)
                    }
                    val innerLoop = (repeat.nodes.lastOrNull() as? RepeatNode)?.takeIf { group.size > repeat.nodes.size }
                    if (innerLoop != null) {
                        scheduleInnerLoop(parentFigma, innerLoop, group.drop(repeat.nodes.lastIndex), context, iterationCollector)
                    }
                    val pairCount = if (innerLoop != null) repeat.nodes.lastIndex else minOf(group.size, repeat.nodes.size)
                    for (index in (pairCount - 1) downTo 0) {
                        schedulePair(group[index], repeat.nodes[index], context, iterationCollector)
                    }
                }
            }
        }

        /**
         * Compares the design [layers] that a loop inside another loop took. Each layer is one item, or a frame
         * around several items, e.g. a grid row, see [RepeatListPairing.isFrameOfItems].
         */
        private fun scheduleInnerLoop(
            parentFigma: ContainerNode,
            loop: RepeatNode,
            layers: List<LayoutNode>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val hints = context.run.matchHints
            if (layers.all { repeatListPairing.isFrameOfItems(it, loop, hints) }) {
                layers.asReversed().forEach { schedulePair(it, loop, context, collector) }
            } else {
                val match = repeatNodeMatcher.match(loop, layers, 0L, emptyList(), hints)
                scheduleMatchedRepeat(parentFigma, loop, match.matchedGroups, context, collector)
            }
        }
    }

    companion object {
        /** Property name of a design layer that was not compared. */
        private const val LAYER_PROPERTY = "layer"

        /** Why a design picture under an unread modifier was not compared. */
        private const val UNREAD_MODIFIER_REASON =
            "The Compose modifier chain could not be fully read and may draw this picture"
    }
}
