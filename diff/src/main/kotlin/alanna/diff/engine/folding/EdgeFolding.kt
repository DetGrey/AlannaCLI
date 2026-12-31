package alanna.diff.engine.folding

import alanna.core.ir.BorderStroke
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SpacerContribution
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.mayBeHidden
import alanna.diff.shared.paintsOwnEdge
import kotlin.math.abs

/** Gaps closer than this are treated as the same distance. */
private const val GAP_EQUALITY_EPSILON_DP: Float = 0.001f

/**
 * Folds single-child undecorated Compose `STACK` wrappers that only add main-axis padding around a
 * [TextNode] (for example `Text(Modifier.padding(top = 4.dp))` inside a `Column`) into the parent
 * container's [Spacing], exposing the bare [TextNode] for direct text-to-text pairing while still
 * validating the effective gap between siblings.
 *
 * Outer edge margins (such as `top` on the first child or `bottom` on the last child) are left
 * untouched so they are not silently dropped.
 *
 * The margin of an optional text, e.g. `if (error != null) Text(error, Modifier.padding(top = 4.dp))`, only
 * counts when [design] draws the text, see [drawsOptionalChildren].
 *
 * @param container Compose container whose texts are unwrapped.
 * @param design Design container paired with [container].
 * @return [container] with bare texts and the combined gaps, or [container] unchanged.
 */
internal fun foldComposeTextMainAxisMargins(container: ContainerNode, design: ContainerNode): ContainerNode {
    val axis = LayoutAxis.of(container.direction.knownValue()) ?: return container
    if (container.children.size < 2 || container.spacing is IrValue.Unknown) return container
    if (container.children.any { it is RepeatNode }) return container
    val spacers = container.spacing.knownValue() as? Spacing.WithSpacers
    val gaps = if (spacers == null) declaredGaps(container, container.children.size - 1) ?: return container else emptyList()
    val drawsOptional = drawsOptionalChildren(design, container)
    val margins = MutableList(container.children.size) { ChildMargin.NONE }
    var changed = false
    val newChildren = container.children.toMutableList()
    for ((index, child) in container.children.withIndex()) {
        val wrapper = child as? ContainerNode ?: continue
        if (wrapper.direction.knownValue() != LayoutDirection.STACK) continue
        if (wrapper.role != null && wrapper.role != ContainerRole.LAYOUT) continue
        if (wrapper.isOverlayOrScrollable || !wrapper.style.isUnset) continue
        if (wrapper.constraints != SizingConstraints()) continue
        val text = wrapper.children.singleOrNull() as? TextNode ?: continue
        val padding = wrapper.padding.knownValue() ?: continue
        // A side inset is no gap between siblings. Known or unreadable, it only keeps this text in its box.
        if (axis.opposite.edges.any { padding.effectiveDp(it).knownValue() != 0f }) continue
        val leadDp = padding.effectiveDp(axis.startEdge).knownValue() ?: continue
        val trailDp = padding.effectiveDp(axis.endEdge).knownValue() ?: continue
        if (leadDp == 0f && trailDp == 0f) continue
        if ((leadDp > 0f && index == 0) || (trailDp > 0f && index == container.children.lastIndex)) continue
        newChildren[index] = text.withOptionalityOf(wrapper)
        changed = true
        margins[index] = ChildMargin(leadDp, trailDp).whenDrawn(wrapper, drawsOptional)
    }
    if (!changed) return container
    val gapsChanged = margins.any { it != ChildMargin.NONE }
    val spacing = when {
        !gapsChanged -> container.spacing
        spacers != null -> IrValue.Known(addMarginsToSpacers(spacers, margins) ?: return container)
        else -> IrValue.Known(spacingFromGaps(addMargins(gaps, margins)))
    }
    return container.copy(children = newChildren, spacing = spacing)
}

/**
 * Adds the space around each child to the gaps made by spacers. For example, `Text(Modifier.padding(bottom = 4.dp))`
 * followed by `Spacer(Modifier.height(8.dp))` has 12dp below the text. Each gap keeps the location of its first
 * spacer, so a finding still points to it.
 *
 * @param spacing Gaps of the container.
 * @param margins Space around each child, one more than the gaps.
 * @return The combined gaps, or `null` when a distance is unknown.
 */
