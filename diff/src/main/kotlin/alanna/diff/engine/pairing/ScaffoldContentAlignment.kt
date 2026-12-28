package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.knownValue
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ProjectedSectionSpacing
import alanna.diff.engine.folding.findFigmaMarginWrapper
import alanna.diff.engine.folding.isConfirmedUndecorated
import alanna.diff.engine.scoring.countSharedKnownTexts
import alanna.diff.engine.scoring.hasTwoSharedTemplatePrefixes
import alanna.diff.engine.scoring.minimumRepeatTemplateScore
import alanna.diff.engine.scoring.scoreRepeatTemplateGroup

/**
 * Aligns an imported content frame with a vertical lazy list and a separate Scaffold bottom bar.
 * The Figma tree stays intact. Only the comparison uses the open frame and each section's original position.
 */
internal object ScaffoldContentAlignment {
    /** Reports a visible fixed section moving across a repeated section. */
    const val RULE_CHILD_ORDER_MISMATCH = "CHILD_ORDER_MISMATCH"

    private val vertical = IrValue.Known(LayoutDirection.VERTICAL)

    /**
     * Replaces an already paired lazy content area when there is evidence for both the fixed
     * content and the repeated items inside its Figma grouping frame.
     */
    fun align(
        steps: List<ChildAlignmentStep>,
        scaffold: ContainerNode,
        hints: LayoutMatchHints
    ): List<ChildAlignmentStep> {
        if (hints.designSections.isEmpty()) return steps
        val bottomBar = steps.mapNotNull { step ->
            val container = (step as? ChildAlignmentStep.UnmatchedCompose)?.compose as? ContainerNode
            if (container != null && hints.compose.isBottomBar(container)) container else null
        }.singleOrNull()
        val hasDirectBottomBarMatch = steps.any {
            it is ChildAlignmentStep.MatchedPair && hints.compose.isBottomBar(it.compose)
        }
        val candidates = steps.mapNotNull { step ->
            val pair = step as? ChildAlignmentStep.MatchedPair ?: return@mapNotNull null
            projectContent(pair, bottomBar, if (hasDirectBottomBarMatch) null else scaffold, hints)
                ?.let { ContentReplacement(pair, it) }
        }
        val replacement = when (candidates.size) {
            0 -> recoverHiddenSection(steps, hints) ?: return steps
            1 -> candidates.single()
            else -> return steps
        }
        return replaceContent(steps, replacement, bottomBar)
    }

    /**
     * Returns [steps] with the paired content area replaced by its opened form, and the bottom bar found inside
     * the content frame paired in its own place, or last when Compose has no unpaired bar.
     */
    private fun replaceContent(
        steps: List<ChildAlignmentStep>,
        replacement: ContentReplacement,
        bottomBar: ContainerNode?
    ): List<ChildAlignmentStep> {
        val bottomBarPair = replacement.projection.bottomBar
        return buildList {
            for (step in steps) {
                when {
                    step === replacement.original -> {
                        add(replacement.projection.content)
                        if (replacement.replacedFooter && bottomBarPair != null) add(bottomBarPair)
                    }
                    step === replacement.unmatchedContent -> Unit
                    bottomBarPair != null &&
                        step is ChildAlignmentStep.UnmatchedCompose && step.compose === bottomBar ->
                        add(bottomBarPair)
                    else -> add(step)
                }
            }
            if (bottomBarPair != null && bottomBar == null && !replacement.replacedFooter) add(bottomBarPair)
        }
    }

    /** Reassigns a grouping frame matched to the footer when it uniquely accounts for the list and footer. */
    private fun recoverHiddenSection(steps: List<ChildAlignmentStep>, hints: LayoutMatchHints): ContentReplacement? {
        val unmatched = steps.filterIsInstance<ChildAlignmentStep.UnmatchedCompose>()
            .singleOrNull { (it.compose as? ContainerNode)?.isLazyContainer == true } ?: return null
        val footerPair = steps.filterIsInstance<ChildAlignmentStep.MatchedPair>()
            .singleOrNull { hints.compose.isBottomBar(it.compose) } ?: return null
        val footer = footerPair.compose as? ContainerNode ?: return null
        val content = ChildAlignmentStep.MatchedPair(footerPair.figma, unmatched.compose)
        val projection = projectContent(content, footer, null, hints) ?: return null
        if (projection.content.fixedPair != null || projection.bottomBar == null) return null
        if (projection.content.unpairedSections.isNotEmpty()) return null
        return ContentReplacement(footerPair, projection, unmatchedContent = unmatched)
    }

