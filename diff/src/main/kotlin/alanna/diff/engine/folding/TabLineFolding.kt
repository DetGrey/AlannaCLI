package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownValue
import alanna.diff.shared.isDividerNode

/** Highest line that can be the line below a row of tabs. */
private const val MAX_TAB_DIVIDER_HEIGHT_DP: Float = 1f

/** Highest line that can mark the selected tab. Material 3 uses 2dp and 3dp. */
private const val MAX_TAB_INDICATOR_HEIGHT_DP: Float = 4f

/** Highest frame around the mark of the selected tab, which can leave a little space beside the line. */
private const val MAX_TAB_INDICATOR_FRAME_HEIGHT_DP: Float = 6f

/** How many one-child frames inside a tab are searched for the mark, e.g. a state layer around the tab's content. */
private const val MAX_TAB_WRAPPER_DEPTH: Int = 3

/**
 * Leaves out the lines that a Compose tab row draws itself, so they are not reported as missing in the code:
 * 1. **The mark of the selected tab:** the last layer inside a tab, see [withoutIndicators].
 * 2. **The line below the tabs:** the layer after the tabs in the container that holds them, see [withoutTabDivider].
 *
 * Example: `Column { TabRow { ... }; List() }` against `[tabs, line, list]` is compared with `[tabs, list]`.
 *
 * @param figma Design container.
 * @param compose Compose container it is compared with.
 * @return [figma] without the lines, or [figma] unchanged when [compose] neither is nor holds a tab row.
 */
internal fun withoutTabLines(figma: ContainerNode, compose: ContainerNode): ContainerNode = when {
    compose.role == ContainerRole.TAB_ROW -> withoutIndicators(figma, compose)
    else -> tabRowParent(compose)?.let { withoutTabDivider(figma, it) } ?: figma
}

/** Returns the container that holds a tab row directly: [compose], or a plain layout in the body of a scaffold. */
private fun tabRowParent(compose: ContainerNode): ContainerNode? {
    val candidates = if (compose.role == ContainerRole.SCAFFOLD) {
        listOf(compose) + compose.children.filterIsInstance<ContainerNode>().filter { it.role == ContainerRole.LAYOUT }
    } else {
        listOf(compose)
    }
    return candidates.firstOrNull { parent -> parent.children.any { (it as? ContainerNode)?.role == ContainerRole.TAB_ROW } }
}

/** Removes the mark from each tab in [figma], see [withoutMark]. The marks are kept when a tab in the code ends with a line of its own. */
private fun withoutIndicators(figma: ContainerNode, tabRow: ContainerNode): ContainerNode {
    if (tabsIn(tabRow.children).any(::endsWithIndicator)) return figma
    val tabs = figma.children.map { tab -> if (tab is ContainerNode) withoutMark(tab, MAX_TAB_WRAPPER_DEPTH) else tab }
    return if (tabs == figma.children) figma else figma.copy(children = tabs)
}

/**
 * Removes the mark of the selected tab from [node]. Without a mark of its own, a node with one child frame is
 * searched inside that frame, at most [remainingDepth] levels down.
 */
private fun withoutMark(node: ContainerNode, remainingDepth: Int): ContainerNode {
    if (endsWithIndicator(node)) return withoutLastChild(node)
    val frame = node.children.singleOrNull() as? ContainerNode ?: return node
    if (remainingDepth == 0) return node
    val stripped = withoutMark(frame, remainingDepth - 1)
    return if (stripped === frame) node else node.copy(children = listOf(stripped))
}

/** Returns the tabs in [nodes]. A loop such as `titles.forEach { Tab(...) }` holds them one level down. */
private fun tabsIn(nodes: List<LayoutNode>): List<ContainerNode> = nodes.flatMap { node ->
    when (node) {
        is ContainerNode -> listOf(node)
        is RepeatNode -> tabsIn(node.nodes)
        else -> emptyList()
    }
}

/** Removes the last child. A single child left has no neighbour, so the spacing is removed too. */
private fun withoutLastChild(tab: ContainerNode): ContainerNode {
    val rest = tab.children.dropLast(1)
    return tab.copy(children = rest, spacing = if (rest.size > 1) tab.spacing else IrValue.Absent)
}

/**
 * Removes a line right after a row of tabs. It is kept when the code has a divider of its own. When the design holds
 * the whole content in one child with other layers on top, e.g. `[Content[tabs, line, list], menu]`, the line is
 * removed inside that child, because its children are then paired with the children in the code.
 */
private fun withoutTabDivider(figma: ContainerNode, tabRowParent: ContainerNode): ContainerNode {
    if (tabRowParent.children.any(::isDividerNode)) return figma
    val content = figma.children.singleOrNull { !it.isOverlay } as? ContainerNode ?: return withoutLineAfterTabs(figma)
    val stripped = withoutLineAfterTabs(content)
    if (stripped === content) return figma
    return figma.copy(children = figma.children.map { if (it === content) stripped else it })
}

private fun withoutLineAfterTabs(figma: ContainerNode): ContainerNode {
    val children = figma.children.filterIndexed { index, child ->
        val previous = figma.children.getOrNull(index - 1)
        !(isTabDivider(child) && previous != null && looksLikeTabs(previous))
    }
    return if (children.size == figma.children.size) figma else figma.copy(children = children)
}

/** Returns `true` for a horizontal row where at least one child ends with a mark for the selected tab. */
private fun looksLikeTabs(node: LayoutNode): Boolean =
    node is ContainerNode &&
        node.direction.knownValue() == LayoutDirection.HORIZONTAL &&
        node.children.size > 1 &&
        node.children.any { it is ContainerNode && endsWithIndicator(it) }

private fun endsWithIndicator(tab: ContainerNode): Boolean =
    tab.children.size > 1 && tab.children.last().let { it.isLineOfAtMost(MAX_TAB_INDICATOR_HEIGHT_DP) || isFramedIndicator(it) }

/** Returns `true` for a low frame that only holds one shape, which is how a design kit can draw the mark. */
private fun isFramedIndicator(node: LayoutNode): Boolean {
    if (node !is ContainerNode || node.children.singleOrNull() !is LeafNode) return false
    val height = node.constraints.vertical.fixedDpOrNull() ?: return false
    return height <= MAX_TAB_INDICATOR_FRAME_HEIGHT_DP
}

private fun isTabDivider(node: LayoutNode): Boolean = isDividerNode(node) ||
    (node.isLineOfAtMost(MAX_TAB_DIVIDER_HEIGHT_DP) && node.constraints.horizontal.knownValue() is SizingRule.FILL)

/** Returns `true` for a plain shape or divider that is no higher than [maxHeightDp]. */
private fun LayoutNode.isLineOfAtMost(maxHeightDp: Float): Boolean {
    if (this !is LeafNode || (kind != LeafKind.GENERIC && kind != LeafKind.DIVIDER)) return false
    val height = constraints.vertical.fixedDpOrNull() ?: return false
    return height <= maxHeightDp
}
