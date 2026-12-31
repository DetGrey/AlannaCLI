package alanna.diff.engine.folding

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.hasEqualPadding
import alanna.diff.shared.reachesSingleIconLeaf

/** Largest padding on an edge that is read as optical space around an icon. */
private const val MAX_OPTICAL_ICON_PADDING_DP: Float = 6f

/**
 * Normalizes an undecorated `HUG` Figma icon frame with small optical padding (`<= 6dp`) into an
 * unpadded `FIXED` container using its outer `DesignSectionHints` bounds when paired with a Compose
 * `Box(FIXED) { Icon/Image }` wrapper, so the intended icon box size (for example `24x24dp`) is
 * compared directly without optical-padding false positives.
 *
 * @param figma Folded Figma container candidate.
 * @param compose Folded Compose container candidate.
 * @param matchHints Design section hints providing outer `widthDp`/`heightDp` and undecorated flags.
 * @return Normalized Figma [ContainerNode] when both sides form an icon-box pair, or [figma] unchanged.
 */
internal fun normalizeFigmaIconBoxContainer(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (figma.isOverlayOrScrollable || figma.children.size != 1) return figma
    if (figma.constraints.horizontal.knownValue() != SizingRule.HUG ||
        figma.constraints.vertical.knownValue() != SizingRule.HUG
    ) return figma
    if (!hasZeroOrOpticalIconPadding(figma.padding)) return figma
    val hint = matchHints.findDesignSection(figma) ?: return figma
    val widthDp = hint.widthDp ?: return figma
    val heightDp = hint.heightDp ?: return figma
    if (!hint.isUndecoratedFrame) return figma
    if (!reachesSingleIconLeaf(figma)) return figma

    if (compose.isOverlayOrScrollable) return figma
    if (compose.direction.knownValue() != LayoutDirection.STACK || !compose.style.isUnset) return figma
    if (!compose.padding.isAbsentOrZero()) return figma
    if (compose.constraints.horizontal.knownValue() !is SizingRule.FIXED ||
        compose.constraints.vertical.knownValue() !is SizingRule.FIXED
    ) return figma
    val composeChild = filterVisualComposeNodes(compose.children).singleOrNull() as? LeafNode ?: return figma
    if (composeChild.kind != LeafKind.ICON && composeChild.kind != LeafKind.IMAGE) return figma

    return figma.copy(
        padding = IrValue.Known(PaddingValues()),
        alignment = alignmentFromIconPadding(figma),
        constraints = figma.constraints.copy(
            horizontal = IrValue.Known(SizingRule.FIXED(widthDp)),
            vertical = IrValue.Known(SizingRule.FIXED(heightDp))
        )
    )
}

/**
 * Returns the alignment that places the icon where [figma]'s padding put it, once that padding is
 * folded into a fixed size. Equal padding on both sides of an axis centres the icon on that axis,
 * e.g. 2dp on every side of a 20dp icon in a 24dp frame. Any other axis keeps its alignment.
 *
 * @param figma Icon frame before its padding is removed.
 * @return [figma]'s alignment with `CENTER` on each axis that has equal padding on both sides.
 */
private fun alignmentFromIconPadding(figma: ContainerNode): Alignment {
    val padding = figma.padding.knownValue() ?: PaddingValues()
    // A frame with an unread direction is read like a stack.
    val primaryAxis = LayoutAxis.ofPrimaryAlignment(figma.direction.knownValue()) ?: LayoutAxis.VERTICAL
    val primaryCentred = hasEqualPadding(padding, primaryAxis)
    val counterCentred = hasEqualPadding(padding, primaryAxis.opposite)
    return Alignment(
        primary = if (primaryCentred) IrValue.Known(PrimaryAlignment.CENTER) else figma.alignment.primary,
        counter = if (counterCentred) IrValue.Known(CounterAlignment.CENTER) else figma.alignment.counter
    )
}

