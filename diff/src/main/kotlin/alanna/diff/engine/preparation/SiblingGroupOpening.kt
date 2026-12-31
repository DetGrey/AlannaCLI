package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.pairing.StructuralContainerPairing

/**
 * Finds the design groups whose content the code has as siblings, when all layers then fit the code in order. For
 * example, `Heading(); Chips()` written directly in a column against `Section > [Heading, Chips]`. With several such
 * sections the texts alone do not tell where each group belongs, but the order does.
 *
 * @param figma Design container with Auto Layout.
 * @param compose Compose children. A loop or a condition has no fixed number of children, so nothing is opened then.
 * @return The groups to open, or an empty list when a layer has no place or a Compose child is left over.
 */
internal fun findGroupsWrittenAsSiblings(figma: ContainerNode, compose: List<LayoutNode>): List<ContainerNode> {
    if (compose.size <= figma.children.size || compose.any { it is RepeatNode || it is ChoiceNode }) return emptyList()
    val structure = StructuralContainerPairing()
    val groups = mutableListOf<ContainerNode>()
    var next = 0
    for (layer in figma.children) {
        val node = compose.getOrNull(next) ?: return emptyList()
        if (structure.isSameKind(layer, node)) {
            next++
            continue
        }
        val group = (layer as? ContainerNode)?.takeIf { it.children.size >= 2 } ?: return emptyList()
        val siblings = compose.drop(next).take(group.children.size)
        if (siblings.size < group.children.size) return emptyList()
        // Two containers may be built differently, which is reported when the pair is compared.
        val fits = group.children.zip(siblings).all { (part, sibling) ->
            structure.isSameKind(part, sibling) || (part is ContainerNode && sibling is ContainerNode)
        }
        if (!fits) return emptyList()
        groups += group
        next += siblings.size
    }
    return if (next == compose.size) groups else emptyList()
}
