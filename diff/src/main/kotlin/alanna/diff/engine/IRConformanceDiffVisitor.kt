package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.PaddingEdge
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectDirectSuggestedTokenWarnings

/**
 * Walks the Figma and Compose layout trees together (Terence Parr's External Visitor,
 * Pattern 13, A.21 §3).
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
class IRConformanceDiffVisitor(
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
            val viewport = withRootViewportDimensions(figma, context)
            val rootContext = viewport.copy(composeMaxWidthDp = context.composeMaxWidthDp ?: viewport.rootWidthDp)
            schedulePair(figma, effectiveCompose, rootContext, collector)
            while (pending.isNotEmpty()) {
                pending.removeLast().invoke()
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
            val sectionHints = context.matchHints.findDesignSection(figma)
            val widthDp = context.rootWidthDp
                ?: extractKnownFixedDp(figma.constraints.horizontal)
                ?: validViewportDpOrNull(sectionHints?.widthDp)
            val heightDp = context.rootHeightDp
                ?: extractKnownFixedDp(figma.constraints.vertical)
                ?: validViewportDpOrNull(sectionHints?.heightDp)
            return if (widthDp == context.rootWidthDp && heightDp == context.rootHeightDp) {
                context
            } else {
                context.copy(rootWidthDp = widthDp, rootHeightDp = heightDp)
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
            val fixed = rule.knownValue() as? SizingRule.FIXED ?: return null
            val dp = fixed.measure.knownValue()?.valueDp?.knownValue() ?: return null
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
                val innerExpandsSiblings = inner.children.size > 1 && outer.style == StyleProperties()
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
            if (outer.style != StyleProperties()) return null
            if (outer.padding != IrValue.Known(PaddingValues()) && outer.padding != IrValue.Absent) {
                return null
            }

            var primary: ContainerNode? = null
            val optionalSiblings = mutableListOf<LayoutNode>()
            for (child in outer.children) {
                if (child is LeafNode && child.kind == LeafKind.SPACER) continue
                // Partition children into optional dialog/choice siblings vs. the single primary container.
                when (child) {
                    is ChoiceNode if child.hasEmptyAlternative -> optionalSiblings.add(child)
                    is ContainerNode if child.isOptional -> optionalSiblings.add(child)
                    is ContainerNode if primary == null -> primary = child
                    else -> return null
                }
            }

            if (primary == null || optionalSiblings.isEmpty()) return null
            if (primary.name != "Scaffold" && primary.children.size < 2) return null
            if (hasOptionalSiblingSemanticMatch(figma, primary, optionalSiblings)) return null
            return primary
        }

        /**
         * Returns true when any direct child of [figma] shares stronger semantic signals (known texts
         * or non-generic layer names) with an optional sibling than with [primary] itself, preventing
         * false modal detection on shared button/form labels or unrelated `RepeatNode` structures (RC-16).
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
            scheduleAlignedChildren(stripDesignShadowLayers(figma, context.matchHints), choice, branch, context, collector)
        }

        /**
         * Resolves a [RepeatNode] when it appears directly as the target (e.g. a top-level loop).
         * Match the template against the container's children or use its first node for a single Figma node.
         */
        private fun visitSingleRepeat(
            figma: LayoutNode,
            repeat: RepeatNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            if (figma is ContainerNode) {
                val contentFigma = stripDesignShadowLayers(figma, context.matchHints)
                val alignableChildren = stripChildDesignShadowLayers(contentFigma.children, context.matchHints)
                val match = repeatNodeMatcher.match(repeat, alignableChildren, 0L, null, context.matchHints)
                val childContext = context.withParent(
                    direction = contentFigma.direction,
                    containerLabel = contentFigma.name ?: repeat.name,
                    siblingCount = contentFigma.children.size,
                    parentFigmaPrimaryAlignment = contentFigma.alignment.primary
                )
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
                val strippedOuter = stripDesignShadowLayers(figma, context.matchHints)
                val strippedChildren = stripChildDesignShadowLayers(strippedOuter.children, context.matchHints)
                val preparedFigma = strippedOuter.copy(children = strippedChildren)
                val effectiveCompose = foldSingleChildComposeContainer(
                    compose = compose,
                    figma = preparedFigma,
                    matchHints = context.matchHints,
                    isTopAppBarSlot = context.parentIsTopAppBar
                ) as ContainerNode
                val unfoldedFigma = foldSingleChildFigmaContainer(
                    figma = preparedFigma,
                    compose = effectiveCompose,
                    matchHints = context.matchHints
                ) as ContainerNode
                val keepWrappedMargin = SiblingMarginAlignment.hasMatchingWrappedSection(
                    unfoldedFigma,
                    effectiveCompose,
                    context.matchHints
                )
                val groupedFigma = if (keepWrappedMargin) FigmaGroupingFold(unfoldedFigma)
                    else foldFigmaGroupingWrappers(unfoldedFigma, effectiveCompose, context.matchHints)
                val foldedFigma = normalizeFigmaIconBoxContainer(
                    figma = groupedFigma.container,
                    compose = effectiveCompose,
                    matchHints = context.matchHints
                )
                val groupedPrices = separateTrailingGroup(foldedFigma, effectiveCompose, context.matchHints)
                val contentFigma = stripDesignShadowLayers(groupedPrices, context.matchHints)
                val alignableChildren = stripChildDesignShadowLayers(contentFigma.children, context.matchHints)
                val alignment = childAlignmentStrategy.alignWithMetadata(
                    figmaChildren = alignableChildren,
                    composeChildren = effectiveCompose.children,
                    figmaDirection = contentFigma.direction,
                    matchHints = context.matchHints,
                    isTopAppBarParent = effectiveCompose.name in TOP_APP_BAR_CONTAINER_NAMES
                )
                val siblingMargins = SiblingMarginAlignment.align(effectiveCompose, alignment.steps, context)
                val steps = siblingMargins?.steps ?: if (effectiveCompose.name == "Scaffold")
                    ScaffoldContentAlignment.align(alignment.steps, effectiveCompose, context.matchHints)
                    else alignment.steps
                val reportsMissingLabel = groupedFigma.missingLabel != null && steps.any {
                    it is ChildAlignmentStep.UnmatchedFigma && it.figma === groupedFigma.missingLabel
                }
                val evaluationContext = if (alignment.unwrappedComposeWrappers || reportsMissingLabel ||
                    hasNestedBottomBar(contentFigma, steps, alignment, context.matchHints.compose)
                ) {
                    context.copy(skipChildCountCheck = true)
                } else {
                    context
                }
                val centeredSlot = hasCenteredTextSlot(contentFigma, effectiveCompose, steps, context)
                val designForRules = if (centeredSlot) withoutCenteredTextPadding(contentFigma) else contentFigma
                collector.addAll(nodePairEvaluator.evaluate(designForRules, effectiveCompose, evaluationContext))
                siblingMargins?.gaps?.let(collector::addAll)
                scheduleAlignedSteps(contentFigma, effectiveCompose, steps, context, collector, centeredSlot)
                return
            }
            collector.addAll(nodePairEvaluator.evaluate(figma, compose, context))
        }

        /** Identifies an undecorated input slot whose sole optional label is centered by its Compose row. */
        private fun hasCenteredTextSlot(
            figma: ContainerNode,
            compose: ContainerNode,
            steps: List<ChildAlignmentStep>,
            context: ValidationContext
        ): Boolean {
            if (!context.parentComposeCentersTextVertically || compose.name != "Box" ||
                compose.constraints.weight.knownValue()?.fill?.knownValue() != true ||
                compose.constraints.vertical != IrValue.Absent ||
                context.matchHints.findDesignSection(figma)?.isUndecoratedFrame != true
            ) return false
            val pair = steps.singleOrNull() as? ChildAlignmentStep.MatchedPair ?: return false
            val design = pair.figma as? TextNode ?: return false
            val label = pair.compose as? TextNode ?: return false
            if (!label.isOptional || design.text != label.text || label.text.isBlank()) return false
            val padding = figma.padding.knownValue() ?: return false
            if (padding.effectiveDp(PaddingEdge.START).knownValue() != 0f ||
                padding.effectiveDp(PaddingEdge.END).knownValue() != 0f
            ) return false
            val top = padding.effectiveDp(PaddingEdge.TOP).knownValue() ?: return false
            val bottom = padding.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: return false
            return top >= 0f && bottom >= 0f && context.isWithinTolerance(top, bottom)
        }

        /** Removes the symmetric space supplied by the surrounding row's center alignment. */
        private fun withoutCenteredTextPadding(figma: ContainerNode): ContainerNode =
            figma.copy(padding = IrValue.Known(PaddingValues()))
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
            val contentFigma = stripDesignShadowLayers(step.figma, context.matchHints)
            val alignableStep = step.copy(
                figma = contentFigma,
                figmaChildren = stripChildDesignShadowLayers(step.figmaChildren, context.matchHints)
            )
            val children = alignGroupedChildren(alignableStep, context.matchHints)
            // The original frame's direct child count is unrelated to the number of visible list items.
            collector.addAll(nodePairEvaluator.evaluate(contentFigma, alignableStep.compose, context.copy(skipChildCountCheck = true)))
            alignableStep.orderMismatch?.let(collector::add)
            val missing = alignableStep.unpairedSections.map { ChildAlignmentStep.UnmatchedFigma(it) }
            scheduleAlignedSteps(
                contentFigma, alignableStep.compose, children + missing,
                context.copy(sectionSpacing = alignableStep.sectionSpacing), collector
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
            val existingPreDiffWarnings = context.preDiffWarnings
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
            val alignableChildren = stripChildDesignShadowLayers(parentFigma.children, context.matchHints)
            val steps = childAlignmentStrategy.alignWithMetadata(
                figmaChildren = alignableChildren,
                composeChildren = composeChildren,
                figmaDirection = parentFigma.direction,
                matchHints = context.matchHints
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
                isTopAppBar = parentCompose.name in TOP_APP_BAR_CONTAINER_NAMES,
                parentFigmaPrimaryAlignment = parentFigma.alignment.primary
            )
            val childContext = if (parentCompose is ContainerNode) {
                parentContext.withComposeWidthForChildren(parentCompose)
            } else parentContext.copy(composeMaxWidthDp = null, parentIsVerticalLazyList = false)
            val slotContext = childContext.copy(
                parentComposeCentersTextVertically = parentCompose is ContainerNode &&
                    parentCompose.direction.knownValue() == LayoutDirection.HORIZONTAL &&
                    parentCompose.alignment.counter.knownValue() == CounterAlignment.CENTER,
                compareTextInSharedSlot = centeredTextSlot
            )
            val iterator = steps.listIterator(steps.size)
            while (iterator.hasPrevious()) {
                when (val step = iterator.previous()) {
                    is ChildAlignmentStep.MatchedPair ->
                        schedulePair(step.figma, step.compose, slotContext, collector)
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
                        collector.add(buildMissingNode(step.figma, parentCompose))
                    }
                    is ChildAlignmentStep.UnmatchedCompose -> pending.addLast {
                        collector.add(buildExtraNode(parentFigma, step.compose))
                    }
                    is ChildAlignmentStep.SkippedOptionalCompose -> Unit
                }
            }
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

            val seenKeys = LinkedHashSet<DiagnosticCollector.DiagnosticKey>()
            for (groupIndex in matchedGroups.indices.reversed()) {
                val group = matchedGroups[groupIndex]
                pending.addLast {
                    val iterationCollector = DiagnosticCollector()
                    // Add the merge first so all node checks in this group run before it.
                    pending.addLast {
                        collector.addAllDeduplicated(iterationCollector.diagnostics(), seenKeys)
                    }
                    val template = repeat.nodes.listIterator(repeat.nodes.size)
                    while (template.hasPrevious()) {
                        val node = template.previous()
                        schedulePair(group[template.nextIndex()], node, context, iterationCollector)
                    }
                }
            }
        }
    }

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