private fun addMarginsToSpacers(spacing: Spacing.WithSpacers, margins: List<ChildMargin>): Spacing.WithSpacers? {
    if (spacing.gaps.size != margins.size - 1) return null
    val declared = spacing.gaps.indices.map { spacing.gapDp(it).knownValue() ?: return null }
    val combined = addMargins(declared, margins).mapIndexed { index, gapDp ->
        listOf(SpacerContribution(gapDp ?: return null, spacing.gaps[index].firstOrNull()?.sourceLocation))
    }
    return Spacing.WithSpacers(IrValue.Known(Spacing.Uniform(0f)), combined)
}

/**
 * Space that a child adds before and after itself along its parent, e.g. 4dp before and 0dp after for
 * `Modifier.padding(top = 4.dp)` in a column. A `null` side is not known.
 */
internal data class ChildMargin(val leadDp: Float?, val trailDp: Float?) {

    /**
     * Returns the space that counts when [child] is optional: all of it when the design draws the child, none of it
     * when the design does not, and unknown when that cannot be told. A child that is always shown keeps its space.
     *
     * @param drawsOptional Result of [drawsOptionalChildren].
     */
    fun whenDrawn(child: LayoutNode, drawsOptional: Boolean?): ChildMargin = when {
        !child.isOptional || drawsOptional == true -> this
        drawsOptional == false -> NONE
        else -> ChildMargin(leadDp.takeIf { it == 0f }, trailDp.takeIf { it == 0f })
    }

    companion object {
        /** A child without space of its own. */
        val NONE: ChildMargin = ChildMargin(0f, 0f)
    }
}

/**
 * Reads the [count] distances between the children of [container]. They are `null` when it declares no spacing.
 *
 * @return The gaps, or `null` when the declared spacing has no fixed distances.
 */
internal fun declaredGaps(container: ContainerNode, count: Int): List<Float?>? {
    if (container.spacing is IrValue.Unknown) return null
    val spacing = container.spacing.knownValue() ?: return List(count) { null }
    return spacing.fixedGaps(count)
}

/**
 * Adds the space around each child to the gaps between them. A gap holds the space after the child before it and the
 * space before the child after it, and is `null` when one of them is unknown.
 *
 * @param gaps Distance between each pair of neighbours, see [declaredGaps].
 * @param margins Space around each child, one more than [gaps].
 */
internal fun addMargins(gaps: List<Float?>, margins: List<ChildMargin>): List<Float?> = gaps.mapIndexed { index, gap ->
    val trailDp = margins[index].trailDp
    val leadDp = margins[index + 1].leadDp
    when {
        trailDp == null || leadDp == null -> null
        trailDp == 0f && leadDp == 0f -> gap
        else -> (gap ?: 0f) + trailDp + leadDp
    }
}

/**
 * Tells from the number of children whether [design] draws the optional children of [compose]. For
 * `Column { Title(); if (hasError) Error(); if (hasHint) Hint() }`, a design with three children draws both,
 * a design with one child draws none, and with two children it is not known which one is drawn.
 *
 * @return `true` when all of them are drawn, `false` when none are, and `null` when it cannot be told.
 */
internal fun drawsOptionalChildren(design: ContainerNode, compose: ContainerNode): Boolean? {
    val children = filterVisualComposeNodes(compose.children)
    val requiredCount = children.count { !it.mayBeHidden }
    return when {
        design.children.size >= children.size -> true
        design.children.size <= requiredCount -> false
        else -> null
    }
}

/**
 * Reads the distance of each of the first [count] gaps, e.g. `[8, 8]` for `Arrangement.spacedBy(8.dp)` with
 * three children. A `null` gap has no fixed distance. This is the reverse of [spacingFromGaps].
 *
 * @param count Number of gaps, normally one less than the number of children.
 * @return The gaps, or `null` when the spacing is a token, holds spacers or has too few gaps.
 */
internal fun Spacing.fixedGaps(count: Int): List<Float?>? = when (this) {
    is Spacing.Uniform -> List(count) { valueDp }
    is Spacing.Variable -> if (valuesDp.size >= count) valuesDp.take(count) else null
    else -> null
}

/**
 * Returns one distance when every gap is known and equal, e.g. `[8, 8]` gives 8dp between all children, and
 * otherwise the distance of each gap. A `null` gap has no fixed distance.
 *
 * @param gaps Distance between each pair of neighbours, in child order.
 */
internal fun spacingFromGaps(gaps: List<Float?>): Spacing {
    val firstGap = gaps.firstOrNull() ?: return Spacing.Variable(gaps)
    val isUniform = gaps.all { it != null && abs(it - firstGap) < GAP_EQUALITY_EPSILON_DP }
    return if (isUniform) Spacing.Uniform(firstGap) else Spacing.Variable(gaps)
}

