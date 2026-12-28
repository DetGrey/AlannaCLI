package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.pairing.contentAboveBackdrop
import alanna.diff.engine.pairing.filterVisualComposeNodes

/**
 * Handles a container whose background is a shape in the design and a picture in the code. For
 * example, a round button is an ellipse behind an icon in the design, and
 * `Box { Image(circle, null, Modifier.fillMaxSize()); Image(ticket, null) }` in the code.
 *
 * The design shape is left out before the children are paired, because most code paints it with
 * `Modifier.background(...)`, see [stripDesignShadowLayers]. The picture is the same layer, so it
 * is left out as well. Otherwise the code has one child more than the design.
 */
internal object DrawnBackdrop {

    private const val NOT_COMPARED_REASON = "The code draws the surface with a picture"

    /**
     * Returns [compose] without its background picture when [design] has a surface shape.
     *
     * @param design Design container, whose hints tell whether it had a surface shape.
     * @param compose Compose container.
     * @param hints Design section hints.
     * @return [compose] without the picture, or [compose] itself when there is nothing to leave out.
     */
    fun withoutPicture(design: LayoutNode, compose: ContainerNode, hints: LayoutMatchHints): ContainerNode {
        if (hints.findDesignSection(design)?.shadowLayerIds.isNullOrEmpty()) return compose
        if (contentAboveBackdrop(compose) == null) return compose
        val picture = filterVisualComposeNodes(compose.children).first()
        if ((picture as? LeafNode)?.kind != LeafKind.IMAGE) return compose
        return compose.copy(children = compose.children.filterNot { it === picture })
    }

    /**
     * Removes the paint of the surface shape from [design] where [compose] has none of its own, and
     * records it as not compared, because the colours inside a picture are not read. A value that
     * the code sets, e.g. `Modifier.clip(CircleShape)`, is still compared.
     *
     * @param design Design container that carries the background, corners and border of its surface shape.
     * @param compose Compose container that draws its surface with a picture.
     * @param context Record of values not compared.
     * @return [design] without the paint that the picture draws.
     */
    fun withoutSurfacePaint(design: ContainerNode, compose: ContainerNode, context: ValidationContext): ContainerNode {
        val style = design.style
        val remaining = style.copy(
            background = keepIfSetInCode(style.background, compose.style.background),
            cornerRadius = keepIfSetInCode(style.cornerRadius, compose.style.cornerRadius),
            border = keepIfSetInCode(style.border, compose.style.border)
        )
        if (remaining == style) return design
        context.noteNotCompared("background", NOT_COMPARED_REASON, design, compose)
        return design.copy(style = remaining)
    }

    private fun <T : Any> keepIfSetInCode(design: IrValue<T>, code: IrValue<T>): IrValue<T> =
        if (code == IrValue.Absent) IrValue.Absent else design
}
