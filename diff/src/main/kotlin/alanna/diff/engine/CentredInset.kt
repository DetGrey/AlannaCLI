package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.rules.resolveDp
import kotlin.math.abs

/**
 * Compares design padding with Compose code that centres its content instead. For example, a design
 * frame with 10dp padding around a 24dp icon is 44dp tall, and so is
 * `Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) { Image(...) }`. Both put the
 * icon in the middle of 44dp, although the code has no padding.
 *
 * Each axis is checked on its own:
 * - **Same outer size:** the padding is met, so it is removed from the design before the rules run.
 * - **Outer size not known in the code**, e.g. `Modifier.weight(1f)`: the padding is removed and
 *   recorded as not compared.
 * - **Another outer size**, or a size that follows the content: the padding is kept, so the
 *   difference is reported.
 */
internal object CentredInset {

    private const val NOT_COMPARED_REASON =
        "The code centres the content, and its outer size is not known, so the space around it cannot be measured"

    /** How the outer size of the Compose container on one axis relates to the design frame. */
    private enum class OuterSize { SAME, NOT_KNOWN, DIFFERENT }

    /** One axis with its two edges: start and end, or top and bottom. */
    private enum class Axis(
        val firstEdge: PaddingEdge,
        val lastEdge: PaddingEdge,
        val direction: LayoutDirection,
        val propertyLabel: String
    ) {
        HORIZONTAL(PaddingEdge.START, PaddingEdge.END, LayoutDirection.HORIZONTAL, "start and end padding"),
        VERTICAL(PaddingEdge.TOP, PaddingEdge.BOTTOM, LayoutDirection.VERTICAL, "top and bottom padding");

        fun rule(node: LayoutNode): IrValue<SizingRule> =
            if (this == HORIZONTAL) node.constraints.horizontal else node.constraints.vertical

        fun near(bounds: DesignBounds): Float = if (this == HORIZONTAL) bounds.left else bounds.top

        fun far(bounds: DesignBounds): Float = if (this == HORIZONTAL) bounds.right else bounds.bottom

        /** A row places its children on its main axis horizontally. A column and a box do so vertically. */
        fun isPrimaryOf(container: ContainerNode): Boolean =
            (container.direction.knownValue() == LayoutDirection.HORIZONTAL) == (this == HORIZONTAL)
    }

    /**
     * Removes the padding of [design] on each axis where [compose] centres its content instead, and
     * marks the design content as centred on that axis.
     *
     * @param design Design container after its wrappers are folded.
     * @param compose Compose container after its wrappers are folded.
     * @param context Context with the design bounds and the record of values not compared.
     * @return The design container the rules compare, or [design] unchanged.
     */
    fun remove(design: ContainerNode, compose: ContainerNode, context: ValidationContext): ContainerNode {
        val content = filterVisualComposeNodes(compose.children).singleOrNull() ?: return design
        if (compose.isScrollable) return design
        var result = design
        for (axis in Axis.entries) {
            val padding = result.padding.knownValue() ?: return result
            if (isZero(padding, axis)) continue
            val composePadding = compose.padding.knownValue() ?: PaddingValues().takeIf { compose.padding == IrValue.Absent }
            if (composePadding == null || !isZero(composePadding, axis)) continue
            if (!centres(compose, axis) || !keepsOwnSize(content, axis)) continue
            val frame = context.run.matchHints.findDesignBounds(design) ?: return result
            if (!isContentCentred(design, frame, axis, context)) continue

            when (outerSize(compose, frame, axis, context)) {
                OuterSize.SAME -> Unit
                OuterSize.NOT_KNOWN ->
                    context.noteNotCompared(axis.propertyLabel, NOT_COMPARED_REASON, design, compose)
                OuterSize.DIFFERENT -> continue
            }
            result = withCentredAxis(result, padding, axis)
        }
        return result
    }

    private fun isZero(padding: PaddingValues, axis: Axis): Boolean =
        padding.effectiveDp(axis.firstEdge).knownValue() == 0f && padding.effectiveDp(axis.lastEdge).knownValue() == 0f

