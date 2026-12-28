package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.isSpacer
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.core.ir.markOptional
import alanna.core.ir.toTextAlign
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectDirectSuggestedTokenWarnings
import alanna.diff.engine.IrConformanceDiffVisitor.Companion.MAX_ROOT_UNWRAP_HOPS
import java.util.Collections
import java.util.IdentityHashMap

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
 * Calls [nodePairEvaluator] to check node pairs and adds the findings to [DiagnosticCollector].
 */
class IrConformanceDiffVisitor(
    private val nodePairEvaluator: NodePairEvaluator = NodePairEvaluator.NO_OP,
    private val childAlignmentStrategy: ChildAlignmentStrategy = SequentialChildAlignmentStrategy(),
    private val choiceBranchSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatNodeMatcher: RepeatNodeMatcher = RepeatNodeMatcher()
) {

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
        private val hoistedOverlays: MutableSet<LayoutNode> = Collections.newSetFromMap(IdentityHashMap())
        private var rootCompose: LayoutNode? = null
        private var rootHoistedOverlays: List<LayoutNode> = emptyList()

        /**
         * Schedules the root pair to the stack and runs the most recently added task until the stack is empty.
         */
        fun run(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val effectiveCompose = unwrapSingleChildRootShell(figma, compose)
            rootCompose = effectiveCompose
            collectNestedOverlays(effectiveCompose)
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
         * Iteratively collects nested Compose `isOverlay = true` nodes below [root]'s direct children
         * into [hoistedOverlays] (by object identity) and [rootHoistedOverlays] without copying any
         * container nodes, preserving [ComposeMatchHints] identity lookups and stack safety.
         */
        private fun collectNestedOverlays(root: LayoutNode) {
            if (root !is ContainerNode) return
            val collected = mutableListOf<LayoutNode>()
            val queue = ArrayDeque<Pair<LayoutNode, Boolean>>()
            for (child in root.children) {
                if (!child.isOverlay) {
                    enqueueDescendants(child, underBranchingChoice = false, queue = queue)
                }
            }
            while (queue.isNotEmpty()) {
                val (node, underBranchingChoice) = queue.removeFirst()
                if (node.isOverlay) {
                    if (hoistedOverlays.add(node)) {
                        collected.add(if (underBranchingChoice && !node.isOptional) node.markOptional() else node)
                    }
                    continue
                }
                enqueueDescendants(node, underBranchingChoice, queue)
            }
            rootHoistedOverlays = collected
        }

        /** Enqueues direct descendants of [node] for iterative nested-overlay scanning. */
        private fun enqueueDescendants(
            node: LayoutNode,
            underBranchingChoice: Boolean,
            queue: ArrayDeque<Pair<LayoutNode, Boolean>>
        ) {
            when (node) {
                is ContainerNode -> {
                    for (child in node.children) {
                        queue.addLast(child to underBranchingChoice)
                    }
                }
                is ChoiceNode -> {
                    val branching = underBranchingChoice || node.branches.size > 1 || node.hasEmptyAlternative
                    val allOverlayBranches = node.branches.all { b -> b.nodes.all { it.isOverlay } } &&
                        node.branches.any { it.nodes.isNotEmpty() }
                    if (allOverlayBranches) {
                        hoistedOverlays.add(node)
                    }
                    for (branch in node.branches) {
                        for (child in branch.nodes) {
                            queue.addLast(child to branching)
                        }
                    }
                }
                else -> Unit
            }
        }

        /** Adjusts [children] by appending hoisted overlays at the root or filtering them out in nested containers. */
        private fun adjustComposeChildrenForHoistedOverlays(
            compose: LayoutNode,
            effectiveCompose: LayoutNode,
            children: List<LayoutNode>
        ): List<LayoutNode> {
            if (hoistedOverlays.isEmpty()) return children
            return if (compose === rootCompose || effectiveCompose === rootCompose) {
                children + rootHoistedOverlays
            } else {
                children.filterNot { it in hoistedOverlays }
            }
        }

        /**
         * Populates `rootWidthDp` and `rootHeightDp` in [context] from [figma]'s root fixed dimensions,
         * falling back to original Figma bounding-box dimensions stored in `DesignSectionHints`
         * when the root artboard uses `HUG` instead of `FIXED`.
         *
         * @param figma Root Figma node for the current diff pass.
         * @param context Active validation context.
         * @return [ValidationContext] enriched with known root viewport bounds.
         */
        private fun withRootViewportDimensions(
            figma: LayoutNode,
            context: ValidationContext
        ): ValidationContext {
            val sectionHints = context.run.matchHints.findDesignSection(figma)
            val widthDp = context.run.rootWidthDp
                ?: extractKnownFixedDp(figma.constraints.horizontal)
                ?: validViewportDpOrNull(sectionHints?.widthDp)
            val heightDp = context.run.rootHeightDp
                ?: extractKnownFixedDp(figma.constraints.vertical)
                ?: validViewportDpOrNull(sectionHints?.heightDp)
            return if (widthDp == context.run.rootWidthDp && heightDp == context.run.rootHeightDp) {
                context
            } else {
                context.copy(run = context.run.copy(rootWidthDp = widthDp, rootHeightDp = heightDp))
            }
        }

        /**
         * Returns [value] when it is a finite non-negative dp measurement, or `null` otherwise.
         *
         * @param value Optional bounding-box dimension from design hints.
         * @return Valid viewport dimension in dp or `null`.
         */
        private fun validViewportDpOrNull(value: Float?): Float? {
            if (value == null || !value.isFinite() || value < 0f) return null
            return value
        }

        /**
         * Extracts a finite non-negative dp value from [rule] when it is a resolved `FIXED` constraint.
         *
         * @param rule Axis sizing rule from a root node's constraints.
         * @return Resolved finite non-negative dp value, or `null` otherwise.
         */
        private fun extractKnownFixedDp(rule: IrValue<SizingRule>): Float? {
            val dp = rule.fixedDpOrNull() ?: return null
            return if (dp.isFinite() && dp >= 0f) dp else null
        }

        /**
         * Unwraps single-child Compose root shells (such as `BoxWithConstraints { Scaffold { ... } }`)
         * AND synthetic screen roots wrapping one primary container plus unrelated optional modal/choice
         * siblings (e.g. `Scaffold(...)` + `if (dialog != null) AlertDialog(...)`) up to [MAX_ROOT_UNWRAP_HOPS] times.
         */
        private fun unwrapSingleChildRootShell(
            figma: LayoutNode,
            compose: LayoutNode
        ): LayoutNode {
            if (figma !is ContainerNode || figma.children.size <= 1) return compose
            var current = compose
            repeat(MAX_ROOT_UNWRAP_HOPS) {
                val outer = current as? ContainerNode ?: return current
                val inner = extractUnwrappablePrimaryContainer(figma, outer) ?: return current
                val innerBetterScore = NodeSimilarityScorer.scoreNodePair(figma, inner) >=
                    NodeSimilarityScorer.scoreNodePair(figma, outer)
                val innerExpandsSiblings = inner.children.size > 1 && outer.style.isUnset
                if (!innerBetterScore && !innerExpandsSiblings) return current
                current = inner
            }
            return current
        }

        /**
         * Returns the primary inner container when [outer] is either a single-child wrapper OR
         * a synthetic unstyled function root with one primary container and optional overlay/modal
         * siblings that have no semantic match in [figma].
         */
        private fun extractUnwrappablePrimaryContainer(
            figma: ContainerNode,
            outer: ContainerNode
        ): ContainerNode? {
            if (outer.children.size == 1) {
                return outer.children.single() as? ContainerNode
            }
            if (!outer.style.isUnset) return null
            if (!outer.padding.isAbsentOrZero()) {
                return null
            }

            var primary: ContainerNode? = null
            val optionalSiblings = mutableListOf<LayoutNode>()
            for (child in outer.children) {
                if (child.isSpacer) continue
                // Partition children into optional dialog/choice siblings vs. the single primary container.
                when (child) {
                    is ChoiceNode if child.hasEmptyAlternative -> optionalSiblings.add(child)
                    is ContainerNode if child.isOptional -> optionalSiblings.add(child)
                    is ContainerNode if primary == null -> primary = child
                    else -> return null
                }
            }

            if (primary == null || optionalSiblings.isEmpty()) return null
            if (primary.role != ContainerRole.SCAFFOLD && primary.children.size < 2) return null
            if (hasOptionalSiblingSemanticMatch(figma, primary, optionalSiblings)) return null
            return primary
        }

        /**
         * Returns true when any direct child of [figma] shares stronger semantic signals (known texts
         * or non-generic layer names) with an optional sibling than with [primary] itself, preventing
         * false modal detection on shared button/form labels or unrelated `RepeatNode` structures.
         *
         * @param figma Top-level Figma container whose direct children are inspected.
         * @param primary Primary Compose container candidate (e.g. `Scaffold`).
         * @param optionalSiblings Optional Compose siblings or modal choices alongside [primary].
         * @return `true` when at least one Figma child belongs semantically to an optional sibling rather than [primary].
         */
        private fun hasOptionalSiblingSemanticMatch(
            figma: ContainerNode,
            primary: ContainerNode,
            optionalSiblings: List<LayoutNode>
        ): Boolean {
            for (figmaChild in figma.children) {
                val childSignals = NodeSimilarityScorer.collectSubtreeSignals(listOf(figmaChild))
                // Skip children with no semantic text or non-generic name signals (pure structural containers).
                if (childSignals.texts.isEmpty() && childSignals.names.isEmpty()) continue
                val primaryScore = NodeSimilarityScorer.scoreSemanticSubtreeOverlap(listOf(primary), childSignals)
                val bestOptionalScore = optionalSiblings.maxOfOrNull { sibling ->
                    NodeSimilarityScorer.scoreSemanticSubtreeOverlap(listOf(sibling), childSignals)
                } ?: 0
                if (bestOptionalScore > 0 && bestOptionalScore > primaryScore) {
                    return true
                }
            }
            return false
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
                val match = repeatNodeMatcher.match(repeat, alignableChildren, 0L, null, context.run.matchHints)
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
            val prepared = prepareContainerPair(figma, compose, context)
            val effectiveCompose = prepared.compose
            val contentFigma = prepared.contentFigma
            val alignment = childAlignmentStrategy.alignWithMetadata(
                figmaChildren = stripChildDesignShadowLayers(contentFigma.children, context.run.matchHints),
                composeChildren = adjustComposeChildrenForHoistedOverlays(compose, effectiveCompose, effectiveCompose.children),
                figmaDirection = contentFigma.direction,
                matchHints = context.run.matchHints,
                // A custom bar such as `AppTopBar { Row { Box(weight) ... } }` needs slot folding while
                // its children are paired, not only after, or a changed label breaks the slot pairing.
                isTopAppBarParent = isBarContainer(compose, context.run.matchHints) ||
                    isBarContainer(effectiveCompose, context.run.matchHints),
                composeDirection = effectiveCompose.direction
            )
            val siblingMargins = SiblingMarginAlignment.align(effectiveCompose, alignment.steps, context)
            val steps = siblingMargins?.steps ?: if (effectiveCompose.role == ContainerRole.SCAFFOLD)
                ScaffoldContentAlignment.align(alignment.steps, effectiveCompose, context.run.matchHints)
                else alignment.steps
            val reportsMissingLabel = prepared.missingLabel != null && steps.any {
                it is ChildAlignmentStep.UnmatchedFigma && it.figma === prepared.missingLabel
            }
            // Folded wrappers and a reported missing label change the child count, so it is not compared again.
            // Nor is it compared when an unread modifier may draw some of the design's pictures.
            val drawnByModifier = steps.any {
                it is ChildAlignmentStep.UnmatchedFigma && mayBeDrawnByUnreadModifier(it.figma, effectiveCompose)
            }
            val evaluationContext = if (alignment.unwrappedComposeWrappers || reportsMissingLabel || drawnByModifier ||
                hasNestedBottomBar(contentFigma, steps, alignment, context.run.matchHints.compose)
            ) {
                context.copy(pair = context.pair.copy(skipChildCountCheck = true))
            } else {
                context
            }
            val centeredSlot = hasCenteredTextSlot(contentFigma, effectiveCompose, steps, context)
            val designForRules = resolveDesignForRules(contentFigma, compose, effectiveCompose, context, centeredSlot)
            collector.addAll(nodePairEvaluator.evaluate(designForRules, effectiveCompose, evaluationContext))
            siblingMargins?.gaps?.let(collector::addAll)
            scheduleAlignedSteps(contentFigma, effectiveCompose, steps, context, collector, centeredSlot)
        }

        /**
         * Detects an undecorated vertical 2-child Figma container `[styledBox, textOnlyAuxiliary]`
         * paired with a flat styled Compose container (e.g. a Design Kit text field with supporting
         * text against a Compose `TextField` without `supportingText`), without relying on layer names.
         */
        private fun unwrapStyledChildWithMissingTextSlot(
            figma: ContainerNode,
            compose: ContainerNode,
            matchHints: LayoutMatchHints
        ): Pair<ContainerNode, LayoutNode>? {
            if (figma.direction.knownValue() != LayoutDirection.VERTICAL) return null
            if (!isNeutralInnerContainer(figma, matchHints)) return null
            val stripped = stripChildDesignShadowLayers(figma.children, matchHints)
            if (stripped.size != 2) return null
            val primary = stripped[0] as? ContainerNode ?: return null
            val auxiliary = stripped[1]
            if (primary.style.isUnset) return null
            if (!isTextOnlyAuxiliaryLayer(auxiliary, matchHints, maxDepth = 2)) return null
            if (compose.style.isUnset || compose.isOverlayOrScrollable) return null
            // Keep items like NavigationRailItem (`[Icon, Text]`) paired with `[ActivePill, Label]`
            // rather than treating the label as a missing supporting-text slot.
            val composeVisual = filterVisualComposeNodes(compose.children)
            if (auxiliary is TextNode && composeVisual.lastOrNull() is TextNode) return null
            // Keep 2-layer Compose containers that already model [inputBox, supportingText].
            if (composeVisual.size == 2 && composeVisual[0] is ContainerNode && !(composeVisual[0] as ContainerNode).style.isUnset) {
                return null
            }
            return primary to auxiliary
        }

        private fun isTextOnlyAuxiliaryLayer(
            node: LayoutNode,
            matchHints: LayoutMatchHints,
            maxDepth: Int
        ): Boolean = when (node) {
            is TextNode -> true
            is ContainerNode -> maxDepth > 0 &&
                !node.isOverlay &&
                isUnstyledStaticContainer(node, matchHints) &&
                node.children.isNotEmpty() &&
                node.children.all { isTextOnlyAuxiliaryLayer(it, matchHints, maxDepth - 1) }
            else -> false
        }

        /**
         * Folds the wrappers of both containers so their children can be paired. Each step reads the result
         * of the steps before it, so the order must not change:
         * 1. Leave out design shadows and a painted background shape, see [withoutBackdrop].
         * 2. Fold single-child wrappers, first in Compose and then in the design, see [foldWrappers].
         * 3. Turn margin and grouping frames into spacing, see [foldGrouping].
         * 4. Move the design's remaining padding to where Compose has it, see [alignDesignPadding].
         *
         * @return The Compose container and the design container to compare, with a design label
         * that grouping left without a Compose partner.
         */
        private fun prepareContainerPair(
            figma: ContainerNode,
            compose: ContainerNode,
            context: ValidationContext
        ): PreparedContainerPair {
            val hints = context.run.matchHints
            val surfaces = withoutBackdrop(figma, compose, context)
            val folded = foldWrappers(surfaces.contentFigma, surfaces.compose, hints, context.parent.isTopAppBar)
            val grouped = foldGrouping(folded.contentFigma, folded.compose, hints)
            return grouped.copy(contentFigma = alignDesignPadding(grouped.contentFigma, grouped.compose, hints))
        }

        /** Leaves out design shadow layers, and a background shape that the code draws as a picture. */
        private fun withoutBackdrop(
            figma: ContainerNode,
            compose: ContainerNode,
            context: ValidationContext
        ): PreparedContainerPair {
            val hints = context.run.matchHints
            val strippedOuter = stripDesignShadowLayers(figma, hints)
            val surface = strippedOuter.copy(children = stripChildDesignShadowLayers(strippedOuter.children, hints))
            // A round button drawn as `Box { Image(circle); Image(icon) }` has its circle in the code as a
            // picture, so both the picture and the paint of the design shape are left out.
            val composeContent = DrawnBackdrop.withoutPicture(figma, compose, hints)
            val design = if (composeContent === compose) surface
                else DrawnBackdrop.withoutSurfacePaint(surface, compose, context)
            return PreparedContainerPair(composeContent, design)
        }

        /** Folds single-child wrappers on both sides. The design is folded to fit the folded Compose container. */
        private fun foldWrappers(
            figma: ContainerNode,
            compose: ContainerNode,
            hints: LayoutMatchHints,
            isTopAppBarSlot: Boolean
        ): PreparedContainerPair {
            val foldedCompose = foldSingleChildComposeContainer(
                // `Column { Row(); HorizontalDivider() }` against a design frame with a stroke is
                // compared as the column with a border, so the row pairs with the frame's child.
                compose = foldEdgeDividerIntoBorder(compose, figma),
                figma = figma,
                matchHints = hints,
                isTopAppBarSlot = isTopAppBarSlot
            ) as ContainerNode
            val foldedFigma = foldSingleChildFigmaContainer(figma, foldedCompose, hints) as ContainerNode
            return PreparedContainerPair(foldedCompose, foldedFigma)
        }

        /**
         * Turns frames that only group children or hold a margin into spacing on both sides. The margins stay
         * when a wrapped section matches on both sides, see [SiblingMarginAlignment.hasMatchingWrappedSection].
         */
        private fun foldGrouping(
            figma: ContainerNode,
            compose: ContainerNode,
            hints: LayoutMatchHints
        ): PreparedContainerPair {
            val keepWrappedMargin = SiblingMarginAlignment.hasMatchingWrappedSection(figma, compose, hints)
            val unwrappedCompose = foldComposeSameDirectionRepeatWrappers(compose, figma, hints)
            if (keepWrappedMargin) return PreparedContainerPair(unwrappedCompose, figma)
            val foldedCompose = foldComposeTextMainAxisMargins(unwrappedCompose, figma)
            val grouped = foldFigmaGroupingWrappers(figma, foldedCompose, hints)
            return PreparedContainerPair(foldedCompose, grouped.container, grouped.missingLabel)
        }

        /** Moves padding on the design's icon box, trailing group and edge children to where Compose has it. */
        private fun alignDesignPadding(
            figma: ContainerNode,
            compose: ContainerNode,
            hints: LayoutMatchHints
        ): ContainerNode {
            val iconBox = normalizeFigmaIconBoxContainer(figma, compose, hints)
            val separated = separateTrailingGroup(iconBox, compose, hints)
            // `Row(Modifier.padding(end = 16.dp)) { ...; Row { ... } }` against a design row whose last
            // child holds the 16dp end inset: the inset is moved onto the design row before pairing.
            return moveEdgeChildInsetToParent(
                stripDesignShadowLayers(separated, hints), compose, ValidationContext.DESIGN_ROUNDING_DP
            )
        }

        /**
         * Returns the design container the rules compare with the Compose container. Padding that only
         * centres a text slot is removed, and so is padding where the code centres its content in the
         * same outer size, see [CentredInset]. A container placed by position without Auto Layout gets
         * the inset its position implies.
         */
        private fun resolveDesignForRules(
            contentFigma: ContainerNode,
            compose: ContainerNode,
            effectiveCompose: ContainerNode,
            context: ValidationContext,
            centeredSlot: Boolean
        ): ContainerNode {
            val design = when {
                centeredSlot -> withoutCenteredTextPadding(contentFigma)
                // A design child that fills a centred row with equal top and bottom padding sits where
                // a hugging child centred by `verticalAlignment = CenterVertically` sits.
                isCenteredFillLikeHug(contentFigma, effectiveCompose, context) ->
                    withComposeVerticalPlacement(contentFigma, effectiveCompose)
                else -> contentFigma
            }.let { CentredInset.remove(it, effectiveCompose, context) }
            // A frame without Auto Layout places this child by position, not by padding.
            val freeParent = context.parent.freePositionParent
            val sectionBounds = context.pair.sectionBounds
            return when {
                context.run.matchHints.compose.navigationRegion(compose) != null -> design
                // A row of loose layers, e.g. `Icon, Text, Icon` for a padded `Row`, is placed from the
                // edges of the painted card, not from the design group that hugs its layers.
                sectionBounds != null && design.direction.knownValue() == LayoutDirection.HORIZONTAL ->
                    FreePositionPlacement.withSurfaceInset(
                        design, effectiveCompose, sectionBounds, context.parent.surfaceBounds, context.run.matchHints
                    )
                freeParent == null -> design
                else -> FreePositionPlacement.withPositionInset(
                    design, compose, effectiveCompose, freeParent, context.run.matchHints, ValidationContext.DESIGN_ROUNDING_DP,
                    sectionBounds
                )
            }
        }

        /**
         * Returns `true` for a Compose bar whose children are slots, such as a Material `TopAppBar`
         * or a custom bar marked as a navigation region, e.g. the row inside `AppTopBar(...)`.
         *
         * @param compose Compose container to check.
         * @param hints Comparison hints holding the marked navigation regions.
         */
        private fun isBarContainer(compose: LayoutNode, hints: LayoutMatchHints): Boolean =
            (compose as? ContainerNode)?.role == ContainerRole.TOP_APP_BAR || hints.compose.navigationRegion(compose) != null

        /** Identifies an undecorated input slot whose sole optional label is centered by its Compose row. */
        private fun hasCenteredTextSlot(
            figma: ContainerNode,
            compose: ContainerNode,
            steps: List<ChildAlignmentStep>,
            context: ValidationContext
        ): Boolean {
            if (!context.parent.composeCentersTextVertically || !compose.isPlainStack ||
                compose.constraints.weight.knownValue()?.fill?.knownValue() != true ||
                compose.constraints.vertical != IrValue.Absent ||
                !isConfirmedUndecorated(figma, context.run.matchHints)
            ) return false
            val pair = steps.singleOrNull() as? ChildAlignmentStep.MatchedPair ?: return false
            val design = pair.figma as? TextNode ?: return false
            val label = pair.compose as? TextNode ?: return false
            if (!label.isOptional || design.text != label.text || label.text.isBlank()) return false
            val padding = figma.padding.knownValue() ?: return false
            return padding.isZeroOn(LayoutAxis.HORIZONTAL) && hasEqualPadding(padding, LayoutAxis.VERTICAL) &&
                LayoutAxis.VERTICAL.edges.none { edge -> padding.effectiveDp(edge).knownValue()?.let { it < 0f } == true }
        }

        /** Removes the symmetric space supplied by the surrounding row's center alignment. */
        private fun withoutCenteredTextPadding(figma: ContainerNode): ContainerNode =
            figma.copy(padding = IrValue.Known(PaddingValues()))

        /**
         * Returns `true` when a design child and a Compose child place their content at the same
         * vertical position inside a row, although their raw padding and sizing differ.
         *
         * The design child fills the row's height (FILL, or a fixed height equal to the row's measured
         * height), has equal top and bottom padding and centres its
         * content vertically. The Compose child hugs its content inside a `Row` with
         * `verticalAlignment = CenterVertically` and has equal (or no) top and bottom padding. Both put
         * the content in the middle of the row, so only the horizontal values are still compared.
         * A design child with a background or border is kept as it is, because its filled height is visible.
         *
         * @param figma Design container paired with [compose].
         * @param compose Compose container paired with [figma].
         * @param context Context of the pair, with the parent directions on both sides.
         * @return `true` when the vertical padding and sizing of [figma] should be read from [compose].
         */
        private fun isCenteredFillLikeHug(
            figma: ContainerNode,
            compose: ContainerNode,
            context: ValidationContext
        ): Boolean {
            if (!context.parent.composeCentersTextVertically ||
                context.parent.direction.knownValue() != LayoutDirection.HORIZONTAL
            ) return false
            if (!fillsParentHeight(figma, context)) return false
            if (figma.style.background != IrValue.Absent || figma.style.border != IrValue.Absent) return false
            // Content is centred on the vertical axis: counter CENTER in a row, primary CENTER in a column.
            val centersContent = when (figma.direction.knownValue()) {
                LayoutDirection.HORIZONTAL -> figma.alignment.counter.knownValue() == CounterAlignment.CENTER
                LayoutDirection.VERTICAL -> figma.alignment.primary.knownValue() == PrimaryAlignment.CENTER
                else -> false
            }
            if (!centersContent) return false
            val composeVertical = compose.constraints.vertical
            if (composeVertical != IrValue.Absent && composeVertical.knownValue() != SizingRule.HUG) return false
            val figmaPadding = figma.padding.knownValue() ?: return false
            if (!hasEqualPadding(figmaPadding, LayoutAxis.VERTICAL)) return false
            val composePadding = compose.padding.knownOrZero() ?: return false
            return hasEqualPadding(composePadding, LayoutAxis.VERTICAL)
        }

        /**
         * Returns the ID of the one child that alone sets the height of a hugging design row. A row
         * that hugs a 40dp button and a 20dp text is 40dp tall because of the button, so the button
         * does not fill a height that something else gave the row.
         *
         * @param parentFigma Design parent of the pair being scheduled.
         * @param context Context holding the design bounds.
         * @return The child's ID, or `null` when the row's height is fixed, filled or set by several children.
         */
        private fun designHeightOwnerId(parentFigma: ContainerNode, context: ValidationContext): String? {
            if (parentFigma.direction.knownValue() != LayoutDirection.HORIZONTAL) return null
            if (parentFigma.constraints.vertical.knownValue() != SizingRule.HUG) return null
            val inner = innerDesignBounds(parentFigma, context.run.matchHints) ?: return null
            val rowHeight = inner.height
            val tallest = parentFigma.children.filter { child ->
                val bounds = context.run.matchHints.findDesignBounds(child) ?: return@filter false
                isWithinDesignRounding(bounds.height, rowHeight)
            }
            return tallest.singleOrNull()?.id
        }

        /**
         * Returns the measured bounds of [parentFigma] minus its padding: the space its children
         * share. A frame 375dp wide with 16dp padding on both sides gives a 343dp wide space.
         *
         * @param parentFigma Design parent of the pair being scheduled.
         * @param hints Hints holding the measured design bounds.
         * @return The inner bounds, or `null` when the bounds or the padding are not known.
         */
        private fun innerDesignBounds(parentFigma: ContainerNode, hints: LayoutMatchHints): DesignBounds? {
            val bounds = hints.findDesignBounds(parentFigma) ?: return null
            val padding = parentFigma.padding.knownOrZero()?.takeIf { it.contributions.isEmpty() } ?: return null
            return DesignBounds(
                left = bounds.left + padding.startDp,
                top = bounds.top + padding.topDp,
                right = bounds.right - padding.endDp,
                bottom = bounds.bottom - padding.bottomDp
            )
        }

        /**
         * Returns where a `Box` that holds only one text places it horizontally, e.g. CENTER for
         * `Box(contentAlignment = Alignment.Center) { Text("Title") }`, or `null` for any other container.
         *
         * @param parentCompose Compose parent of the pair being scheduled.
         */
        private fun soleTextPlacement(parentCompose: LayoutNode): TextAlign? {
            if (parentCompose !is ContainerNode || parentCompose.direction.knownValue() != LayoutDirection.STACK) return null
            if (filterVisualComposeNodes(parentCompose.children).singleOrNull() !is TextNode) return null
            // A `Box` keeps its horizontal placement in the counter alignment.
            return parentCompose.alignment.counter.knownValue()?.toTextAlign()
        }

        /**
         * Returns `true` when the design child takes the full height of its row: it is set to FILL, or it
         * has a fixed height that equals the row's measured height, e.g. a 44dp tall child in a 44dp row.
         * A fixed child that alone gives a hugging row its height does not count: a 40dp button in a row
         * that is 40dp only because of the button keeps its own height, so it is still compared.
         *
         * @param figma Design child.
         * @param context Context holding the parent's measured bounds and the row's height owner.
         */
        private fun fillsParentHeight(figma: ContainerNode, context: ValidationContext): Boolean {
            val vertical = figma.constraints.vertical.knownValue()
            if (vertical is SizingRule.FILL) return true
            val fixedDp = vertical?.fixedDpOrNull() ?: return false
            if (figma.id != null && figma.id == context.parent.designHeightOwnerId) return false
            val parent = context.parent.designBounds ?: return false
            return isWithinDesignRounding(fixedDp, parent.height)
        }

        /**
         * Copies the Compose child's top and bottom padding and vertical sizing onto the design child.
         * Start and end padding stay from the design, so a horizontal difference is still reported.
         *
         * @param figma Design container accepted by [isCenteredFillLikeHug].
         * @param compose Compose container paired with [figma].
         * @return The design container used for the pair's rules.
         */
        private fun withComposeVerticalPlacement(figma: ContainerNode, compose: ContainerNode): ContainerNode {
            val figmaPadding = figma.padding.knownValue() ?: return figma
            val composePadding = compose.padding.knownValue() ?: PaddingValues()
            val padding = figmaPadding.copy(
                topDp = composePadding.effectiveDp(PaddingEdge.TOP).knownValue() ?: 0f,
                bottomDp = composePadding.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: 0f,
                contributions = figmaPadding.contributions - PaddingEdge.TOP - PaddingEdge.BOTTOM
            )
            return figma.copy(
                padding = IrValue.Known(padding),
                constraints = figma.constraints.copy(vertical = compose.constraints.vertical)
            )
        }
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
                composeChildren = adjustComposeChildrenForHoistedOverlays(parentCompose, parentCompose, composeChildren),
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
            val parentContext = context.withParent(
                direction = parentFigma.direction,
                containerLabel = parentFigma.name ?: parentCompose.name,
                siblingCount = parentFigma.children.size,
                // A custom bar marked as navigation, e.g. `AppTopBar { Row { Box(weight) ... } }`, has slots too.
                isTopAppBar = isBarContainer(parentCompose, context.run.matchHints),
                parentFigmaPrimaryAlignment = parentFigma.alignment.primary
            )
            val childContext = (if (parentCompose is ContainerNode) {
                parentContext.withComposeWidthForChildren(parentCompose)
            } else parentContext.copy(parent = parentContext.parent.copy(composeMaxWidthDp = null, isVerticalLazyList = false)))
                .let { ctx ->
                    ctx.copy(
                        parent = ctx.parent.copy(
                            designBounds = innerDesignBounds(parentFigma, context.run.matchHints),
                            designHeightOwnerId = designHeightOwnerId(parentFigma, context)
                        )
                    )
                }
            val figmaWeightCount = parentFigma.children.count { it.constraints.weight is IrValue.Known }
            val parentIsScaffold = (parentCompose as? ContainerNode)?.role == ContainerRole.SCAFFOLD
            val lastFlowStep = steps.lastOrNull { step ->
                step is ChildAlignmentStep.MatchedPair && !step.compose.isOverlay && !step.figma.isOverlay
            }
            val slotContext = childContext.copy(
                parent = childContext.parent.copy(
                    composeCentersTextVertically = parentCompose is ContainerNode &&
                        parentCompose.direction.knownValue() == LayoutDirection.HORIZONTAL &&
                        parentCompose.alignment.counter.knownValue() == CounterAlignment.CENTER,
                    freePositionParent = FreePositionPlacement.parentFor(parentFigma, parentCompose, context.run.matchHints),
                    composeTextPlacement = soleTextPlacement(parentCompose),
                    surfaceBounds = context.pair.loopItemSurface,
                    figmaWeightCount = figmaWeightCount,
                    isScaffold = parentIsScaffold
                ),
                pair = childContext.pair.copy(compareTextInSharedSlot = centeredTextSlot)
            )
            val iterator = steps.listIterator(steps.size)
            while (iterator.hasPrevious()) {
                when (val step = iterator.previous()) {
                    is ChildAlignmentStep.MatchedPair -> {
                        // A section of loose design layers carries its own bounds.
                        val pairContext = slotContext.copy(
                            pair = slotContext.pair.copy(
                                sectionBounds = step.designBounds ?: slotContext.pair.sectionBounds,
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
         * The groups share a set of findings already reported for this repeat.
         */
        private fun scheduleMatchedRepeat(
            parentFigma: ContainerNode,
            repeat: RepeatNode,
            matchedGroups: List<List<LayoutNode>>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val knownCount = repeat.count.knownValue()
            if (knownCount != null && matchedGroups.size != knownCount) {
                collector.add(
                    LayoutDiagnostic(
                        ruleId = RULE_REPEAT_COUNT_MISMATCH,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Expected $knownCount repeated item(s) from Compose loop, but found ${matchedGroups.size} matching item(s) in Figma.",
                        expected = knownCount.toString(),
                        actual = matchedGroups.size.toString()
                    ).withNodes(parentFigma, repeat)
                )
            }

            if (repeat.nodes.size >= 2 &&
                repeat.nodes.last().isOptional &&
                isDividerNode(repeat.nodes.last()) &&
                matchedGroups.size >= 2 &&
                matchedGroups.all { it.size < repeat.nodes.size }
            ) {
                val extraDivider = repeat.nodes.last()
                val leaf = (extraDivider as? ContainerNode)?.children?.singleOrNull() ?: extraDivider
                collector.add(buildExtraNode(parentFigma, leaf))
            }

            val seenKeys = LinkedHashSet<DiagnosticCollector.DiagnosticKey>()
            for (groupIndex in matchedGroups.indices.reversed()) {
                val group = matchedGroups[groupIndex]
                pending.addLast {
                    val iterationCollector = DiagnosticCollector()
                    // Add the merge first so all node checks in this group run before it.
                    pending.addLast {
                        collector.addAllDeduplicated(iterationCollector.diagnostics(), seenKeys)
                    }
                    val pairCount = minOf(group.size, repeat.nodes.size)
                    for (index in (pairCount - 1) downTo 0) {
                        schedulePair(group[index], repeat.nodes[index], context, iterationCollector)
                    }
                }
            }
        }
    }

    /**
     * A container pair during and after wrapper folding, see [Traversal.prepareContainerPair].
     *
     * @property compose Compose container to compare.
     * @property contentFigma Design container to compare.
     * @property missingLabel Design text that grouping kept apart because Compose has no partner for it.
     */
    private data class PreparedContainerPair(
        val compose: ContainerNode,
        val contentFigma: ContainerNode,
        val missingLabel: TextNode? = null
    )

    /**
     * Builds the diagnostic for a pair whose node types differ, e.g. a text against a container.
     */
    private fun buildTypeMismatch(figma: LayoutNode, compose: LayoutNode): LayoutDiagnostic {
        val expected = describeType(figma)
        val actual = describeType(compose)
        return LayoutDiagnostic(
            ruleId = RULE_NODE_TYPE_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected a Figma $expected node, but found a Compose $actual node at this position.",
            expected = expected,
            actual = actual
        ).withNodes(figma, compose)
    }

    /**
     * Returns `true` when [figma] is a picture that a modifier Alanna could not read may draw on
     * [parentCompose], e.g. the bike image of a design card against
     * `Box(Modifier.artworkLayer(R.drawable.bike, ...)) { Text("30% Off") }`.
     */
    private fun mayBeDrawnByUnreadModifier(figma: LayoutNode, parentCompose: LayoutNode): Boolean =
        parentCompose is ContainerNode && parentCompose.hasUnreadModifier &&
            figma is LeafNode && figma.kind in MODIFIER_DRAWN_KINDS

    private fun buildMissingNode(figma: LayoutNode, parentCompose: LayoutNode): LayoutDiagnostic {
        val expected = describeNode(figma)
        return LayoutDiagnostic(
            ruleId = RULE_MISSING_NODE_ERROR,
            severity = DiagnosticSeverity.ERROR,
            message = "Figma child $expected has no matching Compose node.",
            expected = expected
        ).withNodes(figma, parentCompose)
    }

    private fun buildExtraNode(parentFigma: ContainerNode, compose: LayoutNode): LayoutDiagnostic {
        val actual = describeNode(compose)
        return LayoutDiagnostic(
            ruleId = RULE_EXTRA_NODE_WARNING,
            severity = DiagnosticSeverity.WARNING,
            message = "Compose child $actual has no matching Figma node.",
            actual = actual
        ).withNodes(parentFigma, compose)
    }

    private fun describeNode(node: LayoutNode): String {
        val label = (node as? TextNode)?.text?.ifBlank { null } ?: node.name
        val type = describeType(node)
        return if (label.isNullOrBlank()) type else "'$label' ($type)"
    }

    private fun describeType(node: LayoutNode): String = when (node) {
        is ContainerNode -> "container"
        is TextNode -> "text"
        is LeafNode -> "leaf (${node.kind.name})"
        is ChoiceNode -> "choice"
        is RepeatNode -> "repeat"
    }

    companion object {
        private const val MAX_ROOT_UNWRAP_HOPS: Int = 2

        /** Finding recorded when the known Compose repeat count differs from the number of Figma groups. */
        const val RULE_REPEAT_COUNT_MISMATCH: String = "REPEAT_COUNT_MISMATCH"

        /** Finding recorded when a Compose child has no matching Figma child. */
        const val RULE_EXTRA_NODE_WARNING: String = "EXTRA_NODE_WARNING"

        /** Finding recorded when a Figma child has no matching Compose child. */
        const val RULE_MISSING_NODE_ERROR: String = "MISSING_NODE_ERROR"

        /** Property name of a design layer that was not compared. */
        private const val LAYER_PROPERTY = "layer"

        /** Why a design picture under an unread modifier was not compared. */
        private const val UNREAD_MODIFIER_REASON =
            "The Compose modifier chain could not be fully read and may draw this picture"

        /** Design leaf kinds a modifier can draw, e.g. with `drawBehind { drawImage(...) }`. */
        private val MODIFIER_DRAWN_KINDS = setOf(LeafKind.IMAGE, LeafKind.ICON)

        /** Finding recorded when children at the same matched position have incompatible types. */
        const val RULE_NODE_TYPE_MISMATCH: String = "NODE_TYPE_MISMATCH"
    }
}

/**
 * Excludes direct child layers confirmed to cast surface drop shadows from [container] during diffing,
 * while preserving the original Figma IR tree for `--dump-ir=figma`.
 *
 * @param container Figma container node being prepared for evaluation or alignment.
 * @param hints Layout match hints indexed by Figma layer ID.
 * @return [container] without confirmed `shadowLayerIds`, or [container] unchanged if none apply.
 */
internal fun stripDesignShadowLayers(
    container: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode {
    val shadowIds = hints.findDesignSection(container)?.shadowLayerIds
    if (shadowIds.isNullOrEmpty()) return container
    return container.copy(children = container.children.filterNot { it.id in shadowIds })
}

/**
 * Strips confirmed surface shadow layers from each direct [ContainerNode] child in [children]
 * so sibling matching and single-child topology checks observe true visible content counts.
 *
 * @param children Direct Figma children before sibling alignment.
 * @param hints Layout match hints indexed by Figma layer ID.
 * @return Child list with confirmed shadow layers excluded from direct container children.
 */
internal fun stripChildDesignShadowLayers(
    children: List<LayoutNode>,
    hints: LayoutMatchHints
): List<LayoutNode> {
    if (hints.designSections.isEmpty()) return children
    return children.map { child ->
        if (child is ContainerNode) stripDesignShadowLayers(child, hints) else child
    }
}
