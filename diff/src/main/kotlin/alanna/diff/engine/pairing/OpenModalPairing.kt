package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.diff.engine.folding.isModal
import alanna.diff.engine.folding.surfaceUnderScrim

/**
 * A dialog or sheet that the design draws open.
 *
 * @property scrim Design layer that darkens the screen.
 * @property surface The dialog or sheet inside [scrim].
 * @property compose The dialog or sheet in the code.
 */
internal data class OpenModal(val scrim: LayoutNode, val surface: ContainerNode, val compose: LayoutNode)

/**
 * Pairs the only dialog or sheet in the code with the only surface under a scrim in the design. The two belong
 * together even when they share no text, e.g. `if (isOpen) ModalBottomSheet { DateRangePicker(state) }`, where the
 * control draws all the texts. A menu or a tooltip does not darken the screen and is never paired here.
 *
 * @param figma Design siblings.
 * @param compose Compose siblings.
 * @return The pair, or `null` when either side has none or several.
 */
internal fun pairOpenModal(figma: List<LayoutNode>, compose: List<LayoutNode>): OpenModal? {
    val modal = compose.singleOrNull(::isModal) ?: return null
    val (scrim, surface) = figma.mapNotNull { layer -> surfaceUnderScrim(layer)?.let { layer to it } }.singleOrNull() ?: return null
    return OpenModal(scrim, surface, modal)
}
