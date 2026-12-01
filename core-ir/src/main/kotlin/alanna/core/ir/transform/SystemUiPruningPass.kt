package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import java.util.Locale

/**
 * Immutable Parr Pattern 15 Tree Rewriter that prunes OS system-chrome overlays
 * (e.g. `Status Bar`, `StatusBar / iPhone 13`, `Home Indicator`) from the top levels
 * of a layout tree (NFR-07).
 *
 * Only nodes at depth `1..maxDepth` below the root are eligible for pruning; the root node
 * itself (`depth == 0`) and deeply nested domain components beyond `maxDepth` are always kept.
 *
 * @param maxDepth Maximum nesting depth below the root to inspect for system-UI overlays (default `2`).
 * @param matchHints Original design positions used to verify that an unnamed bar is at the screen top.
 * @return A new [LayoutNode] tree with matching top-level system-chrome nodes removed.
 */
fun LayoutNode.pruneSystemUiNodes(
    maxDepth: Int = DEFAULT_SYSTEM_UI_PRUNE_DEPTH,
    matchHints: LayoutMatchHints = LayoutMatchHints()
): LayoutNode {
    val screenTop = matchHints.findDesignSection(this)?.verticalBounds?.top
    return pruneSystemUiAtDepth(0, maxDepth.coerceAtLeast(0), matchHints, screenTop)
}

private const val DEFAULT_SYSTEM_UI_PRUNE_DEPTH: Int = 2

private val SYSTEM_UI_PREFIXES: List<String> = listOf(
    "status bar",
    "statusbar",
    "home indicator",
    "system navigation bar",
    "navigation bar indicator",
    "iphone status bar",
    "android status bar"
)

/** Prunes known names and checks unnamed bars only at the top of the screen. */
private fun LayoutNode.pruneSystemUiAtDepth(
    depth: Int,
    maxDepth: Int,
    matchHints: LayoutMatchHints,
    screenTop: Float?
): LayoutNode = when (this) {
    is ContainerNode -> {
        val nextDepth = depth + 1
        val prunedChildren = if (nextDepth <= maxDepth) {
            children.mapIndexedNotNull { index, child ->
                when {
                    isSystemUiOverlayName(child.name) -> null
                    // Generic-named status bar exported without a recognizable layer name.
                    isAtScreenTop(child, depth, index, matchHints, screenTop) &&
                        isClockStatusBar(child, matchHints) -> null
                    else -> child.pruneSystemUiAtDepth(nextDepth, maxDepth, matchHints, screenTop)
                }
            }
        } else {
            children
        }
        copy(children = prunedChildren)
    }
    is ChoiceNode -> copy(
        branches = branches.map { branch ->
            branch.copy(nodes = pruneOverlayNodes(branch.nodes, depth, maxDepth))
        }
    )
    is RepeatNode -> copy(nodes = pruneOverlayNodes(nodes, depth, maxDepth))
    is TextNode, is LeafNode -> this
}

private fun pruneOverlayNodes(
    nodes: List<LayoutNode>,
    depth: Int,
    maxDepth: Int
): List<LayoutNode> = nodes.mapNotNull { node ->
    if (depth in 1..maxDepth && isSystemUiOverlayName(node.name)) {
        null
    } else {
        node.pruneSystemUiAtDepth(depth, maxDepth, LayoutMatchHints(), null)
    }
}

private const val MAX_STATUS_BAR_HEIGHT_DP: Float = 44f

private val CLOCK_TEXT_REGEX: Regex = Regex("""(?:[01]?\d|2[0-3]):[0-5]\d""")

/** Checks direct screen children and bars inside a top-level overlay using the original bounds. */
private fun ContainerNode.isAtScreenTop(
    child: LayoutNode,
    depth: Int,
    index: Int,
    matchHints: LayoutMatchHints,
    screenTop: Float?
): Boolean {
    if (screenTop == null) return depth == 0 && index == 0
    if (depth != 0 && (depth != 1 || !isOverlay ||
            matchHints.findDesignSection(this)?.verticalBounds?.top != screenTop)
    ) return false
    return matchHints.findDesignSection(child)?.verticalBounds?.top == screenTop
}

/** Checks for one clock and at least one icon, with no other visible content. */
private fun isClockStatusBar(node: LayoutNode, matchHints: LayoutMatchHints): Boolean {
    if (node !is ContainerNode) return false
    val fixed = node.constraints.vertical.knownValue() as? SizingRule.FIXED
    val heightDp = matchHints.findDesignSection(node)?.heightDp
        ?: fixed?.measure?.knownValue()?.valueDp?.knownValue()
        ?: return false
    if (!heightDp.isFinite() || heightDp <= 0f || heightDp > MAX_STATUS_BAR_HEIGHT_DP) return false
    val leaves = statusBarLeaves(node).toList()
    val text = leaves.filterIsInstance<TextNode>().singleOrNull() ?: return false
    return CLOCK_TEXT_REGEX.matches(text.text.trim()) &&
        leaves.size > 1 && leaves.all { it === text || (it is LeafNode && it.kind == LeafKind.ICON) }
}

/** Reads the visible leaves and keeps unsupported node types so they disqualify the bar. */
private fun statusBarLeaves(node: LayoutNode): Sequence<LayoutNode> =
    if (node is ContainerNode) node.children.asSequence().flatMap(::statusBarLeaves) else sequenceOf(node)

/**
 * Returns `true` when [rawName] matches a known OS system-chrome overlay name
 * (exact match or followed by whitespace, `/`, `-`, or `_`).
 */
internal fun isSystemUiOverlayName(rawName: String?): Boolean {
    if (rawName.isNullOrBlank()) return false
    val normalized = rawName.trim().lowercase(Locale.ROOT)
    return SYSTEM_UI_PREFIXES.any { prefix ->
        normalized == prefix ||
            (normalized.startsWith(prefix) && normalized[prefix.length] in charArrayOf(' ', '/', '-', '_'))
    }
}
