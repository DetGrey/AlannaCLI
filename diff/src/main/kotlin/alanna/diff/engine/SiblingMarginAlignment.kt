package alanna.diff.engine

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.knownValue
import alanna.diff.rules.SpacingToleranceRule

/**
 * Generalized sibling-margin alignment experiment (Option B): opens painted sections wrapped in an
 * undecorated Figma top-margin frame across any vertical container (not limited to bottom bars) and
 * reconciles a preceding Material surface's outer bottom margin with the container spacing.
 */
internal object SiblingMarginAlignment {
    private val vertical = IrValue.Known(LayoutDirection.VERTICAL)
    private val horizontal = IrValue.Known(LayoutDirection.HORIZONTAL)
    private val surfaceNames = setOf("Surface", "Card", "ElevatedCard", "OutlinedCard")

    /**
     * Replaces any supported margin-wrapped section pairs in [steps] and checks the combined outer
     * gap against the preceding sibling's outer bottom margin.
     */
    fun align(
        parent: ContainerNode,
        steps: List<ChildAlignmentStep>,
        context: ValidationContext
    ): Result? {
        if (parent.direction != vertical) return null
        val candidates = steps.mapIndexedNotNull { index, step ->
            val pair = step as? ChildAlignmentStep.MatchedPair ?: return@mapIndexedNotNull null
            resolveWrappedSection(pair, context.matchHints)?.let { IndexedValue(index, it) }
        }
        if (candidates.isEmpty()) return null

        val resolved = steps.toMutableList()
        val gaps = mutableListOf<LayoutDiagnostic>()
        for (candidate in candidates) {
            val previous = resolved.getOrNull(candidate.index - 1) as? ChildAlignmentStep.MatchedPair
            val surface = (previous?.compose as? ContainerNode)?.let { findOriginalSurface(it, parent.children) }
            val gap = previous?.let { compareOuterGap(parent, it, candidate.value, surface, context) }
            if (gap != null) gaps.add(gap)
            resolved[candidate.index] = candidate.value
            if (previous != null && surface != null) {
                resolved[candidate.index - 1] = previous.copy(compose = removeOuterBottom(previous.compose, surface))
            }
        }
        return Result(resolved, gaps)
    }

    /**
     * Returns `true` when [design] contains at least one margin-wrapped painted section that matches
     * a child container in [compose].
     */
    fun hasMatchingWrappedSection(design: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): Boolean {
        val composeForms = compose.children.filterIsInstance<ContainerNode>()
        val designMargins = design.children.filterIsInstance<ContainerNode>()
        return designMargins.any { margin ->
            composeForms.any { form -> resolveWrappedSection(ChildAlignmentStep.MatchedPair(margin, form), hints) != null }
        }
    }

    /**
     * Opens a vertical top-margin Figma wrapper only when its painted inner container corresponds
     * to the folded Compose container.
     */
    private fun resolveWrappedSection(
        pair: ChildAlignmentStep.MatchedPair,
        hints: LayoutMatchHints
    ): ChildAlignmentStep.MatchedPair? {
        val margin = pair.figma as? ContainerNode ?: return null
        val compose = pair.compose as? ContainerNode ?: return null
        if (!isVerticalMargin(margin, hints)) return null
        val inner = margin.children.singleOrNull() as? ContainerNode ?: return null
        if (inner.direction != vertical || inner.isOverlay || inner.isScrollable) return null
        val strippedInner = stripDesignShadowLayers(inner, hints)
        val effectiveCompose = foldSingleChildComposeContainer(compose, strippedInner, hints) as? ContainerNode ?: return null
        if (effectiveCompose.direction != vertical || effectiveCompose.isScrollable) return null
        if (!hasMatchingRows(strippedInner, strippedInner.children.filterIsInstance<ContainerNode>(), effectiveCompose)) {
            return null
        }
        return ChildAlignmentStep.MatchedPair(strippedInner, effectiveCompose)
    }

    /**
     * Restricts opening to undecorated vertical frames whose only declared padding is on `TOP`.
     */
    private fun isVerticalMargin(node: ContainerNode, hints: LayoutMatchHints): Boolean {
        if (node.direction != vertical || node.isOverlay || node.isScrollable ||
            hints.findDesignSection(node)?.isUndecoratedFrame != true
        ) return false
        val padding = node.padding.knownValue() ?: return false
        val top = padding.effectiveDp(PaddingEdge.TOP).knownValue() ?: return false
        return top > 0f && PaddingEdge.entries.all { edge ->
            edge == PaddingEdge.TOP || padding.effectiveDp(edge).knownValue() == 0f
        }
    }

    /**
     * Verifies row-level correspondence across 1 or more horizontal rows (or 1 matching row +
     * matching painted surface when an optional row is omitted).
     */
    private fun hasMatchingRows(
        form: ContainerNode,
        designChildren: List<ContainerNode>,
        compose: ContainerNode
    ): Boolean {
        val designRows = designChildren.filter { !it.isOverlay && it.direction == horizontal }
        val composeRows = compose.children.filterIsInstance<ContainerNode>()
        if (designRows.isEmpty() || composeRows.size !in 1..designRows.size ||
            composeRows.size != compose.children.size || composeRows.any { it.direction != horizontal }
        ) return false

        val labeledRows = designRows.map { design ->
            composeRows.filter { NodeSimilarityScorer.countSharedKnownTexts(design, it) > 0 }
        }
        if (labeledRows.any { it.size > 1 }) return false
        val anchored = labeledRows.flatten()
        if (anchored.isEmpty() || anchored.distinct().size != anchored.size) return false
        if (anchored.size == designRows.size) return true

        return hasMatchingSurface(form, compose)
    }