    /**
     * Opens one neutral frame only when its fixed and repeated sections have separate counterparts.
     */
    private fun projectContent(
        pair: ChildAlignmentStep.MatchedPair,
        bottomBar: ContainerNode?,
        scaffold: ContainerNode?,
        hints: LayoutMatchHints
    ): ContentProjection? {
        val figma = pair.figma as? ContainerNode ?: return null
        val compose = pair.compose as? ContainerNode ?: return null
        if (figma.direction != vertical || compose.direction != vertical || !compose.isLazyContainer) return null
        val sections = findGroupedSections(figma, hints) ?: return null
        val repeat = compose.children.filterIsInstance<RepeatNode>().singleOrNull() ?: return null
        val fixed = findFixedSection(sections, compose, hints)
        val repeated = findRepeatedSection(sections.filter { it !== fixed?.figma }, repeat, hints) ?: return null

        val remaining = sections.filter { it !== fixed?.figma && it !== repeated }
        val footer = findBottomBar(remaining, bottomBar, hints)
            ?: scaffold?.let { findBottomBarByForm(remaining, it, hints) }
        val content = ContentSections(sections, repeat, repeated, remaining, footer)
        return if (fixed == null) projectWithoutFixedSection(figma, compose, content, hints)
            else projectWithFixedSection(figma, compose, content, fixed, hints)
    }

    /** Returns the containers inside the neutral frame that is the only child of [figma], or `null` for other content. */
    private fun findGroupedSections(figma: ContainerNode, hints: LayoutMatchHints): List<ContainerNode>? {
        val shell = figma.children.singleOrNull() as? ContainerNode ?: return null
        if (!isOpenGroupingFrame(shell, hints)) return null
        val sections = shell.children.filterIsInstance<ContainerNode>()
        return sections.takeIf { it.size == shell.children.size && it.size in 2..MAX_DIRECT_SECTIONS }
    }

    /** Opens the grouped list together with the fixed section beside it, and reports when the two have changed places. */
    private fun projectWithFixedSection(
        figma: ContainerNode,
        compose: ContainerNode,
        content: ContentSections,
        fixed: FixedSection,
        hints: LayoutMatchHints
    ): ContentProjection {
        val repeated = content.repeated
        val orderedSections = orderVertically(fixed.figma, repeated, hints)
        val orderMismatch = compareContentOrder(orderedSections, fixed, repeated, content.repeat, compose)
        val sequence = when {
            orderedSections == null -> content.all.filter { it === fixed.figma || it === repeated }
            // Once the move is reported, compare the real counterparts without cascading missing items.
            orderMismatch != null -> orderedSections.reversed()
            else -> orderedSections
        }
        return ContentProjection(
            content = ChildAlignmentStep.GroupedContent(
                figma, compose,
                figmaChildren = sequence.flatMap { section ->
                    if (section === repeated) section.children else listOf(section)
                },
                unpairedSections = content.remaining.filter { it !== content.footer?.section },
                siblingDirection = if (orderedSections != null) vertical
                    else IrValue.Unknown("Design sections lack a clear vertical order"),
                orderMismatch = orderMismatch,
                fixedPair = if (fixed.matchedByPrefixes || fixed.compose.isOptional)
                    ChildAlignmentStep.MatchedPair(fixed.figma, fixed.compose)
                    else null,
                sectionSpacing = findSectionSpacing(repeated, compose, hints)
            ),
            bottomBar = content.footer?.pair
        )
    }

    /** Opens the grouped list when the only other visible section is the independently matched footer. */
    private fun projectWithoutFixedSection(
        figma: ContainerNode,
        compose: ContainerNode,
        content: ContentSections,
        hints: LayoutMatchHints
    ): ContentProjection? {
        val footer = content.footer
        if (footer == null || content.remaining.singleOrNull() !== footer.section) return null
        if (compose.children.none { it is ContainerNode && it.isOptional }) return null
        if (compose.children.any { it !== content.repeat && !it.isOptional }) return null
        return ContentProjection(
            content = ChildAlignmentStep.GroupedContent(
                figma, compose, content.repeated.children, emptyList(), vertical, orderMismatch = null,
                sectionSpacing = findSectionSpacing(content.repeated, compose, hints)
            ),
            bottomBar = footer.pair
        )
    }

