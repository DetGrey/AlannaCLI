package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.isSpacer
import alanna.diff.engine.scoring.NodeSimilarityScorer.MAX_SAMPLED_CHILDREN
import alanna.diff.engine.scoring.NodeSimilarityScorer.MAX_SCORING_DEPTH
import alanna.diff.engine.scoring.NodeSimilarityScorer.SCORE_EXACT_TEXT
import alanna.diff.engine.scoring.NodeSimilarityScorer.SCORE_SAME_NAME
import alanna.diff.engine.scoring.NodeSimilarityScorer.SCORE_SAME_TYPE
import alanna.diff.shared.IrValueComparison
import alanna.diff.shared.compareIrValue
import kotlin.math.abs
import kotlin.math.min

/** Minimum per-item score for matching a [RepeatNode] whose template is a [ContainerNode]. */
internal const val MIN_REPEAT_CONTAINER_ITEM_SCORE: Int = 20
/** Minimum per-item score for matching a [RepeatNode] whose template is a leaf or text node. */
internal const val MIN_REPEAT_LEAF_OR_TEXT_ITEM_SCORE: Int = SCORE_SAME_TYPE
private const val REPEAT_DIRECTION_BONUS: Int = 6
private const val REPEAT_DIRECTION_PENALTY: Int = -6
private const val REPEAT_TEXT_PROFILE_BONUS: Int = 8
private const val REPEAT_IMAGE_PROFILE_BONUS: Int = 6
private const val REPEAT_ICON_PROFILE_BONUS: Int = 4
private const val REPEAT_NESTED_CONTAINER_BONUS: Int = 4
private const val REPEAT_CHILD_COUNT_CLOSE_BONUS: Int = 6
private const val REPEAT_HEAD_MISMATCH_PENALTY: Int = -4

/**
 * Scores how well one candidate Figma group matches a [RepeatNode]'s template list [template].
 *
 * Enforces structural compatibility and content-profile sanity (rejecting empty decorative
 * dot containers against multi-child content cards, and text templates against pure graphic
 * containers) so list matching ranks true homogeneous item containers highest.
 *
 * @param figmaGroup Candidate consecutive Figma nodes, one per template node. A template that ends with a loop
 *   can have more, and the extra nodes are then scored against that loop.
 * @param template Single-iteration template nodes from [RepeatNode.nodes].
 * @return Average item similarity score (`0` if incompatible or empty).
 */
internal fun scoreRepeatTemplateGroup(
    figmaGroup: List<LayoutNode>,
    template: List<LayoutNode>
): Int {
    val endsWithLoop = template.lastOrNull() is RepeatNode
    if (template.isEmpty() || figmaGroup.size < template.size || (figmaGroup.size > template.size && !endsWithLoop)) return 0
    var total = 0
    for ((index, figma) in figmaGroup.withIndex()) {
        val itemScore = scoreRepeatTemplateItem(figma, template[minOf(index, template.lastIndex)])
        if (itemScore <= 0) return 0
        total += itemScore
    }
    return total / figmaGroup.size
}

/**
 * Returns the minimum qualifying item score required for a [RepeatNode] template.
 *
 * @param template Single-iteration template nodes from [RepeatNode.nodes].
 * @param figmaGroup Design nodes the template is compared with, when known. An empty painted box
 *   against a design ellipse then needs the score of a leaf, see [asShapeLeafFor].
 */
internal fun minimumRepeatTemplateScore(
    template: List<LayoutNode>,
    figmaGroup: List<LayoutNode> = emptyList()
): Int {
    val holdsContainer = template.withIndex().any { (index, node) ->
        val design = figmaGroup.getOrNull(index)
        (if (design == null) node else asShapeLeafFor(design, node)) is ContainerNode
    }
    return if (holdsContainer) MIN_REPEAT_CONTAINER_ITEM_SCORE else MIN_REPEAT_LEAF_OR_TEXT_ITEM_SCORE
}

/**
 * Scores a single candidate Figma item against a single Compose template node.
 */
private fun scoreRepeatTemplateItem(figma: LayoutNode, templateNode: LayoutNode): Int {
    if (!isStructurallyCompatible(figma, templateNode)) return 0
    // `repeat(3) { Box(Modifier.size(6.dp).background(color, CircleShape)) }` draws design ellipses.
    return when (val templateNode = asShapeLeafFor(figma, templateNode)) {
        is ContainerNode -> if (figma is ContainerNode) scoreContainerRepeatItem(figma, templateNode) else 0
        is TextNode -> if (figma is TextNode) NodeSimilarityScorer.scoreTexts(figma, templateNode) else 0
        is LeafNode -> if (figma is LeafNode) NodeSimilarityScorer.scoreLeaves(figma, templateNode) else 0
        is ChoiceNode -> NodeSimilarityScorer.scoreChoiceAgainstSingle(figma, templateNode, MAX_SCORING_DEPTH)
        is RepeatNode -> {
            val head = templateNode.nodes.firstOrNull() ?: return 0
            scoreRepeatTemplateItem(figma, head)
        }
    }
}

