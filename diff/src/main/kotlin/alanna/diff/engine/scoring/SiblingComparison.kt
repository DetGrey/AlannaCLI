package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.IrValueComparison
import alanna.diff.engine.compareIrValue
import alanna.diff.engine.pairing.filterVisualComposeNodes
import kotlin.math.abs

private const val MIN_MULTI_CHILD_VS_SINGLE_LEAF: Int = 3

/**
 * Ordered evidence for matching concrete siblings, from incompatible to matching labels and kinds.
 */
internal enum class SiblingMatchEvidence(val hasSemanticMatch: Boolean = false) {
    INCOMPATIBLE_TYPES,
    SEMANTIC_CONFLICT,
    TYPE_ONLY,
    ORDERED_CONTENT_MATCH(hasSemanticMatch = true),
    NAME_MATCH(hasSemanticMatch = true),
    TEMPLATE_SUFFIX_MATCH(hasSemanticMatch = true),
    TEXT_OR_KIND_MATCH(hasSemanticMatch = true),
    TEXT_OR_KIND_MATCH_WITH_NAME(hasSemanticMatch = true);

    /** True when the types are compatible and the comparison found no semantic conflict. */
    val isCompatibleWithoutConflict: Boolean
        get() = this == TYPE_ONLY || hasSemanticMatch
}

/**
 * Compares concrete siblings by kind, labels, layout direction, and bounded descendant text overlap.
 * Prevents incompatible containers from triggering blind cascading matches.
 */
internal fun compareSiblings(
    figma: LayoutNode,
    compose: LayoutNode,
    hints: ComposeMatchHints = ComposeMatchHints.EMPTY
): SiblingMatchEvidence {
    val compose = asShapeLeafFor(figma, compose)
    return when (figma) {
        is TextNode if compose is TextNode -> compareTextSiblings(figma, compose, hints)
        is ContainerNode if compose is ContainerNode -> compareContainers(figma, compose)
        is ContainerNode if isControlAgainstContainer(figma, compose) ->
            compareControlWithContainer(figma, compose as LeafNode)
        is LeafNode if compose is LeafNode -> compareLeaves(figma, compose)
        else -> SiblingMatchEvidence.INCOMPATIBLE_TYPES
    }
}

/**
 * Finds the strongest evidence that two containers belong together: a matching name,
 * shared texts, or a compatible direction.
 */
private fun compareContainers(figma: ContainerNode, compose: ContainerNode): SiblingMatchEvidence {
    if (hasMatchingLabel(figma.name, compose.name) || isFloatingActionButtonPair(figma, compose)) {
        return SiblingMatchEvidence.NAME_MATCH
    }
    val sharedTexts = countSharedKnownTexts(figma, compose)
    if (sharedTexts > 0) {
        return SiblingMatchEvidence.TEXT_OR_KIND_MATCH
    }
    val dir = compareIrValue(figma.direction, compose.direction)
    if (dir is IrValueComparison.BothKnown &&
        dir.figma != dir.compose &&
        !isSingleChildStackEquivalent(figma, compose) &&
        !hasMatchingFixedSize(figma, compose)
    ) {
        return SiblingMatchEvidence.INCOMPATIBLE_TYPES
    }
    if (isSingleLeafWrapperMismatch(figma, compose)) {
        return SiblingMatchEvidence.INCOMPATIBLE_TYPES
    }
    return compareNames(figma.name, compose.name)
}

/**
 * Returns `true` when one container is `STACK` (`Box`) and the other is `HORIZONTAL` or `VERTICAL`
 * (Figma Auto Layout has no stack mode), and both contain exactly one concrete visible child
 * (excluding residual `Spacer` leaves, `RepeatNode`, and `ChoiceNode`).
 *
 * @param figma Concrete Figma [ContainerNode].
 * @param compose Concrete Compose [ContainerNode].
 * @return `true` when the single-child direction difference reflects platform modeling rather than a layout error.
 */
