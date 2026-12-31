package alanna.diff.engine.folding

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isSpacer
import alanna.core.ir.knownValue
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.collectSubtreeSignals
import alanna.diff.engine.scoring.scoreSemanticSubtreeOverlap
import alanna.diff.shared.ValidationContext

/** How many shells around the screen content may be opened, e.g. `BoxWithConstraints { Scaffold { ... } }`. */
private const val MAX_ROOT_UNWRAP_HOPS: Int = 2

/**
 * Unwraps single-child Compose root shells (such as `BoxWithConstraints { Scaffold { ... } }`)
 * AND synthetic screen roots wrapping one primary container plus unrelated optional modal/choice
 * siblings (e.g. `Scaffold(...)` + `if (dialog != null) AlertDialog(...)`) up to [MAX_ROOT_UNWRAP_HOPS] times.
 */
internal fun unwrapSingleChildRootShell(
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
 * Puts the code's root inside a container like the design's root when the design draws the screen's content in one
 * child and places other layers on top of it. The root is then compared with the content and not with the screen.
 *
 * Example: `Row { Rail(); List() }` against a vertical screen `[Row[Rail, List], tooltip on top]`.
 *
 * @param figma Design root.
 * @param compose Compose root.
 * @return A container around [compose] with the direction of [figma], or [compose] unchanged.
 */
internal fun wrapRootOfSoleContent(figma: LayoutNode, compose: LayoutNode): LayoutNode {
    if (figma !is ContainerNode || compose !is ContainerNode) return compose
    if (figma.children.none { it.isOverlay }) return compose
    val rootDirection = figma.direction.knownValue() ?: return compose
    val codeDirection = compose.direction.knownValue() ?: return compose
    if (codeDirection == rootDirection) return compose
    val content = figma.children.singleOrNull { !it.isOverlay } ?: return compose
    if (!reachesDirection(content, codeDirection)) return compose
    return ContainerNode(
        direction = figma.direction,
        children = listOf(compose),
        sourceLocation = compose.sourceLocation,
        constraints = compose.constraints
    )
}

/** Returns `true` when [content], or the only child inside its wrappers, places its children in [direction]. */
private fun reachesDirection(content: LayoutNode, direction: LayoutDirection): Boolean {
    var current = content as? ContainerNode ?: return false
    while (current.direction.knownValue() != direction) {
        current = current.children.singleOrNull() as? ContainerNode ?: return false
    }
    return true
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
    if (drawsOpenModal(figma, optionalSiblings) || hasOptionalSiblingSemanticMatch(figma, primary, optionalSiblings)) return null
    return primary
}

/**
 * Returns `true` when the design draws the only dialog or sheet among [optionalSiblings] open under a scrim. The dialog
 * is then compared as a child of the root, so the root must stay.
 */
private fun drawsOpenModal(figma: ContainerNode, optionalSiblings: List<LayoutNode>): Boolean =
    figma.children.count { surfaceUnderScrim(it) != null } == 1 && optionalSiblings.count(::isModal) == 1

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
        val childSignals = collectSubtreeSignals(listOf(figmaChild))
        // Skip children with no semantic text or non-generic name signals (pure structural containers).
        if (childSignals.texts.isEmpty() && childSignals.names.isEmpty()) continue
        val primaryScore = scoreSemanticSubtreeOverlap(listOf(primary), childSignals)
        val bestOptionalScore = optionalSiblings.maxOfOrNull { sibling ->
            scoreSemanticSubtreeOverlap(listOf(sibling), childSignals)
        } ?: 0
        if (bestOptionalScore > 0 && bestOptionalScore > primaryScore) {
            return true
        }
    }
    return false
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
internal fun withRootViewportDimensions(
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
