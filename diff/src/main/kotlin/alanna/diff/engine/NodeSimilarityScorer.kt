package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownValue
import alanna.diff.engine.NodeSimilarityScorer.MAX_OVERLAP_DEPTH
import alanna.diff.engine.NodeSimilarityScorer.MAX_OVERLAP_NAMES
import alanna.diff.engine.NodeSimilarityScorer.MAX_OVERLAP_TEXTS
import alanna.diff.engine.NodeSimilarityScorer.MAX_SCORING_DEPTH
import alanna.diff.engine.NodeSimilarityScorer.MAX_TEXT_SCAN_DEPTH
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Stateless, deterministic structural and semantic similarity scorer between Figma and Compose
 * [LayoutNode] subtrees (NFR-06, NFR-07).
 *
 * Used by [ChoiceBranchSelector], [RepeatNodeMatcher], and child alignment strategies to pick
 * the best structural match in bounded time without mutating IR nodes.
 */
object NodeSimilarityScorer {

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
     * Bounded semantic and structural signals extracted from a subtree for tie-breaking and overlap checks.
     */
    internal data class SubtreeSignals(
        val texts: Set<String>,
        val names: Set<String>,
        val hasRepeat: Boolean,
        val hasMultiChildGroup: Boolean
    ) {
        /** True when the subtree yielded at least one non-trivial Figma matching signal. */
        val hasAnySignal: Boolean
            get() = texts.isNotEmpty() || names.isNotEmpty() || hasMultiChildGroup
    }

    private const val MAX_SCORING_DEPTH: Int = 2
    private const val MAX_SAMPLED_CHILDREN: Int = 4
    private const val MAX_TEXT_SCAN_DEPTH: Int = 8
    private const val MAX_TEMPLATE_LABEL_DEPTH: Int = 7
    private const val MIN_TEMPLATE_TEXT_LENGTH: Int = 6
    private const val MAX_COLLECTED_TEXTS: Int = 24
    private const val MAX_OVERLAP_DEPTH: Int = 7
    private const val MAX_OVERLAP_TEXTS: Int = 24
    private const val MAX_OVERLAP_NAMES: Int = 24
    private const val MIN_MULTI_CHILD_VS_SINGLE_LEAF: Int = 3

    private const val SCORE_SAME_TYPE: Int = 10
    private const val SCORE_SAME_DIRECTION: Int = 5
    private const val SCORE_DIRECTION_MISMATCH_PENALTY: Int = -2
    private const val SCORE_EXACT_TEXT: Int = 10
    private const val SCORE_CASE_INSENSITIVE_TEXT: Int = 8
    private const val SCORE_SAME_LEAF_KIND: Int = 6
    private const val SCORE_SAME_NAME: Int = 4
    private const val SCORE_CANVAS_GRAPHIC_MATCH: Int = 12
    private const val SCORE_SAME_FONT_SIZE: Int = 4
    private const val SCORE_SAME_TINT: Int = 2
    private const val FONT_SIZE_TOLERANCE_SP: Float = 0.5f
    private const val UNMATCHED_NODE_PENALTY: Int = -2
    private const val TEXT_OVERLAP_WEIGHT: Int = 10
    private const val NAME_OVERLAP_WEIGHT: Int = 4
    private const val REPEAT_OVERLAP_WEIGHT: Int = 5
    private const val REPEAT_DIRECTION_BONUS: Int = 6
    private const val REPEAT_DIRECTION_PENALTY: Int = -6
    private const val REPEAT_TEXT_PROFILE_BONUS: Int = 8
    private const val REPEAT_IMAGE_PROFILE_BONUS: Int = 6
    private const val REPEAT_ICON_PROFILE_BONUS: Int = 4
    private const val REPEAT_NESTED_CONTAINER_BONUS: Int = 4
    private const val REPEAT_CHILD_COUNT_CLOSE_BONUS: Int = 6
    private const val REPEAT_HEAD_MISMATCH_PENALTY: Int = -4
    private val GENERIC_LAYER_NAMES: Set<String> = setOf(
        "box", "row", "column", "frame", "group", "text", "icon", "image"
    )
    private val GRAPHIC_LEAF_KINDS: Set<LeafKind> = setOf(LeafKind.ICON, LeafKind.IMAGE, LeafKind.GENERIC)

    /** Minimum unordered score required to pair two containers without forced fallback. */
    internal const val MIN_UNORDERED_CONTAINER_SCORE: Int = 18

    /** Minimum unordered score required to pair two leaves or text nodes. */
    internal const val MIN_UNORDERED_LEAF_OR_TEXT_SCORE: Int = 14

    /** Minimum per-item score for matching a [RepeatNode] whose template is a [ContainerNode]. */
    internal const val MIN_REPEAT_CONTAINER_ITEM_SCORE: Int = 20

