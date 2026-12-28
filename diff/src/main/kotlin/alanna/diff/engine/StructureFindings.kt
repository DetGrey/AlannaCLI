package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.IrConformanceDiffVisitor.Companion.RULE_EXTRA_NODE_WARNING
import alanna.diff.engine.IrConformanceDiffVisitor.Companion.RULE_MISSING_NODE_ERROR
import alanna.diff.engine.IrConformanceDiffVisitor.Companion.RULE_NODE_TYPE_MISMATCH
import alanna.diff.engine.IrConformanceDiffVisitor.Companion.RULE_REPEAT_COUNT_MISMATCH
import alanna.diff.engine.folding.isDividerNode

/** Design leaf kinds a modifier can draw, e.g. with `drawBehind { drawImage(...) }`. */
private val MODIFIER_DRAWN_KINDS = setOf(LeafKind.IMAGE, LeafKind.ICON)

/**
 * Builds the findings about a loop as a whole: a known number of iterations that differs from the number of
 * design items, and a divider between the items that no design item has.
 *
 * @param parentFigma Design container holding the items.
 * @param repeat Compose loop.
 * @param matchedGroups Design layers found for each iteration.
 * @return The findings, empty when the loop fits.
 */
internal fun buildRepeatFindings(
    parentFigma: ContainerNode,
    repeat: RepeatNode,
    matchedGroups: List<List<LayoutNode>>
): List<LayoutDiagnostic> = buildList {
    val knownCount = repeat.count.knownValue()
    if (knownCount != null && matchedGroups.size != knownCount) {
        add(
            LayoutDiagnostic(
                ruleId = RULE_REPEAT_COUNT_MISMATCH,
                severity = DiagnosticSeverity.ERROR,
                message = "Expected $knownCount repeated item(s) from Compose loop, but found ${matchedGroups.size} matching item(s) in Figma.",
                expected = knownCount.toString(),
                actual = matchedGroups.size.toString()
            ).withNodes(parentFigma, repeat)
        )
    }
    val divider = repeat.nodes.lastOrNull()
    if (divider != null && isUnusedOptionalDivider(divider, repeat, matchedGroups)) {
        add(buildExtraNode(parentFigma, (divider as? ContainerNode)?.children?.singleOrNull() ?: divider))
    }
}

/** Returns `true` when a loop ends with an optional [divider] that none of its two or more design items has. */
private fun isUnusedOptionalDivider(
    divider: LayoutNode,
    repeat: RepeatNode,
    matchedGroups: List<List<LayoutNode>>
): Boolean = repeat.nodes.size >= 2 && divider.isOptional && isDividerNode(divider) &&
    matchedGroups.size >= 2 && matchedGroups.all { it.size < repeat.nodes.size }

/**
 * Builds the diagnostic for a pair whose node types differ, e.g. a text against a container.
 */
internal fun buildTypeMismatch(figma: LayoutNode, compose: LayoutNode): LayoutDiagnostic {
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

/** Builds the finding for a design layer without a Compose counterpart. */
internal fun buildMissingNode(figma: LayoutNode, parentCompose: LayoutNode): LayoutDiagnostic {
    val expected = describeNode(figma)
    return LayoutDiagnostic(
        ruleId = RULE_MISSING_NODE_ERROR,
        severity = DiagnosticSeverity.ERROR,
        message = "Figma child $expected has no matching Compose node.",
        expected = expected
    ).withNodes(figma, parentCompose)
}

/** Builds the finding for a Compose child without a design counterpart. */
internal fun buildExtraNode(parentFigma: ContainerNode, compose: LayoutNode): LayoutDiagnostic {
    val actual = describeNode(compose)
    return LayoutDiagnostic(
        ruleId = RULE_EXTRA_NODE_WARNING,
        severity = DiagnosticSeverity.WARNING,
        message = "Compose child $actual has no matching Figma node.",
        actual = actual
    ).withNodes(parentFigma, compose)
}

/**
 * Returns `true` when [figma] is a picture that a modifier Alanna could not read may draw on
 * [parentCompose], e.g. the bike image of a design card against
 * `Box(Modifier.artworkLayer(R.drawable.bike, ...)) { Text("30% Off") }`.
 */
internal fun mayBeDrawnByUnreadModifier(figma: LayoutNode, parentCompose: LayoutNode): Boolean =
    parentCompose is ContainerNode && parentCompose.hasUnreadModifier &&
        figma is LeafNode && figma.kind in MODIFIER_DRAWN_KINDS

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
