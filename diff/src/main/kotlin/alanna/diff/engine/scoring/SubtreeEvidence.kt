package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind

/** How deep a subtree is searched for texts and other content. */
internal const val MAX_TEXT_SCAN_DEPTH: Int = 8
private const val MAX_TEMPLATE_LABEL_DEPTH: Int = 7
private const val MIN_TEMPLATE_TEXT_LENGTH: Int = 6
private const val MAX_COLLECTED_TEXTS: Int = 24
private const val MAX_OVERLAP_DEPTH: Int = 7
private const val MAX_OVERLAP_TEXTS: Int = 24
private const val MAX_OVERLAP_NAMES: Int = 24
private const val TEXT_OVERLAP_WEIGHT: Int = 10
private const val NAME_OVERLAP_WEIGHT: Int = 4
private const val REPEAT_OVERLAP_WEIGHT: Int = 5

/**
 * Bounded semantic and structural signals extracted from a subtree for tie-breaking and overlap checks.
 */
internal data class SubtreeSignals(
    val texts: Set<String>,
    val names: Set<String>,
    val hasRepeat: Boolean,
    val hasMultiChildGroup: Boolean
)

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
                    texts.add(node.text.matchKey())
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
 * Records a non-blank, non-generic node name into [target] until [MAX_OVERLAP_NAMES] is reached.
 *
 * @param rawName Raw layer or component name from IR.
 * @param target Destination set of normalized non-generic names.
 */
private fun recordNonGenericName(rawName: String?, target: MutableSet<String>) {
    if (rawName == null || target.size >= MAX_OVERLAP_NAMES || isGenericLayerName(rawName)) return
    target.add(rawName.matchKey())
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

/** Returns `true` when the wording of [node] is known, unlike a text read from data or a string resource. */
internal fun hasKnownText(node: TextNode): Boolean =
    node.text.isNotBlank() &&
        node.textSourceKind != TextSourceKind.EXPRESSION &&
        node.textSourceKind != TextSourceKind.RESOURCE_REFERENCE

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
            texts.add(node.text.matchKey())
        }
    }
    return texts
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
    return figma.text.matchKey().startsWith(prefix)
}

/** Matches fixed words at the end of an interpolated string without guessing its runtime value. */
internal fun matchesTemplateEnding(figmaText: String, compose: TextNode, hints: ComposeMatchHints): Boolean {
    if (compose.textSourceKind != TextSourceKind.EXPRESSION) return false
    val suffix = hints.findTextSuffix(compose.text)?.trimEnd() ?: return false
    if (suffix.count(Char::isLetter) < MIN_TEMPLATE_TEXT_LENGTH) return false
    val prefix = hints.findTextPrefix(compose.text)?.trimStart().orEmpty()
    val design = figmaText.foldWhitespace()
    return design.length >= prefix.length + suffix.length &&
        design.startsWith(prefix, ignoreCase = true) && design.endsWith(suffix, ignoreCase = true)
}

/** Extracts a literal prefix long enough to act as a matching signal. */
private fun templatePrefix(node: TextNode, hints: ComposeMatchHints): String? {
    val prefix = hints.findTextPrefix(node.text)?.matchKey() ?: return null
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
 * Performs a breadth-first traversal from [roots] up to [maxDepth], stopping early when
 * [shouldContinue] returns `false`, and invokes [visit] on each visited node.
 */
internal inline fun forEachBoundedNode(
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
