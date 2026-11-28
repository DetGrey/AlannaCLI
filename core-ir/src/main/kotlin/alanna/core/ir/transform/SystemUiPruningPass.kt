package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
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
 * @return A new [LayoutNode] tree with matching top-level system-chrome nodes removed.
 */
fun LayoutNode.pruneSystemUiNodes(maxDepth: Int = DEFAULT_SYSTEM_UI_PRUNE_DEPTH): LayoutNode =
    pruneSystemUiAtDepth(depth = 0, maxDepth = maxDepth.coerceAtLeast(0))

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

private fun LayoutNode.pruneSystemUiAtDepth(depth: Int, maxDepth: Int): LayoutNode = when (this) {
    is ContainerNode -> {
        val nextDepth = depth + 1
        val prunedChildren = if (nextDepth <= maxDepth) {
            children.mapNotNull { child ->
                if (isSystemUiOverlayName(child.name)) null else child.pruneSystemUiAtDepth(nextDepth, maxDepth)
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
        node.pruneSystemUiAtDepth(depth, maxDepth)
    }
}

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
