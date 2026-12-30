package alanna.core.ir

import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Original top and bottom positions used to decide whether two design sections have a visible order.
 */
data class DesignVerticalBounds(val top: Float, val bottom: Float)

/**
 * Original position of a design layer on the canvas, in dp. Used where a frame without Auto Layout
 * places its children by position instead of by padding and spacing.
 *
 * @property left Left edge of the layer's bounding box.
 * @property top Top edge of the layer's bounding box.
 * @property right Right edge of the layer's bounding box.
 * @property bottom Bottom edge of the layer's bounding box.
 */
data class DesignBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /**
     * Distance from the left to the right edge.
     */
    val width: Float
        get() = right - left

    /**
     * Distance from the top to the bottom edge.
     */
    val height: Float
        get() = bottom - top

    /** Returns `true` when these bounds hold [other]. Two layers with the same bounds hold neither. */
    fun contains(other: DesignBounds): Boolean =
        this != other && left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    companion object {
        /**
         * Returns the smallest bounds that hold all of [bounds], e.g. the area taken by an icon and the text beside it.
         *
         * @param bounds Bounds to enclose, at least one.
         * @return The enclosing bounds.
         */
        fun enclosing(bounds: List<DesignBounds>): DesignBounds = DesignBounds(
            left = bounds.minOf { it.left },
            top = bounds.minOf { it.top },
            right = bounds.maxOf { it.right },
            bottom = bounds.maxOf { it.bottom }
        )
    }
}

/**
 * Information about a design section, indexed by its existing layer ID.
 *
 * @property verticalBounds Original top and bottom bounds of the design layer.
 * @property isUndecoratedFrame True when the frame carries no visible background, border, radius, effect, or clipping.
 * @property shadowLayerIds Child layers confirmed to cast a shadow for this section's surface.
 * @property widthDp Original bounding-box width in dp when finite and non-negative.
 * @property heightDp Original bounding-box height in dp when finite and non-negative.
 * @property isVectorDrawing True for a visible vector layer without effects.
 * @property drawsNothing True when the frame draws nothing itself. Unlike [isUndecoratedFrame] it may have a corner
 * radius, e.g. a state layer that repeats the radius of the button around it.
 */
data class DesignSectionHints(
    val verticalBounds: DesignVerticalBounds?,
    val isUndecoratedFrame: Boolean,
    val shadowLayerIds: Set<String> = emptySet(),
    val widthDp: Float? = null,
    val heightDp: Float? = null,
    val isVectorDrawing: Boolean = false,
    val drawsNothing: Boolean = false
)

/**
 * Top and bottom navigation bars. A bar in the design is paired with the bar in the code before
 * their contents are compared, so a bar is not matched with a list row of the same shape.
 */
enum class NavigationRegion {
    TOP, BOTTOM;

    companion object {
        /**
         * Reads a bar from the end of a layer or composable name. Case, spaces and other separators are
         * ignored, e.g. `Top Navigation`, `AppTopBar` and `Toolbar` are [TOP], and `Tab Bar`,
         * `BottomAppBar` and `NavigationBar` are [BOTTOM]. A part of a bar, such as `TabBar-item`, is not read.
         *
         * @param label Layer or composable name, or `null`.
         * @return The region, or `null` when the name does not end with a bar name.
         */
        fun fromLabel(label: String?): NavigationRegion? {
            val name = label?.lowercase(Locale.ROOT)?.filter(Char::isLetterOrDigit) ?: return null
            return when {
                name.endsWith("topappbar") || name.endsWith("topbar") || name.endsWith("topnavigation") ||
                    name.endsWith("toolbar") -> TOP
                name.endsWith("bottomappbar") || name.endsWith("bottombar") ||
                    name.endsWith("tabbar") || name.endsWith("navigationbar") -> BOTTOM
                else -> null
            }
        }
    }
}

/**
 * Optional comparison information accompanying the design and Compose layout trees.
 *
 * @property designSections Section measurements and frame information by design layer ID.
 * @property compose Compose-side hints such as navigation regions.
 * @property designBounds Original bounding box of every visible design layer by layer ID.
 */