/** Smallest frame that is read as the box of an icon. */
private const val MIN_ICON_FRAME_DP: Float = 16f

/** Largest frame that is read as the box of an icon. A larger frame can be a touch target or a button. */
private const val MAX_ICON_FRAME_DP: Float = 32f

/**
 * Gives an unwrapped [leaf] the size of the frame around it on each axis where its own size is not known.
 * - A `GENERIC` leaf, e.g. the fill bar inside a progress bar track, takes the frame's sizing rule when it
 *   is known, and otherwise the frame's measured size.
 * - An `ICON` leaf takes only the measured size, so a 20dp vector in a 24dp frame with optical padding is
 *   compared with `Icon(Modifier.size(24.dp))`. A drawing in a square icon frame takes the frame's size even when
 *   its own size is known, see [isDrawingInIconFrame].
 *
 * @param leaf Leaf found inside [outerFrame].
 * @param outerFrame Outermost frame that was unwrapped.
 * @param matchHints Hints holding the measured size of the frame.
 * @param useFrameSizing `true` when the frame's own sizing rule is used before its measured size.
 * @return [leaf] with the adopted size, or the same instance when nothing changes.
 */
internal fun adoptOuterBoxSize(
    leaf: LeafNode,
    outerFrame: ContainerNode,
    matchHints: LayoutMatchHints,
    useFrameSizing: Boolean
): LeafNode {
    val hint = matchHints.findDesignSection(outerFrame)
    val takesFrameSize = isDrawingInIconFrame(leaf, outerFrame, matchHints)

    fun sizingOn(axis: LayoutAxis, measuredDp: Float?): IrValue<SizingRule> {
        val own = axis.sizingOf(leaf)
        if (own is IrValue.Known && !takesFrameSize) return own
        val frameSizing = axis.sizingOf(outerFrame)
        if ((useFrameSizing || takesFrameSize) && frameSizing is IrValue.Known) return frameSizing
        return measuredDp?.let { IrValue.Known(SizingRule.FIXED(it)) } ?: own
    }

    val constraints = leaf.constraints.copy(
        horizontal = sizingOn(LayoutAxis.HORIZONTAL, hint?.widthDp),
        vertical = sizingOn(LayoutAxis.VERTICAL, hint?.heightDp)
    )
    return if (constraints == leaf.constraints) leaf else leaf.copy(constraints = constraints)
}

/**
 * Returns `true` when [leaf] is a vector drawing inside a larger square frame of an ordinary icon size, e.g. a 10x5dp
 * arrow in a 24x24dp frame. The frame is then the size of the icon, as in `Icon(Modifier.size(24.dp))`.
 */
private fun isDrawingInIconFrame(leaf: LeafNode, frame: ContainerNode, matchHints: LayoutMatchHints): Boolean {
    if (leaf.kind != LeafKind.ICON || matchHints.findDesignSection(leaf)?.isVectorDrawing != true) return false
    val (width, height) = LayoutAxis.entries.map { it.sizingOf(frame).fixedDpOrNull() ?: return false }
    if (width != height || width !in MIN_ICON_FRAME_DP..MAX_ICON_FRAME_DP) return false
    return LayoutAxis.entries.all { axis -> (axis.sizingOf(leaf).fixedDpOrNull() ?: 0f) <= width }
}

/**
 * Returns `true` when [padding] is `Absent` or all four edges resolve to at most
 * [MAX_OPTICAL_ICON_PADDING_DP] (optical insets inside an icon frame).
 */
internal fun hasZeroOrOpticalIconPadding(padding: IrValue<PaddingValues>): Boolean {
    if (padding == IrValue.Absent) return true
    val known = (padding as? IrValue.Known)?.value ?: return false
    return PaddingEdge.entries.all { edge ->
        val dp = known.effectiveDp(edge).knownValue() ?: return false
        dp in 0f..MAX_OPTICAL_ICON_PADDING_DP
    }
}
