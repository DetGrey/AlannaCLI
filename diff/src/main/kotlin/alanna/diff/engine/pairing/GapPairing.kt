package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.scoring.collectSubtreeSignals
import alanna.diff.engine.scoring.hasKnownText
import alanna.diff.engine.scoring.hasSimilarChildCount
import alanna.diff.engine.scoring.matchKey
import alanna.diff.shared.hasOpenChildCount

/** Depth and count limits for the always-shown texts read in a gap container. */
private const val MAX_GAP_TEXT_DEPTH: Int = 8
private const val MAX_GAP_TEXTS: Int = 32

/**
 * Pairs the design and Compose containers left between the same two paired neighbours, or between a
 * paired neighbour and the start or end of the list, when there are equally many on both sides.
 *
 * Example: a design `[Top app bar, Content, Bottom bar]` against Compose
 * `[TopAppBar, LazyColumn, Row]`. The bars pair, but `Content` and `LazyColumn` were both left
 * over because their child counts differ. They hold the same place, so they are compared. Two lists
 * after each other are paired in order in the same way. With two containers against one, it is not
 * known which of them is meant, so none is paired.
 *
 * The containers are kept apart when a pair has known directions that differ, or when both sides show
 * known texts and share none. Optional Compose children skipped in the gap only count when the
 * containers cannot be paired without them, and only when they are lists, e.g.
 * `if (rows.isNotEmpty()) LazyColumn { ... }`. The design then shows the state where the list has content.
 *
 * @param steps Steps from in-order alignment.
 * @return [steps] with such leftover containers replaced by [ChildAlignmentStep.MatchedPair]s.
 */
internal fun pairGapContainers(steps: List<ChildAlignmentStep>): List<ChildAlignmentStep> {
    if (steps.none(::isAnchorStep)) return steps
    val result = mutableListOf<ChildAlignmentStep>()
    val gap = mutableListOf<ChildAlignmentStep>()
    for (step in steps) {
        if (isAnchorStep(step)) {
            result += pairGap(gap)
            result += step
            gap.clear()
        } else {
            gap += step
        }
    }
    return result + pairGap(gap)
}

/** Pairs the leftovers in one [gap] in order, each at the place of its design layer, or returns [gap] unchanged. */
private fun pairGap(gap: List<ChildAlignmentStep>): List<ChildAlignmentStep> {
    val figma = gap.filterIsInstance<ChildAlignmentStep.UnmatchedFigma>().map { it.figma }
    val required = gap.filterIsInstance<ChildAlignmentStep.UnmatchedCompose>()
    val withLists = gap.filter { it is ChildAlignmentStep.UnmatchedCompose || isSkippedList(it) }
    val leftovers = listOf(required, withLists).firstOrNull { canPairInOrder(figma, it) } ?: return gap
    val remaining = figma.zip(leftovers.mapNotNull(::leftoverCompose)).iterator()
    return gap.mapNotNull { step ->
        when (step) {
            is ChildAlignmentStep.UnmatchedFigma -> remaining.next().let { (layer, node) -> ChildAlignmentStep.MatchedPair(layer, node) }
            in leftovers -> null
            else -> step
        }
    }
}

/** Returns `true` when [figma] and the Compose nodes in [leftovers] are equally many and fit each other in order. */
private fun canPairInOrder(figma: List<LayoutNode>, leftovers: List<ChildAlignmentStep>): Boolean {
    val compose = leftovers.mapNotNull(::leftoverCompose)
    return figma.size == compose.size && figma.zip(compose).all { (layer, node) -> canPairGapContainers(layer, node) }
}

/** The Compose node of a step without a design partner, or `null` for any other step. */
private fun leftoverCompose(step: ChildAlignmentStep): LayoutNode? = when (step) {
    is ChildAlignmentStep.UnmatchedCompose -> step.compose
    is ChildAlignmentStep.SkippedOptionalCompose -> step.compose
    else -> null
}

/**
 * Returns `true` when [step] skipped an optional list: a lazy list, or a container whose
 * children come from a loop. An optional error text or a dialog is not a list.
 */
private fun isSkippedList(step: ChildAlignmentStep): Boolean {
    val container = (step as? ChildAlignmentStep.SkippedOptionalCompose)?.compose as? ContainerNode ?: return false
    return container.isLazyContainer || hasOpenChildCount(container)
}

/** Returns `true` for a step that pairs design and Compose nodes, which bounds a gap. */
private fun isAnchorStep(step: ChildAlignmentStep): Boolean = when (step) {
    is ChildAlignmentStep.UnmatchedFigma,
    is ChildAlignmentStep.UnmatchedCompose,
    is ChildAlignmentStep.SkippedOptionalCompose -> false
    else -> true
}

/**
 * Returns `true` when two leftover containers in the same gap have no direction or text
 * conflict, e.g. a vertical `Content` frame and a vertical `LazyColumn` whose texts are all
 * runtime values. The child counts must also fit: close enough for [hasSimilarChildCount],
 * or open because Compose builds the children in a loop, directly or inside an `if` or `when`
 * branch, e.g. `LazyColumn { when (state) { is Loaded -> items(list) { ... } } }`.
 */
private fun canPairGapContainers(figma: LayoutNode, compose: LayoutNode): Boolean {
    if (figma !is ContainerNode || compose !is ContainerNode) return false
    val figmaDirection = figma.direction.knownValue()
    val composeDirection = compose.direction.knownValue()
    if (figmaDirection != null && composeDirection != null && figmaDirection != composeDirection) return false
    if (!hasOpenChildCount(compose) && !hasSimilarChildCount(figma, compose)) return false
    // Only texts Compose always shows can conflict. A text in an `if`/`when` branch, such as
    // `if (count == 1) Text("1 item") else Text("$count items")`, is shown in some states only.
    val figmaTexts = collectSubtreeSignals(listOf(figma)).texts
    val composeTexts = collectAlwaysShownTexts(compose)
    return figmaTexts.isEmpty() || composeTexts.isEmpty() || composeTexts.any { it in figmaTexts }
}

/**
 * Collects the literal texts in [root] that are shown in every state: texts inside `if`/`when`
 * branches and runtime texts such as `Text(item.name)` are left out. The texts are trimmed and
 * lower-cased like [collectSubtreeSignals] does.
 */
private fun collectAlwaysShownTexts(root: ContainerNode): Set<String> {
    val texts = LinkedHashSet<String>()
    val pending = ArrayDeque<Pair<LayoutNode, Int>>()
    pending.addLast(root to 0)
    while (pending.isNotEmpty() && texts.size < MAX_GAP_TEXTS) {
        val (node, depth) = pending.removeFirst()
        when (node) {
            is TextNode -> if (hasKnownText(node)) texts.add(node.text.matchKey())
            is ContainerNode -> if (depth < MAX_GAP_TEXT_DEPTH) node.children.forEach { pending.addLast(it to depth + 1) }
            is RepeatNode -> if (depth < MAX_GAP_TEXT_DEPTH) node.nodes.forEach { pending.addLast(it to depth + 1) }
            is ChoiceNode, is LeafNode -> Unit
        }
    }
    return texts
}