    /**
     * Uses known corner radius and solid background paint as independent evidence when an optional
     * row is absent in Compose.
     */
    private fun hasMatchingSurface(design: ContainerNode, compose: ContainerNode): Boolean {
        val radius = design.style.cornerRadius.knownValue() ?: return false
        if (radius != compose.style.cornerRadius.knownValue()) return false
        val designPaint = design.style.background.knownValue() as? BackgroundStyle.Solid ?: return false
        val composePaint = compose.style.background.knownValue() as? BackgroundStyle.Solid ?: return false
        val expected = designPaint.color.hexValue.knownValue() ?: return false
        val composeColor = composePaint.color
        return expected.equals(composeColor.hexValue.knownValue(), ignoreCase = true) ||
            (composeColor is ColorValue.TokenRef &&
                expected.equals(composeColor.resolvedDarkHex.knownValue(), ignoreCase = true))
    }

    /**
     * Compares the visible gap to the preceding sibling's outer bottom margin plus parent spacing.
     */
    private fun compareOuterGap(
        parent: ContainerNode,
        previous: ChildAlignmentStep.MatchedPair,
        section: ChildAlignmentStep.MatchedPair,
        originalSurface: ContainerNode?,
        context: ValidationContext
    ): LayoutDiagnostic? {
        val composePrevious = previous.compose as? ContainerNode ?: return null
        val designPrevious = previous.figma as? ContainerNode ?: return null
        val isOuterMargin = (composePrevious.direction == IrValue.Known(LayoutDirection.STACK) &&
            composePrevious.style == StyleProperties()) || originalSurface != null
        if (!isOuterMargin || designPrevious.style.background !is IrValue.Known ||
            composePrevious.isOverlay || designPrevious.isOverlay ||
            parent.alignment.primary.knownValue() == PrimaryAlignment.SPACE_BETWEEN
        ) return null
        val margin = (originalSurface ?: composePrevious).padding.knownValue()
            ?.effectiveDp(PaddingEdge.BOTTOM)?.knownValue() ?: return null
        val spacing = parent.spacing.knownValue() ?: return null
        if (spacing !is Spacing.Uniform && spacing !is Spacing.Token) return null
        val composeGap = spacing.gapDp(0).knownValue()?.plus(margin) ?: return null
        val previousBounds = context.matchHints.findDesignSection(designPrevious)?.verticalBounds ?: return null
        val formBounds = context.matchHints.findDesignSection(section.figma)?.verticalBounds ?: return null
        val designGap = formBounds.top - previousBounds.bottom
        if (designGap < 0f || context.isWithinTolerance(designGap, composeGap)) return null
        val expected = formatDp(designGap)
        val actual = formatDp(composeGap)
        return LayoutDiagnostic(
            ruleId = SpacingToleranceRule.SPACING_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected $expected between the preceding control and the form, found $actual.",
            expected = expected,
            actual = actual,
            sourceLocation = composePrevious.paddingLocations[PaddingEdge.BOTTOM]?.firstOrNull()
        ).withNodes(section.figma, composePrevious)
    }

    /** Locates the matched Material surface before layout folding, including inside a ChoiceNode branch. */
    private fun findOriginalSurface(pair: ContainerNode, siblings: List<LayoutNode>): ContainerNode? {
        if (pair.name !in surfaceNames) return null
        val candidates = siblings.asSequence().flatMap { sibling ->
            when (sibling) {
                is ChoiceNode -> sibling.branches.asSequence().flatMap { it.nodes.asSequence() }
                else -> sequenceOf(sibling)
            }
        }
        return candidates.filterIsInstance<ContainerNode>().singleOrNull { node ->
            node === pair || (pair.sourceLocation != null && node.name == pair.name &&
                node.sourceLocation == pair.sourceLocation)
        }
    }

    /** Removes the surface's outer bottom inset from the padding checked inside the painted control. */
    private fun removeOuterBottom(pair: ContainerNode, original: ContainerNode): ContainerNode {
        val padding = pair.padding.knownValue() ?: return pair
        val combined = padding.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: return pair
        val outer = original.padding.knownValue()?.effectiveDp(PaddingEdge.BOTTOM)?.knownValue() ?: return pair
        val inner = combined - outer
        if (outer <= 0f || inner < 0f) return pair
        return pair.copy(padding = IrValue.Known(padding.copy(
            bottomDp = inner, contributions = padding.contributions - PaddingEdge.BOTTOM
        )))
    }

    /** Adjusted alignment steps and any collected outer-gap findings. */
    data class Result(val steps: List<ChildAlignmentStep>, val gaps: List<LayoutDiagnostic>)
}