/**
 * Opens design frames that only add space beside a text, when the code has the text directly in the container.
 * The space is drawn the same as part of the container's padding and gaps. For example, a chip
 * `[icon, frame(8dp sides) > text]` with a -4dp gap and 8dp end padding becomes `[icon, text]` with a 4dp gap and
 * 16dp end padding.
 *
 * The children must line up one to one with the Compose children. A frame that paints, fills its parent, pads the
 * other axis or stands beside a Compose container is kept.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @param hints Design hints that tell which frames draw nothing.
 * @return [design] with the texts opened, or [design] unchanged.
 */
internal fun moveTextInsetsToParent(design: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    val axis = LayoutAxis.of(design.direction.knownValue()) ?: return design
    val opened = openTextInsets(design, compose, axis, hints) ?: return design
    val gaps = design.spacing.knownValue()?.fixedGaps(opened.size - 1) ?: return design
    val padding = design.padding.knownOrZero() ?: return design
    val startDp = padding.plainDp(axis.startEdge) ?: return design
    val endDp = padding.plainDp(axis.endEdge) ?: return design

    // A gap also holds the space after the child before it and the space before the child after it.
    val openedGaps = gaps.mapIndexed { index, gap -> gap?.let { it + opened[index].endDp + opened[index + 1].startDp } }
    return design.copy(
        padding = IrValue.Known(
            padding.withEdge(axis.startEdge, startDp + opened.first().startDp)
                .withEdge(axis.endEdge, endDp + opened.last().endDp)
        ),
        spacing = IrValue.Known(spacingFromGaps(openedGaps)),
        children = opened.map { it.content }
    )
}

/** A design child, with the space before and after it when it was opened from a frame. */
private class InsetContent(val content: LayoutNode, val startDp: Float = 0f, val endDp: Float = 0f)

/**
 * Opens the text frames among the children of [design], see [moveTextInsetsToParent].
 *
 * @return All children in order, or `null` when they do not line up with the Compose children or none is opened.
 */
private fun openTextInsets(
    design: ContainerNode,
    compose: ContainerNode,
    axis: LayoutAxis,
    hints: LayoutMatchHints
): List<InsetContent>? {
    if (!axis.isPrimaryIn(compose.direction) || design.children.size < 2) return null
    val composeChildren = filterVisualComposeNodes(compose.children)
    if (composeChildren.size != design.children.size) return null
    val texts = design.children.zip(composeChildren) { child, composeChild ->
        if (composeChild is TextNode) findTextInset(child, axis, hints) else null
    }
    if (texts.all { it == null }) return null
    return design.children.mapIndexed { index, child -> texts[index] ?: InsetContent(child) }
}

/** Reads the space on [axis] when [node] only adds space beside one text, see [moveTextInsetsToParent]. */
private fun findTextInset(node: LayoutNode, axis: LayoutAxis, hints: LayoutMatchHints): InsetContent? {
    if (node !is ContainerNode || !isInvisibleStaticContainer(node, hints)) return null
    val text = node.children.singleOrNull() as? TextNode ?: return null
    if (axis.sizingOf(node).knownValue() != SizingRule.HUG) return null
    val padding = node.padding.knownValue() ?: return null
    if (!padding.isZeroOn(axis.opposite)) return null
    val startDp = padding.plainDp(axis.startEdge) ?: return null
    val endDp = padding.plainDp(axis.endEdge) ?: return null
    return InsetContent(text, startDp, endDp).takeIf { startDp > 0f || endDp > 0f }
}

/**
 * Moves the outer inset of a design container's first or last child onto the container when the
 * Compose container holds the same inset itself. The space is drawn the same either way, because
 * the child paints nothing in it. For example, a design row whose last child has `paddingRight = 16`
 * draws its content where `Row(Modifier.padding(end = 16.dp)) { ...; Row { ... } }` draws it.
 *
 * Only the main-axis edges are moved: start and end in a row, top and bottom in a column.
 * A child with a background or border keeps its inset, because its painted area would change.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @param roundingDp Allowed difference between the two insets, normally `ValidationContext.DESIGN_ROUNDING_DP`.
 * @return [design] with the moved insets, or [design] unchanged.
 */
internal fun moveEdgeChildInsetToParent(design: ContainerNode, compose: ContainerNode, roundingDp: Float): ContainerNode {
    val axis = LayoutAxis.of(design.direction.knownValue()) ?: return design
    if (!axis.isPrimaryIn(compose.direction) || design.children.isEmpty()) return design
    val composeChildren = filterVisualComposeNodes(compose.children)
    if (composeChildren.isEmpty()) return design
    var result = design
    result = moveInset(result, 0, axis.startEdge, compose, composeChildren.first(), roundingDp)
    result = moveInset(result, result.children.lastIndex, axis.endEdge, compose, composeChildren.last(), roundingDp)
    return result
}