data class LayoutMatchHints(
    val designSections: Map<String, DesignSectionHints> = emptyMap(),
    val compose: ComposeMatchHints = ComposeMatchHints.EMPTY,
    val designBounds: Map<String, DesignBounds> = emptyMap()
) {
    /**
     * Finds a design section by its source ID, which survives normalization.
     */
    fun findDesignSection(node: LayoutNode): DesignSectionHints? = node.id?.let(designSections::get)

    /**
     * Finds the original bounding box of a design layer by its source ID.
     *
     * @param node Design layer, for example a text placed in a frame without Auto Layout.
     * @return The layer's bounds, or `null` when the layer has no ID or no readable bounds.
     */
    fun findDesignBounds(node: LayoutNode): DesignBounds? = node.id?.let(designBounds::get)
}

/**
 * Information collected during Compose extraction and passed separately from the layout tree.
 */
class ComposeMatchHintsBuilder {
    private val bottomBarNodes = Collections.newSetFromMap(IdentityHashMap<LayoutNode, Boolean>())
    private val navigationRegions = IdentityHashMap<LayoutNode, NavigationRegion>()
    private val textPrefixes = mutableMapOf<String, String>()
    private val textSuffixes = mutableMapOf<String, String>()

    /**
     * Marks a bottom bar and its alternatives, which can later replace the choice node.
     */
    fun markBottomBar(node: LayoutNode) {
        bottomBarNodes.add(node)
        if (node is ChoiceNode) {
            for (branch in node.branches) {
                branch.nodes.forEach(::markBottomBar)
            }
        }
    }

    /**
     * Moves a marked role when the same element is copied or an outer box is replaced.
     */
    fun replaceNode(original: LayoutNode, replacement: LayoutNode) {
        if (original === replacement) return
        navigationRegions.remove(original)?.let { markNavigationRegion(replacement, it) }
        if (bottomBarNodes.remove(original)) {
            markBottomBar(replacement)
        }
    }

    /**
     * Marks the node created by a top or bottom bar composable, e.g. `AppTopBar(...)`. When the node is a
     * [ChoiceNode], each node of each branch is marked too. A bottom region is also marked as a bottom bar.
     *
     * @param node Node created by the composable.
     * @param role Region read from the composable's name.
     */
    fun markNavigationRegion(node: LayoutNode, role: NavigationRegion) {
        navigationRegions[node] = role
        if (role == NavigationRegion.BOTTOM) markBottomBar(node)
        if (node is ChoiceNode) {
            for (branch in node.branches) branch.nodes.forEach { markNavigationRegion(it, role) }
        }
    }

    /**
     * Stores a template's literal prefix under the expression text preserved in the layout.
     */
    fun recordTextPrefix(expression: String, prefix: String) {
        if (prefix.isNotBlank()) textPrefixes[expression] = prefix
    }

    /** Stores the fixed ending of an interpolated text expression. */
    fun recordTextSuffix(expression: String, suffix: String) {
        if (suffix.isNotBlank()) textSuffixes[expression] = suffix
    }

    /**
     * Copies the collected information for a single diff run, preserving reference equality.
     */
    fun build(): ComposeMatchHints {
        val nodes = Collections.newSetFromMap(IdentityHashMap<LayoutNode, Boolean>())
        nodes.addAll(bottomBarNodes)
        return ComposeMatchHints(nodes, textPrefixes.toMap(), textSuffixes.toMap(), IdentityHashMap(navigationRegions))
    }
}

/**
 * Read-only Compose comparison information kept out of the serialized layout tree.
 */
class ComposeMatchHints internal constructor(
    private val bottomBarNodes: Set<LayoutNode>,
    private val textPrefixes: Map<String, String>,
    private val textSuffixes: Map<String, String>,
    private val navigationRegions: Map<LayoutNode, NavigationRegion> = emptyMap()
) {
    /**
     * Returns whether the exact node was emitted by a bottom-bar slot.
     */
    fun isBottomBar(node: LayoutNode): Boolean = bottomBarNodes.contains(node)

    /**
     * Returns the region marked for the exact node by [ComposeMatchHintsBuilder.markNavigationRegion].
     *
     * @param node Compose node to look up.
     * @return The marked region, or `null` when the node is not marked.
     */
    fun navigationRegion(node: LayoutNode): NavigationRegion? = navigationRegions[node]

    /**
     * Looks up a literal prefix for a text template without evaluating its expressions.
     */
    fun findTextPrefix(expression: String): String? = textPrefixes[expression]

    /** Looks up a template ending without evaluating the interpolated expression. */
    fun findTextSuffix(expression: String): String? = textSuffixes[expression]

    companion object {
        val EMPTY = ComposeMatchHints(emptySet(), emptyMap(), emptyMap())
    }
}
