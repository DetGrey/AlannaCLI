package alanna.diff.engine.preparation

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LeafNode
import alanna.diff.shared.filterVisualComposeNodes

/**
 * Leaves out the padding, spacing and alignment of a design dialog or sheet when a control such as a date picker is
 * the only content that the code always shows in it. The control draws its own insets, which the code does not name,
 * so the design's values have nothing to be compared with. For example,
 * `ModalBottomSheet { DateRangePicker(state) }` against a design sheet with 12dp padding.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container.
 * @return [design] with unknown insets, or [design] unchanged.
 */
internal fun withoutControlInsets(design: ContainerNode, compose: ContainerNode): ContainerNode {
    if (!compose.isModal) return design
    val content = filterVisualComposeNodes(compose.children).filterNot { it.isOptional }.singleOrNull()
    if ((content as? LeafNode)?.isCompositeControl != true) return design
    val unknown = IrValue.Unknown("The control draws its own insets")
    return design.copy(padding = unknown, spacing = unknown, alignment = Alignment(primary = unknown, counter = unknown))
}
