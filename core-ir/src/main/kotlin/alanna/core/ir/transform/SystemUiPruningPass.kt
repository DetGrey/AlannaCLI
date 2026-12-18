package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import java.util.Locale
import kotlin.math.abs

/**
 * Immutable Parr Pattern 15 Tree Rewriter that prunes OS system-chrome overlays
 * (e.g. `Status Bar`, `StatusBar / iPhone 13`, `Home Indicator`) from the top levels
 * of a layout tree (NFR-07).
 *
 * An unnamed Android gesture bar at the bottom of the screen is also removed: a short band that
 * only holds the small rounded handle, e.g. a 24 dp `Navigation bar` frame with a 108x4 dp handle.
 * It is recognized by its shape, because `Navigation bar` is also a common name for an app's own
 * bottom navigation.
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
    val pruned = pruneSystemUiAtDepth(0, maxDepth.coerceAtLeast(0), matchHints, screenTop)
    return if (maxDepth >= 1 && pruned is ContainerNode) pruned.withoutGestureBar(matchHints) else pruned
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
                    depth == 1 && index == 0 && isSeparatedStatusBand(child, matchHints) -> null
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

/**
 * Removes overlay nodes named like system UI, e.g. a status bar, within [maxDepth] levels
 * and prunes the remaining nodes further down.
 */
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
/** Tallest Android gesture bar, the band around the handle; three-button navigation is not covered. */
private const val MAX_GESTURE_BAR_HEIGHT_DP: Float = 24f
/** Tallest handle inside a gesture bar; Android draws it 4 dp high. */
private const val MAX_GESTURE_HANDLE_HEIGHT_DP: Float = 8f

/**
 * Removes the screen's last flow child when it is an Android gesture bar.
 *
 * With design bounds, the band must end at the bottom of the screen. Without them, it must be the
 * last child that is not an overlay. A bar that holds text or icons, such as an app's bottom
 * navigation, is never removed.
 *
 * @param hints Original design bounds, looked up by layer ID.
 * @return This screen without the gesture bar, or unchanged.
 */
private fun ContainerNode.withoutGestureBar(hints: LayoutMatchHints): ContainerNode {
    val index = children.indexOfLast { !it.isOverlay }
    if (index < 0) return this
    val candidate = children[index]
    if (!isGestureBar(candidate, hints)) return this
    val screenBottom = hints.findDesignSection(this)?.verticalBounds?.bottom
    val barBottom = hints.findDesignSection(candidate)?.verticalBounds?.bottom
    if (screenBottom != null && barBottom != null && abs(screenBottom - barBottom) > 1f) return this
    return copy(children = children.filterIndexed { i, _ -> i != index })
}

/**
 * Checks for a short band whose only content is one small shape, e.g. the 108x4 dp rounded handle
 * of Android's gesture navigation inside a 24 dp frame.
 */
private fun isGestureBar(node: LayoutNode, hints: LayoutMatchHints): Boolean {
    if (node !is ContainerNode || node.isOverlay) return false
    val heightDp = heightOf(node, hints) ?: return false
    if (heightDp <= 0f || heightDp > MAX_GESTURE_BAR_HEIGHT_DP) return false
    val handle = node.children.singleOrNull() as? LeafNode ?: return false
    if (handle.kind != LeafKind.GENERIC) return false
    val handleHeight = heightOf(handle, hints) ?: return false
    return handleHeight > 0f && handleHeight <= MAX_GESTURE_HANDLE_HEIGHT_DP
}

/** Reads a height from the original design bounds or from a fixed vertical size. */
private fun heightOf(node: LayoutNode, hints: LayoutMatchHints): Float? =
    hints.findDesignSection(node)?.heightDp
        ?: (node.constraints.vertical.knownValue() as? SizingRule.FIXED)?.measure?.knownValue()?.valueDp?.knownValue()
/** Largest height of a status band that sits above a top bar's own row, e.g. a 54 dp inset area. */
private const val MAX_INSET_BAND_HEIGHT_DP: Float = 64f