internal fun isSingleChildStackEquivalent(
    figma: ContainerNode,
    compose: ContainerNode
): Boolean {
    val figmaDir = figma.direction.knownValue() ?: return false
    val composeDir = compose.direction.knownValue() ?: return false
    if ((figmaDir == LayoutDirection.STACK) == (composeDir == LayoutDirection.STACK)) return false
    if (figma.children.size > 1) return false

    val designHoldsOne = figma.children.size == 1
    val visualCompose = filterVisualComposeNodes(compose.children)
    if (visualCompose.isEmpty()) return !designHoldsOne && hasMatchingFixedSize(figma, compose)
    return when (val soleChild = visualCompose.singleOrNull()) {
        null, is RepeatNode -> false
        is ChoiceNode -> soleChild.branches.all { showsAtMostOneNode(it.nodes) } &&
            (designHoldsOne || soleChild.hasEmptyAlternative)
        else -> designHoldsOne || hasMatchingFixedSize(figma, compose)
    }
}

/** Returns `true` when a branch draws nothing or one concrete node, not a loop or another choice. */
private fun showsAtMostOneNode(branch: List<LayoutNode>): Boolean {
    val visual = filterVisualComposeNodes(branch)
    return visual.size <= 1 && visual.none { it is RepeatNode || it is ChoiceNode }
}

/**
 * Returns true when one container wraps only a single leaf (e.g. a background graphic `BG`)
 * while the other is a multi-section layout container with several children.
 */
private fun isSingleLeafWrapperMismatch(figma: ContainerNode, compose: ContainerNode): Boolean {
    val figmaSingleLeaf = figma.children.size == 1 && figma.children.single() is LeafNode
    val composeSingleLeaf = compose.children.size == 1 && compose.children.single() is LeafNode
    return (figmaSingleLeaf && compose.children.size >= MIN_MULTI_CHILD_VS_SINGLE_LEAF) ||
        (composeSingleLeaf && figma.children.size >= MIN_MULTI_CHILD_VS_SINGLE_LEAF)
}

/**
 * Compares displayed text first and uses layer names as evidence when text is unavailable.
 */
private fun compareTextSiblings(
    figma: TextNode,
    compose: TextNode,
    hints: ComposeMatchHints
): SiblingMatchEvidence {
    if (hasKnownText(figma) && matchesTemplateEnding(figma.text, compose, hints)) {
        return SiblingMatchEvidence.TEMPLATE_SUFFIX_MATCH
    }
    val sameName = hasMatchingLabel(figma.name, compose.name)
    if (!hasKnownText(figma) || !hasKnownText(compose)) {
        return if (sameName) SiblingMatchEvidence.NAME_MATCH else SiblingMatchEvidence.TYPE_ONLY
    }

    return when {
        !hasMatchingLabel(figma.text, compose.text) -> SiblingMatchEvidence.SEMANTIC_CONFLICT
        sameName -> SiblingMatchEvidence.TEXT_OR_KIND_MATCH_WITH_NAME
        else -> SiblingMatchEvidence.TEXT_OR_KIND_MATCH
    }
}

/**
 * Compares two leaves by kind and name. Pairs of different or generic kinds rank below
 * pairs of the same kind.
 */
private fun compareLeaves(figma: LeafNode, compose: LeafNode): SiblingMatchEvidence {
    if (!isCompatibleLeafKind(figma.kind, compose.kind)) return SiblingMatchEvidence.INCOMPATIBLE_TYPES
    val nameMatch = compareNames(figma.name, compose.name)
    if (nameMatch == SiblingMatchEvidence.SEMANTIC_CONFLICT) return nameMatch
    // Keep cross-kind leaf pairs (GENERIC or ICON->IMAGE) below exact same-kind matches in lookahead.
    if (figma.kind != compose.kind || figma.kind == LeafKind.GENERIC) return nameMatch
    return if (nameMatch == SiblingMatchEvidence.NAME_MATCH) {
        SiblingMatchEvidence.TEXT_OR_KIND_MATCH_WITH_NAME
    } else {
        SiblingMatchEvidence.TEXT_OR_KIND_MATCH
    }
}

private fun compareControlWithContainer(figma: ContainerNode, compose: LeafNode): SiblingMatchEvidence {
    val nameMatch = compareNames(figma.name, compose.name)
    return if (nameMatch == SiblingMatchEvidence.NAME_MATCH) {
        SiblingMatchEvidence.TEXT_OR_KIND_MATCH_WITH_NAME
    } else {
        SiblingMatchEvidence.TEXT_OR_KIND_MATCH
    }
}

