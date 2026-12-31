package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.knownValue

private const val ARGB_HEX_LENGTH: Int = 8
private const val OPAQUE_ALPHA_BYTE: Int = 0xFF

/**
 * Returns the surface under a translucent scrim, e.g. the dialog card inside a dark half-transparent frame that
 * covers the screen.
 *
 * @param node Design layer that may be a scrim.
 * @return The only child of the scrim, marked as an overlay, or `null` when [node] is not a scrim.
 */
internal fun surfaceUnderScrim(node: LayoutNode): ContainerNode? {
    if (node !is ContainerNode || !node.isOverlay) return null
    val surface = node.children.singleOrNull() as? ContainerNode ?: return null
    val fill = node.style.background.knownValue() as? BackgroundStyle.Solid ?: return null
    val radius = node.style.cornerRadius.knownValue()
    if (!isTranslucentSolid(fill) || node.style.border.knownValue() != null || radius?.isZero == false) return null
    return surface.copy(isOverlay = true)
}

/** Returns `true` when [node] is a dialog or bottom sheet in the code. */
internal fun isModal(node: LayoutNode): Boolean = node is ContainerNode && node.isModal

/** Returns `true` when [fill] has an opacity strictly between 0 and 1. */
private fun isTranslucentSolid(fill: BackgroundStyle.Solid): Boolean {
    val overrideAlpha = fill.alphaOverride.knownValue()
    if (overrideAlpha != null && overrideAlpha > 0f && overrideAlpha < 1f) return true
    val hex = fill.color.hexValue.knownValue()?.removePrefix("#") ?: return false
    if (hex.length != ARGB_HEX_LENGTH) return false
    val alphaByte = hex.substring(0, 2).toIntOrNull(16) ?: return false
    return alphaByte in 1 until OPAQUE_ALPHA_BYTE
}