/**
 * Recognizes the status band at the top of a top bar layer, e.g. a `Top Navigation` layer with a
 * 48 dp band holding `Status Bar` above a row with the back button and the title.
 * The band qualifies when this wrapper is a top navigation region with exactly two children,
 * the second child is a horizontal row, the band starts at the wrapper's top, ends before the row
 * and is at most [MAX_INSET_BAND_HEIGHT_DP] high, holds a system layer such as `Status Bar`, and
 * all its other layers are decoration (see [BandBackdrop]).
 *
 * @param child First child of this wrapper, the candidate band.
 * @param hints Original design bounds, looked up by layer ID.
 * @return `true` when [child] can be removed as system UI.
 */
private fun ContainerNode.isSeparatedStatusBand(child: LayoutNode, hints: LayoutMatchHints): Boolean {
    if (NavigationRegion.fromLabel(name) != NavigationRegion.TOP || children.size != 2 || child !is ContainerNode) return false
    val content = children[1] as? ContainerNode ?: return false
    if (content.direction.knownValue() != LayoutDirection.HORIZONTAL) return false
    val wrapper = hints.findDesignSection(this)?.verticalBounds ?: return false
    val band = hints.findDesignSection(child)?.verticalBounds ?: return false
    val row = hints.findDesignSection(content)?.verticalBounds ?: return false
    if (abs(band.top - wrapper.top) > 1f || band.bottom > row.top + 1f ||
        band.bottom - band.top !in 1f..MAX_INSET_BAND_HEIGHT_DP
    ) return false
    val backdrop = BandBackdrop(hints, band.top, hints.findDesignSection(this)?.widthDp)
    return child.children.any { isSystemUiOverlayName(it.name) } &&
        child.children.filterNot { isSystemUiOverlayName(it.name) }.all(backdrop::isDecorative)
}

/** Minimum share of the navigation shell's width that a vector backdrop must cover. */
private const val MIN_BACKDROP_WIDTH_SHARE: Float = 0.95f

/**
 * Decides which layers of a status band are decoration rather than application content.
 *
 * @property hints Original design bounds, looked up by layer ID.
 * @property bandTop Top edge of the status band in design coordinates.
 * @property shellWidthDp Width of the navigation shell, or `null` when it is unknown.
 */
private class BandBackdrop(
    private val hints: LayoutMatchHints,
    private val bandTop: Float,
    private val shellWidthDp: Float?
) {
    /**
     * Returns `true` when [node] only contains decorative shapes.
     * Plain shapes always qualify. A vector shape, such as a boolean operation that Figma
     * conversion labels as an icon, qualifies only as a full-width backdrop starting at the
     * band's top. Smaller icons and all text stay in scope.
     *
     * @param node Band child to inspect.
     * @return `true` when [node] can be removed with the status band.
     */
    fun isDecorative(node: LayoutNode): Boolean = when (node) {
        is ContainerNode -> node.children.all(::isDecorative)
        is LeafNode -> node.kind == LeafKind.GENERIC || (node.kind == LeafKind.ICON && spansBand(node))
        else -> false
    }

    /**
     * Checks the original bounds, e.g. a 375 dp wide shape at the top of a 375 dp wide shell.
     *
     * @param node Vector shape inside the band.
     * @return `true` when [node] starts at the band's top and covers nearly the full shell width.
     */
    private fun spansBand(node: LeafNode): Boolean {
        val shellWidth = shellWidthDp ?: return false
        val section = hints.findDesignSection(node) ?: return false
        val top = section.verticalBounds?.top ?: return false
        val width = section.widthDp ?: return false
        return abs(top - bandTop) <= 1f && width >= shellWidth * MIN_BACKDROP_WIDTH_SHARE
    }
}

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
 * Spaces inside the name are ignored, so `HomeIndicator` matches `Home Indicator`.
 */
internal fun isSystemUiOverlayName(rawName: String?): Boolean {
    if (rawName.isNullOrBlank()) return false
    val normalized = rawName.trim().lowercase(Locale.ROOT)
    return SYSTEM_UI_PREFIXES.any { prefix ->
        isOverlayPrefix(normalized, prefix) || isOverlayPrefix(normalized, prefix.replace(" ", ""))
    }
}

/** Checks for `prefix` alone or followed by a separator, e.g. `statusbar / iphone 13`. */
private fun isOverlayPrefix(normalized: String, prefix: String): Boolean =
    normalized == prefix ||
        (normalized.startsWith(prefix) && normalized[prefix.length] in charArrayOf(' ', '/', '-', '_'))