/**
 * Compares two node names. Different names only count as a conflict when both are labels.
 * A name without letters or digits, e.g. an icon glyph layer named after its own character
 * `􀁣`, is not a label and gives no evidence either way.
 */
internal fun compareNames(figma: String?, compose: String?): SiblingMatchEvidence = when {
    hasMatchingLabel(figma, compose) -> SiblingMatchEvidence.NAME_MATCH
    isLabel(figma) && isLabel(compose) -> SiblingMatchEvidence.SEMANTIC_CONFLICT
    else -> SiblingMatchEvidence.TYPE_ONLY
}

/**
 * Returns true when [figma] and [compose] share semantic evidence (matching name, shared known
 * text, or shared descendant labels) justifying a container pairing even under conflicting names.
 */
internal fun hasContainerMatchEvidence(figma: ContainerNode, compose: ContainerNode): Boolean {
    if (!isGenericLayerName(figma.name) && hasMatchingLabel(figma.name, compose.name)) return true
    if (isFloatingActionButtonPair(figma, compose)) return true
    if (hasMatchingFixedSize(figma, compose)) return true
    if (countSharedKnownTexts(figma, compose) > 0) return true
    return figma.children.any { fChild ->
        !isGenericLayerName(fChild.name) && compose.children.any { cChild ->
            hasMatchingLabel(fChild.name, cChild.name)
        }
    }
}

/**
 * Returns true when [figma] and [compose] represent structurally compatible node categories
 * (e.g. Container↔Container, Text↔Text, Leaf↔Leaf, or a matching Choice/Repeat representative).
 *
 * @param figma Concrete Figma IR node.
 * @param compose Compose IR node to test for structural compatibility.
 * @return `true` when the nodes share a compatible structural kind.
 */
internal fun isStructurallyCompatible(figma: LayoutNode, compose: LayoutNode): Boolean =
    when (val compose = asShapeLeafFor(figma, compose)) {
    is ContainerNode -> figma is ContainerNode
    is TextNode -> figma is TextNode
    is LeafNode -> (figma is LeafNode && isCompatibleLeafKind(figma.kind, compose.kind)) ||
        isControlAgainstContainer(figma, compose)
    is ChoiceNode, is RepeatNode -> hasCompatibleRepresentative(figma, compose)
}

/**
 * Checks leading nodes of alternative branches and repeat templates without recursive calls.
 */
private fun hasCompatibleRepresentative(figma: LayoutNode, compose: LayoutNode): Boolean {
    val pending = ArrayDeque<LayoutNode>()
    pending.addLast(compose)
    while (pending.isNotEmpty()) {
        when (val node = pending.removeLast()) {
            is ChoiceNode -> {
                val branches = node.branches.listIterator(node.branches.size)
                while (branches.hasPrevious()) {
                    val head = branches.previous().nodes.firstOrNull() ?: continue
                    pending.addLast(head)
                }
            }
            is RepeatNode -> node.nodes.firstOrNull()?.let(pending::addLast)
            else -> if (isStructurallyCompatible(figma, node)) return true
        }
    }
    return false
}

private fun isCompatibleLeafKind(figmaKind: LeafKind, composeKind: LeafKind): Boolean =
    figmaKind == composeKind ||
        figmaKind == LeafKind.GENERIC ||
        composeKind == LeafKind.GENERIC ||
        (figmaKind == LeafKind.ICON && composeKind == LeafKind.IMAGE) ||
        (figmaKind == LeafKind.ICON && composeKind == LeafKind.CONTROL)

/** How far the child counts of two containers without a shared name or text may lie apart when they pair. */
private const val MAX_CHILD_COUNT_DIFFERENCE: Int = 2

/** Returns `true` when the child counts are close enough for two containers without a shared name or text to pair. */
internal fun hasSimilarChildCount(figma: ContainerNode, compose: ContainerNode): Boolean =
    abs(figma.children.size - compose.children.size) <= MAX_CHILD_COUNT_DIFFERENCE