    /** Carries an opened group's fixed gaps to its wrapped items that have a preceding sibling. */
    private fun findSectionSpacing(
        design: ContainerNode,
        compose: ContainerNode,
        hints: LayoutMatchHints
    ): ProjectedSectionSpacing? {
        val designGap = (design.spacing.knownValue() as? Spacing.Uniform)?.valueDp ?: return null
        if (compose.alignment.primary.knownValue() == PrimaryAlignment.SPACE_BETWEEN) return null
        val listSpacing = compose.spacing.knownValue() ?: return null
        if (listSpacing !is Spacing.Uniform && listSpacing !is Spacing.Token) return null
        val listGap = listSpacing.gapDp(0).knownValue() ?: return null
        val gaps = design.children.drop(1).mapNotNull { child ->
            val id = child.id ?: return@mapNotNull null
            val margin = findFigmaMarginWrapper(child, LayoutAxis.VERTICAL, hints) ?: return@mapNotNull null
            if (margin.start == 0f) return@mapNotNull null
            id to (designGap + margin.start)
        }.toMap()
        return if (gaps.isEmpty()) null else ProjectedSectionSpacing(gaps, listGap)
    }

    /**
     * Finds a fixed section by exact text first, then by a unique pair of literal template prefixes.
     * A conditional item can fill the section when its visible counterpart is unambiguous.
     */
    private fun findFixedSection(
        sections: List<ContainerNode>,
        compose: ContainerNode,
        hints: LayoutMatchHints
    ): FixedSection? {
        val fixedItems = compose.children.filterIsInstance<ContainerNode>()
        val exact = findUniqueFixedSection(sections, fixedItems) { figma, item ->
            countSharedKnownTexts(figma, item) > 0
        }
        if (exact != null) return exact
        return findUniqueFixedSection(sections, fixedItems) { figma, item ->
            hasTwoSharedTemplatePrefixes(figma, item, hints.compose)
        }?.copy(matchedByPrefixes = true)
    }

    /**
     * Leaves multiple matching section pairs unresolved.
     */
    private inline fun findUniqueFixedSection(
        sections: List<ContainerNode>,
        fixedItems: List<ContainerNode>,
        matches: (ContainerNode, ContainerNode) -> Boolean
    ): FixedSection? {
        var match: FixedSection? = null
        for (section in sections) {
            for (item in fixedItems) {
                if (!matches(section, item)) continue
                if (match != null) return null
                match = FixedSection(section, item)
            }
        }
        return match
    }

    /**
     * Identifies a visibly grouped repeated section using the shape of its first two items.
     * Some Figma imports place an item inside a same-direction margin frame.
     */
    private fun findRepeatedSection(
        sections: List<ContainerNode>,
        repeat: RepeatNode,
        hints: LayoutMatchHints
    ): ContainerNode? {
        val template = repeat.nodes.singleOrNull() as? ContainerNode ?: return null
        val minimumScore = minimumRepeatTemplateScore(repeat.nodes)
        return sections.singleOrNull { section ->
            section.direction == vertical && isConfirmedUndecorated(section, hints) &&
                section.children.size >= 2 &&
                section.children.take(2).all { child ->
                    child is ContainerNode && child.direction == template.direction &&
                        scoreRepeatTemplateGroup(listOf(child), repeat.nodes) >= minimumScore
                }
        }
    }

    /**
     * Pairs an unmatched Compose bottom bar with a unique Figma section sharing two known texts.
     */
    private fun findBottomBar(
        sections: List<ContainerNode>,
        bottomBar: ContainerNode?,
        hints: LayoutMatchHints
    ): BottomBarMatch? {
        if (bottomBar == null) return null
        return sections.mapNotNull { section ->
            val panel = resolveBottomBarPanel(section, hints)
            if (countSharedKnownTexts(panel, bottomBar) < 2) return@mapNotNull null
            BottomBarMatch(section, ChildAlignmentStep.MatchedPair(panel, bottomBar))
        }.singleOrNull()
    }

    /**
     * Recovers a marked footer branch only when its painted form has a unique counterpart.
     */
    private fun findBottomBarByForm(
        sections: List<ContainerNode>,
        scaffold: ContainerNode,
        hints: LayoutMatchHints
    ): BottomBarMatch? {
        val candidates = scaffold.children.filter(hints.compose::isBottomBar).flatMap { collectBottomBarBranches(it, 0) }
        var match: BottomBarMatch? = null
        for (section in sections) {
            val panel = resolveBottomBarPanel(section, hints)
            for (candidate in candidates) {
                if (!SiblingMarginAlignment.hasMatchingWrappedSection(panel, candidate, hints)) continue
                if (match != null) return null
                match = BottomBarMatch(section, ChildAlignmentStep.MatchedPair(panel, candidate))
            }
        }
        return match
    }

    /**
     * Reads concrete alternatives of a marked footer without descending into its normal children.
     */
    private fun collectBottomBarBranches(node: LayoutNode, depth: Int): List<ContainerNode> = when {
        node is ContainerNode -> listOf(node)
        node is ChoiceNode && depth < MAX_FOOTER_CHOICES -> node.branches.flatMap { branch ->
            branch.nodes.flatMap { collectBottomBarBranches(it, depth + 1) }
        }
        else -> emptyList()
    }