    private fun centres(compose: ContainerNode, axis: Axis): Boolean {
        if (compose.direction.knownValue() == null) return false
        return if (axis.isPrimaryOf(compose)) compose.alignment.primary.knownValue() == PrimaryAlignment.CENTER
        else compose.alignment.counter.knownValue() == CounterAlignment.CENTER
    }

    /**
     * Returns `true` when the content is drawn in its own size on [axis], so there is free space to
     * centre it in. Content that fills the container has no space around it, e.g.
     * `Image(Modifier.fillMaxWidth())`. The width of a text is left out, because padding also
     * decides where the text wraps.
     */
    private fun keepsOwnSize(node: LayoutNode, axis: Axis): Boolean {
        if (node.constraints.weight != IrValue.Absent) return false
        val rule = axis.rule(node)
        if (rule is IrValue.Unknown || rule.knownValue() is SizingRule.FILL) return false
        if (rule.knownValue() is SizingRule.FIXED) return true
        return when (node) {
            is LeafNode -> node.kind == LeafKind.ICON || node.kind == LeafKind.IMAGE
            is TextNode -> axis == Axis.VERTICAL
            is ContainerNode -> !node.isScrollable && filterVisualComposeNodes(node.children).all { keepsOwnSize(it, axis) }
            else -> false
        }
    }

    /**
     * Returns `true` when the design children together lie in the middle of [frame] on [axis]. Their
     * positions are used instead of the padding, because the outer padding of an edge child may
     * already be moved onto its row, see [moveEdgeChildInsetToParent].
     */
    private fun isContentCentred(
        design: ContainerNode,
        frame: DesignBounds,
        axis: Axis,
        context: ValidationContext
    ): Boolean {
        if (design.children.isEmpty()) return false
        val bounds = design.children.map { context.run.matchHints.findDesignBounds(it) ?: return false }
        val before = bounds.minOf(axis::near) - axis.near(frame)
        val after = axis.far(frame) - bounds.maxOf(axis::far)
        return before >= 0f && after >= 0f && isWithinDesignRounding(before, after)
    }

    private fun outerSize(
        compose: ContainerNode,
        frame: DesignBounds,
        axis: Axis,
        context: ValidationContext
    ): OuterSize {
        val rule = axis.rule(compose)
        return when (val known = rule.knownValue()) {
            is SizingRule.FIXED -> {
                if (known.possibleDp.isNotEmpty()) return OuterSize.NOT_KNOWN
                val sizeDp = known.measure.resolveDp().knownValue() ?: return OuterSize.NOT_KNOWN
                val designDp = axis.far(frame) - axis.near(frame)
                if (abs(sizeDp - designDp) <= context.run.toleranceDp) OuterSize.SAME else OuterSize.DIFFERENT
            }
            is SizingRule.FILL -> OuterSize.NOT_KNOWN
            SizingRule.HUG -> OuterSize.DIFFERENT
            null -> {
                // `Modifier.weight(1f)` shares out the parent's main axis, so the size is set at runtime.
                val isWeighted = compose.constraints.weight != IrValue.Absent &&
                    context.parent.direction.knownValue() == axis.direction
                if (rule is IrValue.Unknown || isWeighted) OuterSize.NOT_KNOWN else OuterSize.DIFFERENT
            }
        }
    }

    /** Returns [design] without padding on [axis] and with its content centred there. */
    private fun withCentredAxis(design: ContainerNode, padding: PaddingValues, axis: Axis): ContainerNode {
        val contributions = padding.contributions - axis.firstEdge - axis.lastEdge
        val remaining = when (axis) {
            Axis.HORIZONTAL -> padding.copy(startDp = 0f, endDp = 0f, contributions = contributions)
            Axis.VERTICAL -> padding.copy(topDp = 0f, bottomDp = 0f, contributions = contributions)
        }
        val alignment = if (axis.isPrimaryOf(design)) {
            design.alignment.copy(primary = IrValue.Known(PrimaryAlignment.CENTER))
        } else {
            design.alignment.copy(counter = IrValue.Known(CounterAlignment.CENTER))
        }
        return design.copy(padding = IrValue.Known(remaining), alignment = alignment)
    }
}
