package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.diff.engine.folding.foldSingleChildComposeContainer
import alanna.diff.engine.scoring.SiblingMatchEvidence
import alanna.diff.engine.scoring.compareSiblings

/**
 * Pairs the children of a vertical Compose container with design layers by their place in the design,
 * when the design has no Auto Layout and the children carry no name or text to match on.
 *
 * A `Column`, `LazyColumn` or vertical lazy grid draws its children from top to bottom in source
 * order. The design layers are therefore sorted by their top edge, and the children are paired with
 * them in that order. For example:
 *
 * ```kotlin
 * LazyVerticalStaggeredGrid {
 *     item { Promotion() }          // "30% Off" matches the design layer "Top Card"
 *     item { CategoryRow() }        // no name or text in common with "Categories"
 *     items(products) { Card(it) }  // product names come from data
 * }
 * ```
 *
 * Here `Promotion()` is paired with "Top Card" on its text. It is the anchor: the row takes the next
 * layer below it, "Categories", and the product loop the one after, "Items".
 *
 * Only layers with known bounds take part. A layer whose bounds contain another layer, such as a
 * background behind the whole screen, is drawn behind and skipped, and so are navigation bars,
 * which are matched by their role. A child must have the same kind as its layer, and an optional
 * child, such as `if (products.isEmpty()) EmptyText()`, may stay without a layer.
 */
internal class PositionalColumnPairing {

    /**
     * Pairs the children in [run] that have no partner yet with free design layers.
     *
     * @param run Children of one vertical container in source order.
     * @param figma Design siblings.
     * @param anchors Index in [run] to index in [figma] for children already paired on evidence.
     * @param isFree Whether a design sibling is still free.
     * @param hints Hints holding the design bounds.
     * @param textsAndLeavesOnly Whether only texts and leaves are paired. The walk away from an anchor
     *   then stops at the first container or loop without a partner, because it may cover several
     *   design layers, so the place of the children after it is not known.
     * @return Index in [run] to index in [figma] for the new pairs. Empty when there is no anchor, or
     *   when the anchors are not in the same order as their layers.
     */
    fun pair(
        run: List<LayoutNode>,
        figma: List<LayoutNode>,
        anchors: Map<Int, Int>,
        isFree: (Int) -> Boolean,
        hints: LayoutMatchHints,
        textsAndLeavesOnly: Boolean = false
    ): Map<Int, Int> {
        if (anchors.isEmpty()) return emptyMap()
        val order = layersTopToBottom(figma, anchors.values.toSet(), isFree, hints)
        // Each anchor as (index in run, place in the design order).
        val slots = anchors.entries.sortedBy { it.key }.map { (runIndex, figmaIndex) ->
            val slot = order.indexOf(figmaIndex)
            if (slot < 0) return emptyMap()
            runIndex to slot
        }
        // The anchors must lie in the same order in the code and in the design.
        if (slots.zipWithNext().any { (above, below) -> above.second >= below.second }) return emptyMap()

        val siblings = Siblings(run, figma, hints, textsAndLeavesOnly)
        val result = LinkedHashMap<Int, Int>()
        val pairInRange = { children: IntProgression, places: IntProgression ->
            result += assign(children, places.map(order::get), siblings)
        }
        // Children above the first anchor take the layers just above its layer, nearest first.
        val (firstRun, firstSlot) = slots.first()
        pairInRange(firstRun - 1 downTo 0, firstSlot - 1 downTo 0)
        for ((above, below) in slots.zipWithNext()) {
            pairInRange(above.first + 1 until below.first, above.second + 1 until below.second)
        }
        val (lastRun, lastSlot) = slots.last()
        pairInRange(lastRun + 1 until run.size, lastSlot + 1 until order.size)
        return result
    }

    /**
     * The two lists compared in one call of [pair], with the settings that apply to all of their children.
     */
    private class Siblings(
        val run: List<LayoutNode>,
        val figma: List<LayoutNode>,
        val hints: LayoutMatchHints,
        val textsAndLeavesOnly: Boolean
    )

    /**
     * Walks [children] and [layers] together and pairs each required child with the next layer of
     * the same kind. A child whose kind matches no remaining layer stays unpaired, and the
     * children after it still look from the same layer.
     *
     * @param children Indices in the run, in the order they are walked.
     * @param layers Indices in the design siblings, in the same walking order.
     * @return Index in the run to index in the design siblings for the new pairs.
     */
    private fun assign(
        children: IntProgression,
        layers: List<Int>,
        siblings: Siblings
    ): Map<Int, Int> {
        val textsAndLeavesOnly = siblings.textsAndLeavesOnly
        val result = LinkedHashMap<Int, Int>()
        var next = 0
        for (child in children) {
            val node = siblings.run[child]
            if (node.isOptional) continue
            val found = (next until layers.size).firstOrNull { index ->
                val design = siblings.figma[layers[index]]
                // `Box(Modifier.padding(horizontal = 30.dp)) { Text(...) }` stands at the place of a design text.
                val effective = foldSingleChildComposeContainer(node, design, siblings.hints)
                val mayPair = !textsAndLeavesOnly || effective is TextNode || effective is LeafNode
                mayPair && fitsLayer(design, effective)
            }
            if (found == null) {
                if (textsAndLeavesOnly && node !is TextNode && node !is LeafNode) break
                continue
            }
            result[child] = layers[found]
            next = found + 1
        }
        return result
    }

    /**
     * Returns the free design siblings, plus the anchors' layers, with known bounds from top to
     * bottom. Background layers and navigation bars are left out.
     */
    private fun layersTopToBottom(
        figma: List<LayoutNode>,
        anchorLayers: Set<Int>,
        isFree: (Int) -> Boolean,
        hints: LayoutMatchHints
    ): List<Int> {
        val placed = figma.indices
            .filter { it in anchorLayers || (isFree(it) && NavigationRegion.fromLabel(figma[it].name) == null) }
            .mapNotNull { index -> hints.findDesignBounds(figma[index])?.let { index to it } }
        // A layer around another layer, such as a full-screen background, lies behind them.
        val behindOthers = placed.filter { (index, bounds) ->
            placed.any { (other, inner) -> other != index && bounds.contains(inner) }
        }.map { it.first }.toSet()
        return placed
            .filter { (index, _) -> index in anchorLayers || index !in behindOthers }
            .sortedWith(compareBy<Pair<Int, DesignBounds>> { it.second.top }.thenBy { it.second.left })
            .map { it.first }
    }

    /**
     * Returns `true` when [compose] can stand at the place of [design]: a loop or container against a
     * frame, a text against a text with no other known text, or a leaf against a leaf of the same kind.
     * Container names are not checked, because pairing by place is for children whose names differ
     * from the design, e.g. `Row` against "Categories".
     */
    private fun fitsLayer(design: LayoutNode, compose: LayoutNode): Boolean = when (compose) {
        is RepeatNode -> design is ContainerNode && design.children.isNotEmpty()
        is ContainerNode -> compareSiblings(design, compose) != SiblingMatchEvidence.INCOMPATIBLE_TYPES
        is TextNode -> compareSiblings(design, compose).isCompatibleWithoutConflict
        is LeafNode -> design is LeafNode && design.kind == compose.kind
        else -> false
    }
}