/**
 * Moves the inset on [edge] of the design child at [index] onto [design] when [compose] holds that
 * inset and its own edge child [composeChild] has none. See [moveEdgeChildInsetToParent].
 */
private fun moveInset(
    design: ContainerNode,
    index: Int,
    edge: PaddingEdge,
    compose: ContainerNode,
    composeChild: LayoutNode,
    roundingDp: Float
): ContainerNode {
    val child = design.children[index] as? ContainerNode ?: return design
    if (child.style.paintsOwnEdge) return design
    val childPadding = child.padding.knownValue() ?: return design
    val inset = childPadding.plainDp(edge) ?: return design
    if (inset <= 0f) return design
    val parentPadding = design.padding.knownOrZero() ?: return design
    if (parentPadding.plainDp(edge) != 0f) return design
    val composeInset = compose.padding.knownValue()?.effectiveDp(edge)?.knownValue() ?: return design
    if (abs(composeInset - inset) > roundingDp) return design
    // The Compose edge child must not hold the inset as well, e.g. `Row(Modifier.padding(end = 16.dp))`.
    val composeChildInset = when (composeChild) {
        is ContainerNode -> composeChild.padding.knownOrZero()?.effectiveDp(edge)?.knownValue() ?: return design
        else -> 0f
    }
    if (composeChildInset != 0f) return design
    val movedChild = child.copy(padding = IrValue.Known(childPadding.withEdge(edge, 0f)))
    return design.copy(
        padding = IrValue.Known(parentPadding.withEdge(edge, inset)),
        children = design.children.toMutableList().also { it[index] = movedChild }
    )
}

/**
 * Moves a divider at the edge of a Compose column onto the column as its border when the paired
 * design container draws the separator as its own stroke. For example, a design cell `Content` with
 * a 0.5dp bottom stroke and one child, paired with
 * `Column { Row { ... }; HorizontalDivider(thickness = 0.5.dp) }`, is compared as
 * `Column(border = 0.5dp) { Row { ... } }`, so the row pairs with the cell's child.
 *
 * The divider is kept as a child when the design has no border, when its stroke is not on the
 * divider's edge alone, or when the child counts would still differ, so a divider that the design
 * does not draw is still reported.
 *
 * @param compose Compose node paired with [figma].
 * @param figma Design node paired with [compose].
 * @return The column without the divider and with the divider as border, or [compose] unchanged.
 */
internal fun foldEdgeDividerIntoBorder(compose: LayoutNode, figma: LayoutNode): LayoutNode {
    if (compose !is ContainerNode || figma !is ContainerNode) return compose
    if (compose.direction.knownValue() != LayoutDirection.VERTICAL) return compose
    // The design must draw the line itself, e.g. a stroke on the cell frame.
    if (figma.style.border !is IrValue.Known || compose.style.border != IrValue.Absent) return compose
    // A gap between the content and the divider would move the line away from the edge.
    if (compose.spacing != IrValue.Absent && compose.spacing != IrValue.Known(Spacing.Uniform(0f))) return compose
    val visual = filterVisualComposeNodes(compose.children)
    if (visual.size < 2 || visual.size - 1 != figma.children.size) return compose
    // The divider must be the first or the last visible child, e.g. `Column { Row(); HorizontalDivider() }`.
    val divider = listOf(visual.first(), visual.last())
        .firstOrNull { it is LeafNode && it.kind == LeafKind.DIVIDER } as? LeafNode ?: return compose
    // The design stroke must be on that edge only, e.g. a line under the cell for a divider at the end.
    // A full outline draws four lines, so the divider stays a child and the difference is reported.
    val edge = if (divider === visual.last()) PaddingEdge.BOTTOM else PaddingEdge.TOP
    val designBorder = (figma.style.border as IrValue.Known).value
    if (designBorder.edges != setOf(edge)) return compose
    val thickness = divider.constraints.vertical.fixedDpOrNull()
    val border = BorderStroke(
        widthDp = thickness?.let { IrValue.Known(it) } ?: IrValue.Unknown("Divider thickness could not be read"),
        color = IrValue.Unknown("Divider colour is not read"),
        edges = setOf(edge)
    )
    return compose.copy(
        children = compose.children.filterNot { it === divider },
        style = compose.style.copy(border = IrValue.Known(border))
    )
}
