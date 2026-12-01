package alanna.core.ir

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Original top and bottom positions used to decide whether two design sections have a visible order.
 */
data class DesignVerticalBounds(val top: Float, val bottom: Float)

/**
 * Information about a design section, indexed by its existing layer ID.
 *
 * @property verticalBounds Original top and bottom bounds of the design layer.
 * @property isUndecoratedFrame True when the frame carries no visible background, border, radius, effect, or clipping.
 * @property shadowLayerIds Child layers confirmed to cast a shadow for this section's surface.
 * @property widthDp Original bounding-box width in dp when finite and non-negative.
 * @property heightDp Original bounding-box height in dp when finite and non-negative.
 */
data class DesignSectionHints(
    val verticalBounds: DesignVerticalBounds?,
    val isUndecoratedFrame: Boolean,
    val shadowLayerIds: Set<String> = emptySet(),
    val widthDp: Float? = null,
    val heightDp: Float? = null,
    val isVectorDrawing: Boolean = false
)

/**
 * Optional comparison information accompanying the design and Compose layout trees.
 */
data class LayoutMatchHints(
    val designSections: Map<String, DesignSectionHints> = emptyMap(),
    val compose: ComposeMatchHints = ComposeMatchHints.EMPTY
) {
    /**
     * Finds a design section by its source ID, which survives normalization.
     */
    fun findDesignSection(node: LayoutNode): DesignSectionHints? = node.id?.let(designSections::get)
}

/**
 * Information collected during Compose extraction and passed separately from the layout tree.
 */
class ComposeMatchHintsBuilder {
    private val bottomBarNodes = Collections.newSetFromMap(IdentityHashMap<LayoutNode, Boolean>())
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
        if (original !== replacement && bottomBarNodes.remove(original)) {
            markBottomBar(replacement)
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
        return ComposeMatchHints(nodes, textPrefixes.toMap(), textSuffixes.toMap())
    }
}

/**
 * Read-only Compose comparison information kept out of the serialized layout tree.
 */
class ComposeMatchHints internal constructor(
    private val bottomBarNodes: Set<LayoutNode>,
    private val textPrefixes: Map<String, String>,
    private val textSuffixes: Map<String, String>
) {
    /**
     * Returns whether the exact node was emitted by a bottom-bar slot.
     */
    fun isBottomBar(node: LayoutNode): Boolean = bottomBarNodes.contains(node)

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