    /** Minimum per-item score for matching a [RepeatNode] whose template is a leaf or text node. */
    internal const val MIN_REPEAT_LEAF_OR_TEXT_ITEM_SCORE: Int = SCORE_SAME_TYPE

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
        val isStackPair = (figmaDir == LayoutDirection.STACK && composeDir != LayoutDirection.STACK) ||
            (composeDir == LayoutDirection.STACK && figmaDir != LayoutDirection.STACK)
        if (!isStackPair || figma.children.size > 1) return false

        val visualCompose = filterVisualComposeNodes(compose.children)
        if (visualCompose.isEmpty()) {
            return figma.children.isEmpty() && hasMatchingFixedSize(figma, compose)
        }
        if (visualCompose.size > 1) return false
        return when (val singleCompose = visualCompose.single()) {
            is RepeatNode -> false
            is ChoiceNode -> singleCompose.branches.all { branch ->
                val branchVisual = filterVisualComposeNodes(branch.nodes)
                branchVisual.size <= 1 && branchVisual.none { it is RepeatNode || it is ChoiceNode }
            } && (figma.children.size == 1 || singleCompose.hasEmptyAlternative)
            else -> figma.children.size == 1 || hasMatchingFixedSize(figma, compose)
        }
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

    /** Matches fixed words at the end of an interpolated string without guessing its runtime value. */
    private fun matchesTemplateEnding(figmaText: String, compose: TextNode, hints: ComposeMatchHints): Boolean {
        if (compose.textSourceKind != TextSourceKind.EXPRESSION) return false
        val suffix = hints.findTextSuffix(compose.text)?.trimEnd() ?: return false
        if (suffix.count(Char::isLetter) < MIN_TEMPLATE_TEXT_LENGTH) return false
        val prefix = hints.findTextPrefix(compose.text)?.trimStart().orEmpty()
        val design = figmaText.trim()
        return design.length >= prefix.length + suffix.length &&
            design.startsWith(prefix, ignoreCase = true) && design.endsWith(suffix, ignoreCase = true)
    }
    private fun hasKnownText(node: TextNode): Boolean =
        node.text.isNotBlank() &&
            node.textSourceKind != TextSourceKind.EXPRESSION &&
            node.textSourceKind != TextSourceKind.RESOURCE_REFERENCE

