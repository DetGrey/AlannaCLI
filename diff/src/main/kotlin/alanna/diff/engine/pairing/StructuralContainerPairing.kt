package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.knownValue
import alanna.diff.engine.scoring.isStructurallyCompatible
import alanna.diff.shared.ChildCountRange
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isSingleChildStackEquivalent
import alanna.diff.shared.soleContentOf

/**
 * Pairs containers that share no name or text with the design by how they are built, when the design
 * has no Auto Layout. For example, a tab bar of custom icons has no text to match on:
 *
 * ```kotlin
 * Box {
 *     Row { Tab(home); Tab(map); Tab(tickets); Tab(profile) }  // design layer "Icons", four icon frames
 *     Box { Image(circle); Image(ticket) }                     // design layer "Ticket button"
 * }
 * ```
 *
 * The `Row` can only be "Icons", because no other design layer holds four icons, so the two are
 * paired. When two layers fit the same container, or two containers fit the same layer, nothing is
 * paired, because the choice between them would be a guess.
 */
internal class StructuralContainerPairing {

    /**
     * A free Compose container and a free design container that may belong together, with the
     * wrappers on both sides already folded for this pair.
     *
     * @property composeIndex Index of the container among its Compose siblings.
     * @property figmaIndex Index of the layer among its design siblings.
     */
    data class Candidate(
        val composeIndex: Int,
        val figmaIndex: Int,
        val compose: ContainerNode,
        val figma: ContainerNode
    )

    /**
     * Returns the pairs in [candidates] that are built alike, where neither side is built like any
     * other container in [candidates].
     */
    fun pair(candidates: List<Candidate>): List<Candidate> {
        val fitting = candidates.filter { hasSameStructure(it.figma, it.compose) }
        val fitsPerCompose = fitting.groupingBy { it.composeIndex }.eachCount()
        val fitsPerFigma = fitting.groupingBy { it.figmaIndex }.eachCount()
        return fitting.filter { fitsPerCompose[it.composeIndex] == 1 && fitsPerFigma[it.figmaIndex] == 1 }
    }

    /**
     * Returns `true` when both containers have the same direction, the same number of visible
     * children and children of the same kinds. An unknown direction, as in a design frame without
     * Auto Layout, is not compared. The order of the children is not compared either, because such a
     * frame lists its children in drawing order.
     */
    private fun hasSameStructure(design: ContainerNode, compose: ContainerNode): Boolean {
        val composeChildren = filterVisualComposeNodes(compose.children)
        if (design.children.isEmpty() || composeChildren.isEmpty()) return false
        if (!hasCompatibleDirection(design, compose)) return false
        if (!ChildCountRange.of(composeChildren).contains(design.children.size.toLong())) return false
        // One design child is not enough to recognise a loop.
        if (composeChildren.any { it is RepeatNode } && design.children.size < MIN_LOOP_ITEMS) return false

        val everyDesignChildFits = design.children.all { layer -> composeChildren.any { isSameKind(layer, it) } }
        return everyDesignChildFits && everyRequiredChildHasOwnLayer(composeChildren, design.children)
    }

    private fun hasCompatibleDirection(design: ContainerNode, compose: ContainerNode): Boolean {
        val designDirection: LayoutDirection = design.direction.knownValue() ?: return true
        val composeDirection: LayoutDirection = compose.direction.knownValue() ?: return true
        return designDirection == composeDirection || isSingleChildStackEquivalent(design, compose)
    }

    /**
     * Returns `true` when each child that is always shown can take a design layer of its kind that no
     * other such child takes. Loops and branches are only covered by the child count.
     */
    private fun everyRequiredChildHasOwnLayer(children: List<LayoutNode>, layers: List<LayoutNode>): Boolean {
        val required = children.filterNot { it.isOptional || it is RepeatNode || it is ChoiceNode }
        val takenBy = arrayOfNulls<LayoutNode>(layers.size)

        // Gives [child] a layer. If its layer is taken, the child there moves to another layer if it can.
        fun place(child: LayoutNode, tried: BooleanArray): Boolean {
            for ((index, layer) in layers.withIndex()) {
                if (tried[index] || !isSameKind(layer, child)) continue
                tried[index] = true
                val holder = takenBy[index]
                if (holder == null || place(holder, tried)) {
                    takenBy[index] = child
                    return true
                }
            }
            return false
        }
        return required.all { place(it, BooleanArray(layers.size)) }
    }

    /**
     * Returns `true` when both nodes are a container, a text, or leaves of matching kinds. A chain of
     * one-child containers counts as what it holds, so a tab `Box { Image(...) }` matches a design
     * frame around an icon. For a loop or branch, one matching node inside it is enough. A container that only
     * holds a loop also matches a design container that holds the items of the loop, see [holdsLoopItems].
     */
    private fun isSameKind(design: LayoutNode, compose: LayoutNode): Boolean = when (compose) {
        is RepeatNode -> compose.nodes.any { isSameKind(design, it) }
        is ChoiceNode -> compose.branches.any { branch -> branch.nodes.any { isSameKind(design, it) } }
        else -> {
            when (val content = soleContentOf(compose)) {
                is RepeatNode if holdsLoopItems(design, content) -> {
                    true
                }
                is RepeatNode, is ChoiceNode -> {
                    isSameKind(design, content)
                }
                else -> {
                    isStructurallyCompatible(soleContentOf(design), content)
                }
            }
        }
    }

    /** Returns `true` when [design] has several children and each is of the same kind as an item of [loop]. */
    private fun holdsLoopItems(design: LayoutNode, loop: RepeatNode): Boolean =
        design is ContainerNode && design.children.size >= MIN_LOOP_ITEMS && design.children.all { isSameKind(it, loop) }

    private companion object {
        /** Fewest design children that can be read as the items of a loop. */
        private const val MIN_LOOP_ITEMS: Int = 2
    }
}