    /**
     * Reaches the actual footer when a neutral design margin surrounds it.
     */
    private fun resolveBottomBarPanel(section: ContainerNode, hints: LayoutMatchHints): ContainerNode {
        val inner = section.children.singleOrNull() as? ContainerNode
        return if (inner != null && isOpenGroupingFrame(section, hints)) inner else section
    }

    /**
     * Orders two distinct sections only when their original bounds do not overlap.
     */
    private fun orderVertically(
        first: ContainerNode,
        second: ContainerNode,
        hints: LayoutMatchHints
    ): List<ContainerNode>? {
        val firstBounds = hints.findDesignSection(first)?.verticalBounds ?: return null
        val secondBounds = hints.findDesignSection(second)?.verticalBounds ?: return null
        return when {
            firstBounds.bottom <= secondBounds.top -> listOf(first, second)
            secondBounds.bottom <= firstBounds.top -> listOf(second, first)
            else -> null
        }
    }

    /**
     * Reports a move relative to the repeat, with the Compose location of the moved section.
     */
    private fun compareContentOrder(
        orderedSections: List<ContainerNode>?,
        fixed: FixedSection,
        repeated: ContainerNode,
        repeat: RepeatNode,
        compose: ContainerNode
    ): LayoutDiagnostic? {
        if (orderedSections == null) return null
        val figmaFixedFirst = orderedSections.first() === fixed.figma
        val composeFixedFirst = compose.children.indexOfFirst { it === fixed.compose } <
            compose.children.indexOfFirst { it === repeat }
        if (figmaFixedFirst == composeFixedFirst) return null
        val fixedLabel = fixed.figma.name ?: "The fixed section"
        val repeatedLabel = repeated.name ?: "the repeated section"
        val expectedOrder = if (figmaFixedFirst) "before" else "after"
        val actualOrder = if (composeFixedFirst) "before" else "after"
        return LayoutDiagnostic(
            ruleId = RULE_CHILD_ORDER_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Figma places '$fixedLabel' $expectedOrder '$repeatedLabel', but Compose places it $actualOrder.",
            expected = "$fixedLabel $expectedOrder $repeatedLabel",
            actual = "$fixedLabel $actualOrder $repeatedLabel"
        ).withNodes(fixed.figma, fixed.compose)
    }

    /**
     * Requires a grouping frame without Auto Layout, clipping, decoration, or explicit padding.
     */
    private fun isOpenGroupingFrame(frame: ContainerNode, hints: LayoutMatchHints): Boolean =
        isConfirmedUndecorated(frame, hints) &&
            !frame.isOverlay && frame.direction is IrValue.Unknown &&
            (frame.padding == IrValue.Absent || frame.padding.knownValue() == PaddingValues())

    /**
     * A matched pair whose Compose side is replaced by the projected Scaffold content.
     */
    private data class ContentReplacement(
        val original: ChildAlignmentStep.MatchedPair,
        val projection: ContentProjection,
        val unmatchedContent: ChildAlignmentStep.UnmatchedCompose? = null
    ) {
        val replacedFooter: Boolean get() = unmatchedContent != null
    }

    /**
     * Scaffold content grouped for comparison, with the bottom bar pair when there is one.
     */
    private data class ContentProjection(
        val content: ChildAlignmentStep.GroupedContent,
        val bottomBar: ChildAlignmentStep.MatchedPair?
    )

    /**
     * The sections of an opened content frame, sorted by what they stand for.
     *
     * @property all Every section, in layer order.
     * @property repeat Compose loop of the lazy list.
     * @property repeated Section holding the loop's items.
     * @property remaining Sections that are neither the fixed one nor [repeated].
     * @property footer Section in [remaining] paired with the bottom bar, if any.
     */
    private class ContentSections(
        val all: List<ContainerNode>,
        val repeat: RepeatNode,
        val repeated: ContainerNode,
        val remaining: List<ContainerNode>,
        val footer: BottomBarMatch?
    )

    /**
     * The design section paired with the Scaffold bottom bar.
     */
    private data class BottomBarMatch(
        val section: ContainerNode,
        val pair: ChildAlignmentStep.MatchedPair
    )

    /**
     * A design section paired with a fixed Compose section, such as a top or bottom bar.
     */
    private data class FixedSection(
        val figma: ContainerNode,
        val compose: ContainerNode,
        val matchedByPrefixes: Boolean = false
    )

    private const val MAX_DIRECT_SECTIONS = 6
    private const val MAX_FOOTER_CHOICES = 4
}