    /**
     * Compares two node names. Different names only count as a conflict when both are labels.
     * A name without letters or digits, e.g. an icon glyph layer named after its own character
     * `􀁣`, is not a label and gives no evidence either way.
     */
    private fun compareNames(figma: String?, compose: String?): SiblingMatchEvidence = when {
        hasMatchingLabel(figma, compose) -> SiblingMatchEvidence.NAME_MATCH
        isLabel(figma) && isLabel(compose) -> SiblingMatchEvidence.SEMANTIC_CONFLICT
        else -> SiblingMatchEvidence.TYPE_ONLY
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

    /**
     * Counts distinct normalized known texts shared between [figma] and [compose] subtrees
     * up to [MAX_TEXT_SCAN_DEPTH].
     */
    internal fun countSharedKnownTexts(figma: ContainerNode, compose: ContainerNode): Int {
        val figmaTexts = collectKnownTexts(figma)
        if (figmaTexts.isEmpty()) return 0
        val composeTexts = collectKnownTexts(compose)
        return composeTexts.count { it in figmaTexts }
    }

    /**
     * Counts the design labels in [design] that a text in [compose] explains: an equal literal text,
     * or a design label with the fixed beginning or ending of a Compose template, e.g.
     * "Pantry staples not added (4)" against `"Pantry staples not added ($count)"`, or
     * "4 deals found" against `"$deals deals found"`.
     *
     * @param design Design container.
     * @param compose Compose container.
     * @param hints Compose hints holding the fixed beginnings and endings of templates.
     * @return The number of shared literal texts plus the number of templates found in a design label.
     */
    internal fun countTextEvidence(design: ContainerNode, compose: ContainerNode, hints: ComposeMatchHints): Int {
        val labels = collectKnownTexts(design, maxDepth = MAX_TEMPLATE_LABEL_DEPTH)
        if (labels.isEmpty()) return 0
        val templates = collectTemplates(compose)
        return countSharedKnownTexts(design, compose) + templates.count { template ->
            val prefix = templatePrefix(template, hints)
            labels.any { label ->
                (prefix != null && label.startsWith(prefix)) || matchesTemplateEnding(label, template, hints)
            }
        }
    }

    /**
     * Looks for two distinct design labels explained by two distinct literal beginnings of Compose templates.
     * Used only when a grouped screen section has no unique exact text match.
     */
    internal fun hasTwoSharedTemplatePrefixes(
        design: ContainerNode,
        compose: ContainerNode,
        hints: ComposeMatchHints
    ): Boolean {
        val prefixes = collectTemplatePrefixes(compose, hints)
        if (prefixes.size < 2) return false
        val labels = collectKnownTexts(design, maxDepth = MAX_TEMPLATE_LABEL_DEPTH)
        for (prefix in prefixes) {
            val firstLabel = labels.firstOrNull { it.startsWith(prefix) } ?: continue
            if (prefixes.any { other ->
                other != prefix && labels.any { it != firstLabel && it.startsWith(other) }
            }) return true
        }
        return false
    }

    /** Matches the fixed beginning of a dynamic Compose label against a concrete design label. */
    internal fun hasSharedTemplatePrefix(figma: TextNode, compose: TextNode, hints: ComposeMatchHints): Boolean {
        if (!hasKnownText(figma) || compose.textSourceKind != TextSourceKind.EXPRESSION) return false
        val prefix = templatePrefix(compose, hints) ?: return false
        return figma.text.trimStart().startsWith(prefix, ignoreCase = true)
    }

    /** Extracts a literal prefix long enough to act as a matching signal. */
    private fun templatePrefix(node: TextNode, hints: ComposeMatchHints): String? {
        val prefix = hints.findTextPrefix(node.text)?.trim()?.lowercase(Locale.ROOT) ?: return null
        return if (prefix.length >= MIN_TEMPLATE_TEXT_LENGTH) prefix else null
    }

    /** Reads known literal prefixes while leaving the dynamic values unevaluated. */
    private fun collectTemplatePrefixes(root: ContainerNode, hints: ComposeMatchHints): Set<String> =
        collectTemplates(root).mapNotNullTo(LinkedHashSet()) { templatePrefix(it, hints) }

    /** Collects the texts read from an expression, one for each distinct expression. */
    private fun collectTemplates(root: ContainerNode): Collection<TextNode> {
        val templates = LinkedHashMap<String, TextNode>()
        forEachBoundedNode(listOf(root), MAX_TEMPLATE_LABEL_DEPTH, { templates.size < MAX_COLLECTED_TEXTS }) { node ->
            if (node is TextNode && node.textSourceKind == TextSourceKind.EXPRESSION) templates.putIfAbsent(node.text, node)
        }
        return templates.values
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

    private fun hasMatchingFixedSize(figma: ContainerNode, compose: ContainerNode): Boolean {
        val fw = (figma.constraints.horizontal.knownValue() as? SizingRule.FIXED)
            ?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        val fh = (figma.constraints.vertical.knownValue() as? SizingRule.FIXED)
            ?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        val cw = (compose.constraints.horizontal.knownValue() as? SizingRule.FIXED)
            ?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        val ch = (compose.constraints.vertical.knownValue() as? SizingRule.FIXED)
            ?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        return abs(fw - cw) <= FAB_SIZE_TOLERANCE_DP && abs(fh - ch) <= FAB_SIZE_TOLERANCE_DP
    }

    private fun isGenericLayerName(rawName: String?): Boolean =
        rawName.isNullOrBlank() || rawName.trim().lowercase(Locale.ROOT) in GENERIC_LAYER_NAMES

    /**
     * Collects bounded semantic texts, non-generic layer names, repeat presence, and multi-child
     * container signals across [roots] up to [MAX_OVERLAP_DEPTH].
     *
     * Texts and non-generic names use independent caps ([MAX_OVERLAP_TEXTS] and [MAX_OVERLAP_NAMES])
     * so deeply nested texts are never starved by intermediate container names.
     *
     * @param roots Root layout nodes whose bounded descendants should be scanned.
     * @return Collected [SubtreeSignals] with independent caps on texts and layer names.
     */
    internal fun collectSubtreeSignals(roots: List<LayoutNode>): SubtreeSignals {
        val texts = LinkedHashSet<String>()
        val names = LinkedHashSet<String>()
        var hasRepeat = false
        var hasMultiChildGroup = false

        forEachBoundedNode(
            roots = roots,
            maxDepth = MAX_OVERLAP_DEPTH,
            shouldContinue = { texts.size < MAX_OVERLAP_TEXTS }
        ) { node ->
            when (node) {
                is TextNode -> {
                    if (hasKnownText(node)) {
                        texts.add(node.text.trim().lowercase(Locale.ROOT))
                    }
                    recordNonGenericName(node.name, names)
                }
                is LeafNode -> recordNonGenericName(node.name, names)
                is ContainerNode -> {
                    recordNonGenericName(node.name, names)
                    if (node.children.size >= 2) hasMultiChildGroup = true
                }
                is RepeatNode -> hasRepeat = true
                is ChoiceNode -> Unit
            }
        }
        return SubtreeSignals(texts, names, hasRepeat, hasMultiChildGroup)
    }

    /**
     * Scores bounded semantic overlap (known texts and non-generic layer names) between candidate
     * [composeNodes] and pre-collected [figmaSignals], excluding `RepeatNode` structural affinity.
     *
     * @param composeNodes Candidate Compose nodes from a sibling or choice branch.
     * @param figmaSignals Pre-extracted semantic signals from a target Figma subtree.
     * @return Deterministic non-negative semantic overlap score.
     */
    internal fun scoreSemanticSubtreeOverlap(composeNodes: List<LayoutNode>, figmaSignals: SubtreeSignals): Int =
        scoreSemanticSignals(collectSubtreeSignals(composeNodes), figmaSignals)

    /**
     * Scores bounded descendant overlap between candidate [composeNodes] and pre-collected [figmaSignals],
     * including `RepeatNode` vs. multi-child group structural affinity.
     *
     * @param composeNodes Candidate Compose nodes from a choice branch.
     * @param figmaSignals Pre-extracted semantic and structural signals from the remaining Figma nodes.
     * @return Deterministic non-negative overlap score.
     */
    internal fun scoreSubtreeOverlap(composeNodes: List<LayoutNode>, figmaSignals: SubtreeSignals): Int {
        val composeSignals = collectSubtreeSignals(composeNodes)
        var overlap = scoreSemanticSignals(composeSignals, figmaSignals)
        if (composeSignals.hasRepeat && figmaSignals.hasMultiChildGroup) {
            overlap += REPEAT_OVERLAP_WEIGHT
        }
        return overlap
    }

    /**
     * Computes pure semantic overlap across normalized text strings and non-generic layer names.
     *
     * @param composeSignals Pre-extracted signals from a Compose subtree.
     * @param figmaSignals Pre-extracted signals from a Figma subtree.
     * @return Non-negative semantic overlap score.
     */
    private fun scoreSemanticSignals(composeSignals: SubtreeSignals, figmaSignals: SubtreeSignals): Int {
        var overlap = 0
        for (text in composeSignals.texts) {
            if (text in figmaSignals.texts) overlap += TEXT_OVERLAP_WEIGHT
        }
        for (name in composeSignals.names) {
            if (name in figmaSignals.names) overlap += NAME_OVERLAP_WEIGHT
        }
        return overlap
    }

    /**
     * Collects the literal texts under [root], trimmed and in lower case, up to a fixed limit.
     */
    private fun collectKnownTexts(root: ContainerNode, maxDepth: Int = MAX_TEXT_SCAN_DEPTH): Set<String> {
        val texts = LinkedHashSet<String>()
        forEachBoundedNode(
            roots = listOf(root),
            maxDepth = maxDepth,
            shouldContinue = { texts.size < MAX_COLLECTED_TEXTS }
        ) { node ->
            if (node is TextNode && hasKnownText(node)) {
                texts.add(node.text.trim().lowercase(Locale.ROOT))
            }
        }
        return texts
    }

    /**
     * Performs a breadth-first traversal from [roots] up to [maxDepth], stopping early when
     * [shouldContinue] returns `false`, and invokes [visit] on each visited node.
     */
    private inline fun forEachBoundedNode(
        roots: List<LayoutNode>,
        maxDepth: Int,
        shouldContinue: () -> Boolean,
        visit: (LayoutNode) -> Unit
    ) {
        val queue = ArrayDeque<Pair<LayoutNode, Int>>()
        for (root in roots) {
            queue.addLast(root to 0)
        }
        while (queue.isNotEmpty() && shouldContinue()) {
            val (node, depth) = queue.removeFirst()
            visit(node)
            if (depth >= maxDepth) continue
            when (node) {
                is ContainerNode -> for (child in node.children) queue.addLast(child to depth + 1)
                is RepeatNode -> for (child in node.nodes) queue.addLast(child to depth + 1)
                is ChoiceNode -> for (branch in node.branches) {
                    for (child in branch.nodes) queue.addLast(child to depth + 1)
                }
                is TextNode, is LeafNode -> Unit
            }
        }
    }

    /**
     * Records a non-blank, non-generic node name into [target] until [MAX_OVERLAP_NAMES] is reached.
     *
     * @param rawName Raw layer or component name from IR.
     * @param target Destination set of normalized non-generic names.
     */
    private fun recordNonGenericName(rawName: String?, target: MutableSet<String>) {
        if (target.size >= MAX_OVERLAP_NAMES || rawName.isNullOrBlank()) return
        val normalized = rawName.trim().lowercase(Locale.ROOT)
        if (normalized !in GENERIC_LAYER_NAMES) {
            target.add(normalized)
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
    fun isStructurallyCompatible(figma: LayoutNode, compose: LayoutNode): Boolean =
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

    /**
     * Computes a deterministic similarity score between [figma] and [compose] up to bounded depth.
     * Higher scores indicate stronger structural and semantic resemblance.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Compose IR node.
     * @param depth Remaining recursive depth budget (defaults to [MAX_SCORING_DEPTH]).
     * @return Deterministic integer similarity score.
     */
    fun scoreNodePair(
        figma: LayoutNode,
        compose: LayoutNode,
        depth: Int = MAX_SCORING_DEPTH
    ): Int = when (val compose = asShapeLeafFor(figma, compose)) {
        is ContainerNode -> if (figma is ContainerNode) scoreContainers(figma, compose, depth) else 0
        is TextNode -> if (figma is TextNode) scoreTexts(figma, compose) else 0
        is LeafNode -> when {
            figma is LeafNode -> scoreLeaves(figma, compose)
            isControlAgainstContainer(figma, compose) -> scoreControlAgainstContainer(figma as ContainerNode, compose)
            else -> 0
        }
        is ChoiceNode -> scoreChoiceAgainstSingle(figma, compose, depth)
        is RepeatNode -> {
            val head = compose.nodes.firstOrNull()
            if (depth > 0 && head != null) scoreNodePair(figma, head, depth - 1) else 0
        }
    }

    /**
     * Scores a concrete node pair for unordered (z-order) alignment. Returns `0` when the pair
     * lacks sufficient evidence to prevent blind pairings (e.g. a scroll column vs. a background leaf).
     * Allows a standard Compose `Canvas` leaf to pair with a pure graphic Figma container containing
     * no text nodes.
     */
    internal fun scoreForUnorderedMatch(figma: LayoutNode, compose: LayoutNode): Int {
        val compose = asShapeLeafFor(figma, compose)
        if (figma is ContainerNode &&
            compose is LeafNode &&
            compose.kind == LeafKind.GENERIC &&
            compose.name.equals("Canvas", ignoreCase = true) &&
            isPureGraphicContainer(figma)
        ) {
            return SCORE_CANVAS_GRAPHIC_MATCH
        }

        val evidence = compareSiblings(figma, compose)
        if (evidence == SiblingMatchEvidence.INCOMPATIBLE_TYPES) return 0
        if (evidence == SiblingMatchEvidence.SEMANTIC_CONFLICT &&
            !(figma is ContainerNode && compose is ContainerNode && hasContainerMatchEvidence(figma, compose))
        ) {
            return 0
        }

        val score = scoreNodePair(figma, compose)
        return when (compose) {
            is ContainerNode if figma is ContainerNode -> {
                if (!hasContainerMatchEvidence(figma, compose) || score < MIN_UNORDERED_CONTAINER_SCORE) 0 else score
            }
            is TextNode if figma is TextNode -> {
                // A text read from data, e.g. `Text(item.title)`, has no wording to compare. The same
                // font size is then the evidence that it is the design text at this place.
                val sized = if (evidence == SiblingMatchEvidence.TYPE_ONLY && !hasKnownText(compose) &&
                    hasSameFontSize(figma, compose)
                ) score + SCORE_SAME_FONT_SIZE else score
                if (evidence.hasSemanticMatch || sized >= MIN_UNORDERED_LEAF_OR_TEXT_SCORE) sized else 0
            }
            is LeafNode if figma is LeafNode -> {
                if (evidence.hasSemanticMatch || score >= MIN_UNORDERED_LEAF_OR_TEXT_SCORE) score else 0
            }
            else -> 0
        }
    }

    /**
     * Scores how well one candidate Figma group matches a [RepeatNode]'s template list [template].
     *
     * Enforces structural compatibility and content-profile sanity (rejecting empty decorative
     * dot containers against multi-child content cards, and text templates against pure graphic
     * containers) so list matching ranks true homogeneous item containers highest.
     *
     * @param figmaGroup Candidate consecutive Figma nodes matching `template.size`.
     * @param template Single-iteration template nodes from [RepeatNode.nodes].
     * @return Average item similarity score (`0` if incompatible or empty).
     */
    internal fun scoreRepeatTemplateGroup(
        figmaGroup: List<LayoutNode>,
        template: List<LayoutNode>
    ): Int {
        if (template.isEmpty() || figmaGroup.size != template.size) return 0
        var total = 0
        for (index in template.indices) {
            val itemScore = scoreRepeatTemplateItem(figmaGroup[index], template[index])
            if (itemScore <= 0) return 0
            total += itemScore
        }
        return total / template.size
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
            is TextNode -> if (figma is TextNode) scoreTexts(figma, templateNode) else 0
            is LeafNode -> if (figma is LeafNode) scoreLeaves(figma, templateNode) else 0
            is ChoiceNode -> scoreChoiceAgainstSingle(figma, templateNode, MAX_SCORING_DEPTH)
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
        val templateHead = templateChildren.firstOrNull { !(it is LeafNode && it.kind == LeafKind.SPACER) }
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

    /**
     * Scores two ordered sibling sequences pairwise up to [maxWindow] elements, applying a small
     * penalty for unmatched required nodes so empty choice branches win when trailing siblings align.
     *
     * @param figmaNodes Remaining Figma sibling nodes.
     * @param composeNodes Candidate Compose sibling nodes (e.g. spliced choice branch + following siblings).
     * @param maxWindow Maximum number of leading positions to compare.
     * @return Deterministic aggregate similarity score for the sequence alignment.
     */
    fun scoreSequence(
        figmaNodes: List<LayoutNode>,
        composeNodes: List<LayoutNode>,
        maxWindow: Int = 6
    ): Int {
        val figmaWindow = min(figmaNodes.size, maxWindow)
        val composeWindow = min(composeNodes.size, maxWindow)
        val pairedCount = min(figmaWindow, composeWindow)

        var total = 0
        for (i in 0 until pairedCount) {
            total += scoreNodePair(figmaNodes[i], composeNodes[i])
        }

        // Penalize surplus unmatched non-optional Compose nodes or leftover Figma nodes within the window
        for (i in pairedCount until composeWindow) {
            if (!composeNodes[i].isOptional) {
                total += UNMATCHED_NODE_PENALTY
            }
        }
        // A RepeatNode can consume multiple Figma siblings, so leftover Figma nodes are not penalized
        // as unmatched when a repeat is present in the Compose window.
        val hasRepeatInCompose = (0 until composeWindow).any { composeNodes[it] is RepeatNode }
        if (!hasRepeatInCompose) {
            total += (figmaWindow - pairedCount) * UNMATCHED_NODE_PENALTY
        }
        return total
    }

    /**
     * Scores two containers by direction and children. Direction is skipped when either side
     * is unknown, e.g. a design frame without Auto Layout.
     */
    private fun scoreContainers(
        figma: ContainerNode,
        compose: ContainerNode,
        depth: Int
    ): Int {
        var score = SCORE_SAME_TYPE

        // Skip direction bonus/penalty when either side is Unknown (e.g. Figma frame lacking Auto Layout)
        when (val dir = compareIrValue(figma.direction, compose.direction)) {
            is IrValueComparison.BothKnown -> {
                score += if (dir.figma == dir.compose) SCORE_SAME_DIRECTION else SCORE_DIRECTION_MISMATCH_PENALTY
            }
            is IrValueComparison.Skipped,
            IrValueComparison.BothAbsent,
            is IrValueComparison.PresenceMismatch -> Unit
        }

        if (hasMatchingLabel(figma.name, compose.name) || isFloatingActionButtonPair(figma, compose)) {
            score += SCORE_SAME_NAME
        }

        if (depth >= MAX_SCORING_DEPTH) {
            val sharedTexts = min(countSharedKnownTexts(figma, compose), MAX_SAMPLED_CHILDREN)
            score += sharedTexts * SCORE_EXACT_TEXT
        }

        if (depth > 0 && figma.children.isNotEmpty() && compose.children.isNotEmpty()) {
            val sampleCount = min(min(figma.children.size, compose.children.size), MAX_SAMPLED_CHILDREN)
            for (i in 0 until sampleCount) {
                // Divide nested score to keep direct node matches dominant over deep descendants
                score += scoreNodePair(figma.children[i], compose.children[i], depth - 1) / 2
            }
        }
        return score
    }

    /** Returns `true` when both texts have a known font size and the sizes are equal. */
    private fun hasSameFontSize(figma: TextNode, compose: TextNode): Boolean {
        val designSize = figma.fontSizeSp.knownValue() ?: return false
        val composeSize = compose.fontSizeSp.knownValue() ?: return false
        return abs(designSize - composeSize) < FONT_SIZE_TOLERANCE_SP
    }

    /**
     * Scores two texts by their content, with less for a case-insensitive match, and by name.
     */
    private fun scoreTexts(figma: TextNode, compose: TextNode): Int {
        var score = SCORE_SAME_TYPE
        val figmaText = figma.text.trim()
        val composeText = compose.text.trim()
        if (figmaText.isNotEmpty() && composeText.isNotEmpty()) {
            if (figmaText == composeText) {
                score += SCORE_EXACT_TEXT
            } else if (figmaText.equals(composeText, ignoreCase = true)) {
                score += SCORE_CASE_INSENSITIVE_TEXT
            }
        }
        if (hasMatchingLabel(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        return score
    }

    /**
     * Scores two leaves by kind, name and tint. The same known tint separates icons that only
     * differ by colour, e.g. `when (state) { Correct -> Icon(tint = Blue); Incorrect -> Icon(tint = Red) }`
     * against a red design icon.
     */
    private fun scoreLeaves(figma: LeafNode, compose: LeafNode): Int {
        var score = SCORE_SAME_TYPE
        if (figma.kind == compose.kind) {
            score += SCORE_SAME_LEAF_KIND
        }
        if (hasMatchingLabel(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        // Compare by hex, so a theme token and a literal with the same colour count as the same tint.
        val figmaTint = figma.tint.knownValue()?.hexValue?.knownValue()
        val composeTint = compose.tint.knownValue()?.hexValue?.knownValue()
        if (figmaTint != null && figmaTint.equals(composeTint, ignoreCase = true)) {
            score += SCORE_SAME_TINT
        }
        return score
    }

    /**
     * Scores a design node against the first node of each branch and returns the best score.
     */
    private fun scoreChoiceAgainstSingle(
        figma: LayoutNode,
        choice: ChoiceNode,
        depth: Int
    ): Int {
        if (depth <= 0) return 0
        var best = 0
        for (branch in choice.branches) {
            val head = branch.nodes.firstOrNull() ?: continue
            val candidateScore = scoreNodePair(figma, head, depth - 1)
            if (candidateScore > best) {
                best = candidateScore
            }
        }
        return best
    }

    /**
     * Returns `true` when [container] has at least one child and every bounded descendant up to
     * [MAX_TEXT_SCAN_DEPTH] is either a container or a purely graphical [LeafNode] (no text,
     * repeat, choice, divider, or spacer leaves).
     */
    internal fun isPureGraphicContainer(container: ContainerNode): Boolean {
        if (container.children.isEmpty()) return false
        var hasGraphicLeaf = false
        var pureGraphic = true
        forEachBoundedNode(
            roots = container.children,
            maxDepth = MAX_TEXT_SCAN_DEPTH,
            shouldContinue = { pureGraphic }
        ) { node ->
            when (node) {
                is LeafNode -> if (node.kind in GRAPHIC_LEAF_KINDS) {
                    hasGraphicLeaf = true
                } else {
                    pureGraphic = false
                }
                is ContainerNode -> Unit
                is TextNode, is RepeatNode, is ChoiceNode -> pureGraphic = false
            }
        }
        return pureGraphic && hasGraphicLeaf
    }

    /**
     * Returns [compose] as a shape leaf when [figma] is a shape leaf and [compose] is an empty
     * container that only paints, e.g. `Box(Modifier.size(25.dp).border(2.dp, color, CircleShape))`
     * against a design ellipse. Compose has no separate shape element, so an empty painted box is
     * how a circle or rectangle is drawn. The leaf keeps the box's id, size and style. It has no
     * name, because a function name such as `EmptyIndicator` is not a layer name and should not
     * count against a design name such as `Ellipse 2`. The leaf is only used for scoring; the rules
     * still compare the paint and the size on the original box.
     *
     * @param figma Design node the Compose node is compared with.
     * @param compose Compose node to read as a shape.
     * @return A [LeafKind.GENERIC] leaf for an empty painted box against a shape leaf, otherwise [compose].
     */
    internal fun asShapeLeafFor(figma: LayoutNode, compose: LayoutNode): LayoutNode {
        if (figma !is LeafNode || figma.kind != LeafKind.GENERIC) return compose
        if (compose !is ContainerNode || compose.children.isNotEmpty()) return compose
        // Only a box that draws something counts, e.g. `.background(...)` or `.border(...)`.
        if (compose.style.background == IrValue.Absent && compose.style.border == IrValue.Absent) return compose
        return LeafNode(
            kind = LeafKind.GENERIC,
            id = compose.id,
            sourceLocation = compose.sourceLocation,
            constraints = compose.constraints,
            style = compose.style,
            isOptional = compose.isOptional,
            isOverlay = compose.isOverlay
        )
    }

    /**
     * Returns true when [compose] is an atomic selection control (`Switch`, `Checkbox`, `RadioButton`)
     * and [figma] is a non-textual component/frame container representing that control.
     */
    private fun isControlAgainstContainer(figma: LayoutNode, compose: LayoutNode): Boolean =
        compose is LeafNode &&
            compose.kind == LeafKind.CONTROL &&
            figma is ContainerNode &&
            !hasTextDescendant(figma)

    private fun compareControlWithContainer(figma: ContainerNode, compose: LeafNode): SiblingMatchEvidence {
        val nameMatch = compareNames(figma.name, compose.name)
        return if (nameMatch == SiblingMatchEvidence.NAME_MATCH) {
            SiblingMatchEvidence.TEXT_OR_KIND_MATCH_WITH_NAME
        } else {
            SiblingMatchEvidence.TEXT_OR_KIND_MATCH
        }
    }

    private fun scoreControlAgainstContainer(figma: ContainerNode, compose: LeafNode): Int {
        val nameBonus = if (compareNames(figma.name, compose.name) == SiblingMatchEvidence.NAME_MATCH) 8 else 0
        return MIN_UNORDERED_LEAF_OR_TEXT_SCORE + nameBonus
    }

    private fun hasTextDescendant(container: ContainerNode, remainingDepth: Int = 4): Boolean {
        if (remainingDepth <= 0) return false
        for (child in container.children) {
            if (child is TextNode) return true
            if (child is ContainerNode && hasTextDescendant(child, remainingDepth - 1)) return true
        }
        return false
    }

    private fun isCompatibleLeafKind(figmaKind: LeafKind, composeKind: LeafKind): Boolean =
        figmaKind == composeKind ||
            figmaKind == LeafKind.GENERIC ||
            composeKind == LeafKind.GENERIC ||
            (figmaKind == LeafKind.ICON && composeKind == LeafKind.IMAGE) ||
            (figmaKind == LeafKind.ICON && composeKind == LeafKind.CONTROL)

    /**
     * Returns `true` when [figmaLabel] and [composeLabel] match case-insensitively after removing
     * spaces, hyphens, and underscores. A designer's layer name such as `Top app bar` or
     * `top-app-bar` therefore matches the Compose call `TopAppBar`.
     *
     * @param figmaLabel Figma layer name.
     * @param composeLabel Compose node name, usually the composable call name.
     * @return `true` when both labels are non-blank and equal after normalization.
     */
    internal fun hasMatchingLabel(figmaLabel: String?, composeLabel: String?): Boolean {
        if (figmaLabel.isNullOrBlank() || composeLabel.isNullOrBlank()) return false
        val figmaKey = normalizeLabel(figmaLabel)
        val composeKey = normalizeLabel(composeLabel)
        return figmaKey.isNotEmpty() && figmaKey.equals(composeKey, ignoreCase = true)
    }

    /**
     * Returns `true` when [compose] is a Material floating action button and [figma] is its design
     * layer. Either the layer name says so, e.g. `FAB`, `Floating action button` or
     * `FAB / Add`, or the layer has the button's shape: one icon inside a frame of the same fixed
     * size as the button, e.g. a 60x60dp frame holding a plus icon against `FloatingActionButton(Modifier.size(60.dp))`.
     *
     * @param figma Candidate design container.
     * @param compose Candidate Compose container.
     */
    internal fun isFloatingActionButtonPair(figma: ContainerNode, compose: ContainerNode): Boolean {
        if (compose.name !in FLOATING_ACTION_BUTTONS) return false
        if (isFloatingActionButtonLabel(figma.name)) return true
        if (!reachesSingleIconLeaf(figma)) return false
        return hasSameFixedSize(figma.constraints.horizontal, compose.constraints.horizontal) &&
            hasSameFixedSize(figma.constraints.vertical, compose.constraints.vertical)
    }

    /** Reads `FAB`, `Floating action button` and names starting with `FAB /` or `FAB -`. */
    private fun isFloatingActionButtonLabel(name: String?): Boolean {
        val label = name?.trim()?.lowercase(Locale.ROOT) ?: return false
        return label == "fab" || normalizeLabel(label) == "floatingactionbutton" || FAB_NAME_PREFIX.containsMatchIn(label)
    }

    /** Compares two fixed sizes within [FAB_SIZE_TOLERANCE_DP]; any other sizing is no evidence. */
    private fun hasSameFixedSize(figma: IrValue<SizingRule>, compose: IrValue<SizingRule>): Boolean {
        val designDp = (figma.knownValue() as? SizingRule.FIXED)?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        val composeDp = (compose.knownValue() as? SizingRule.FIXED)?.measure?.knownValue()?.valueDp?.knownValue() ?: return false
        return abs(designDp - composeDp) <= FAB_SIZE_TOLERANCE_DP
    }

    /** Material 3 floating action buttons, as named in the Compose IR. */
    private val FLOATING_ACTION_BUTTONS = setOf(
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "ExtendedFloatingActionButton"
    )

    /** Names such as `FAB / Add` or `FAB - primary`. */
    private val FAB_NAME_PREFIX = Regex("^fab\\s*[/\\-\u2013]")

    /** Same as the default comparison tolerance, so a 1dp rounding in the design still counts. */
    private const val FAB_SIZE_TOLERANCE_DP: Float = 1f

    /** Returns `true` when [name] holds at least one letter or digit, e.g. `Icon` but not `􀁣`. */
    private fun isLabel(name: String?): Boolean = name != null && name.any { it.isLetterOrDigit() }

    /** Removes word separators so `Top app bar`, `top_app_bar`, and `TopAppBar` compare equal. */
    private fun normalizeLabel(label: String): String =
        label.filterNot { it.isWhitespace() || it == '-' || it == '_' }
}