/**
 * Computes structural and semantic compatibility for pairing a Figma container item with a
 * Compose repeat item template container.
 */
private fun scoreContainerRepeatItem(figma: ContainerNode, template: ContainerNode): Int {
    if (figma.children.isEmpty() && template.children.isNotEmpty()) return 0
    if (template.children.isEmpty() && figma.children.isNotEmpty()) return 0

    val templateProfile = collectCompositionProfile(template)
    val figmaProfile = collectCompositionProfile(figma)

    // Reject text-bearing templates against pure graphic groups and vice versa.
    if (templateProfile.hasText && isPureGraphicContainer(figma)) return 0
    if (!templateProfile.hasText && template.children.isNotEmpty() && figmaProfile.hasText) return 0

    var score = SCORE_SAME_TYPE
    when (val dir = compareIrValue(figma.direction, template.direction)) {
        is IrValueComparison.BothKnown -> {
            score += if (dir.figma == dir.compose) REPEAT_DIRECTION_BONUS else REPEAT_DIRECTION_PENALTY
        }
        is IrValueComparison.Skipped,
        IrValueComparison.BothAbsent,
        is IrValueComparison.PresenceMismatch -> Unit
    }

    if (hasMatchingLabel(figma.name, template.name)) {
        score += SCORE_SAME_NAME
    }
    val sharedTexts = min(countSharedKnownTexts(figma, template), MAX_SAMPLED_CHILDREN)
    score += sharedTexts * SCORE_EXACT_TEXT

    score += scoreCompositionOverlap(figmaProfile, templateProfile)
    score += scoreChildShapeAlignment(figma, template.children)
    return score.coerceAtLeast(0)
}

/**
 * Adds a bonus for each kind of content (text, image, icon, nested container) both profiles hold.
 */
private fun scoreCompositionOverlap(
    figmaProfile: CompositionProfile,
    templateProfile: CompositionProfile
): Int {
    var score = 0
    if (figmaProfile.hasText && templateProfile.hasText) score += REPEAT_TEXT_PROFILE_BONUS
    if (figmaProfile.hasImage && templateProfile.hasImage) score += REPEAT_IMAGE_PROFILE_BONUS
    if (figmaProfile.hasIcon && templateProfile.hasIcon) score += REPEAT_ICON_PROFILE_BONUS
    if (figmaProfile.hasNestedContainer && templateProfile.hasNestedContainer) score += REPEAT_NESTED_CONTAINER_BONUS
    return score
}

/**
 * Scores how close the child lists of a design item and a repeat template are: a similar child
 * count adds to the score, and a first child of a different type takes from it.
 * The first child is only compared when the design item has a known layout direction. In a
 * group without Auto Layout the first child is the bottom layer, not the first item, e.g. a
 * row group whose layers are `Text, Line, Icon` against `Column { Row { Icon; Text }; Divider }`.
 *
 * @param figma Design item container.
 * @param templateChildren Children of the Compose repeat template.
 * @return Score adjustment for the child lists.
 */
private fun scoreChildShapeAlignment(
    figma: ContainerNode,
    templateChildren: List<LayoutNode>
): Int {
    val figmaChildren = figma.children
    var score = 0
    if (abs(figmaChildren.size - templateChildren.size) <= 1) {
        score += REPEAT_CHILD_COUNT_CLOSE_BONUS
    }
    if (figma.direction !is IrValue.Known) return score
    val figmaHead = figmaChildren.firstOrNull()
    val templateHead = templateChildren.firstOrNull { !it.isSpacer }
    if (figmaHead != null && templateHead != null && !isStructurallyCompatible(figmaHead, templateHead)) {
        score += REPEAT_HEAD_MISMATCH_PENALTY
    }
    return score
}

/**
 * Which kinds of content a container holds, used to compare two containers.
 */
private data class CompositionProfile(
    val hasText: Boolean,
    val hasImage: Boolean,
    val hasIcon: Boolean,
    val hasNestedContainer: Boolean
)

/**
 * Records which kinds of content the children of [root] hold, stopping once all are found.
 */
private fun collectCompositionProfile(root: ContainerNode): CompositionProfile {
    var hasText = false
    var hasImage = false
    var hasIcon = false
    var hasNestedContainer = false
    forEachBoundedNode(
        roots = root.children,
        maxDepth = MAX_TEXT_SCAN_DEPTH,
        shouldContinue = { !(hasText && hasImage && hasIcon && hasNestedContainer) }
    ) { node ->
        when (node) {
            is TextNode -> hasText = true
            is LeafNode -> when (node.kind) {
                LeafKind.IMAGE -> hasImage = true
                LeafKind.ICON -> hasIcon = true
                else -> Unit
            }
            is ContainerNode -> hasNestedContainer = true
            is ChoiceNode, is RepeatNode -> Unit
        }
    }
    return CompositionProfile(hasText, hasImage, hasIcon, hasNestedContainer)
}
