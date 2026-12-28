package alanna.core.ir

import alanna.core.ir.LayoutAxis.Companion.of


/**
 * Horizontal or vertical axis of a node, so width and height can share the same logic.
 *
 * @property direction Direction of a container that places its children along this axis.
 * @property startEdge Padding edge where the axis begins.
 * @property endEdge Padding edge where the axis ends.
 */
enum class LayoutAxis(
    val direction: LayoutDirection,
    val startEdge: PaddingEdge,
    val endEdge: PaddingEdge
) {
    HORIZONTAL(LayoutDirection.HORIZONTAL, PaddingEdge.START, PaddingEdge.END),
    VERTICAL(LayoutDirection.VERTICAL, PaddingEdge.TOP, PaddingEdge.BOTTOM);

    /**
     * The other axis, e.g. [VERTICAL] for [HORIZONTAL].
     */
    val opposite: LayoutAxis
        get() = when (this) {
            HORIZONTAL -> VERTICAL
            VERTICAL -> HORIZONTAL
        }

    /**
     * Both padding edges of this axis, start first.
     */
    val edges: List<PaddingEdge>
        get() = listOf(startEdge, endEdge)

    /**
     * Returns the node's sizing rule on this axis.
     */
    fun sizingOf(node: LayoutNode): IrValue<SizingRule> = when (this) {
        HORIZONTAL -> node.constraints.horizontal
        VERTICAL -> node.constraints.vertical
    }

    /**
     * Returns the lower bound of the node's size on this axis, e.g. from `Modifier.widthIn(min = 80.dp)`.
     */
    fun minBoundOf(node: LayoutNode): IrValue<DimensionValue> = when (this) {
        HORIZONTAL -> node.constraints.minWidth
        VERTICAL -> node.constraints.minHeight
    }

    /**
     * Returns the upper bound of the node's size on this axis, e.g. from `Modifier.widthIn(max = 80.dp)`.
     */
    fun maxBoundOf(node: LayoutNode): IrValue<DimensionValue> = when (this) {
        HORIZONTAL -> node.constraints.maxWidth
        VERTICAL -> node.constraints.maxHeight
    }

    /**
     * Returns the line of the modifier that sets the node's size on this axis, if any.
     */
    fun sizeLocationOf(node: LayoutNode): SourceLocation? = when (this) {
        HORIZONTAL -> node.constraints.widthLocation
        VERTICAL -> node.constraints.heightLocation
    }

    /**
     * Returns the left or top edge of [bounds].
     */
    fun startOf(bounds: DesignBounds): Float = when (this) {
        HORIZONTAL -> bounds.left
        VERTICAL -> bounds.top
    }

    /**
     * Returns the right or bottom edge of [bounds].
     */
    fun endOf(bounds: DesignBounds): Float = when (this) {
        HORIZONTAL -> bounds.right
        VERTICAL -> bounds.bottom
    }

    /**
     * Returns the width or height of [bounds].
     */
    fun lengthOf(bounds: DesignBounds): Float = when (this) {
        HORIZONTAL -> bounds.width
        VERTICAL -> bounds.height
    }

    /**
     * Returns `true` when this axis is the main axis of a parent with [parentDirection].
     */
    fun isPrimaryIn(parentDirection: IrValue<LayoutDirection>): Boolean = parentDirection.knownValue() == direction

    companion object {
        /**
         * Returns the main axis of a row or column, or `null` for a stack, which has none.
         */
        fun of(direction: LayoutDirection?): LayoutAxis? = entries.firstOrNull { it.direction == direction }

        /**
         * Returns the axis that [Alignment.primary] places children on. A stack keeps its vertical placement
         * in `primary`, e.g. `Box(contentAlignment = Alignment.BottomStart)` gives `END`, so it counts as
         * vertical here, unlike in [of]. [Alignment.counter] places children on the [opposite] axis.
         *
         * @param direction Direction of the container, or `null` when it is not known.
         * @return The axis, or `null` when [direction] is not known.
         */
        fun ofPrimaryAlignment(direction: LayoutDirection?): LayoutAxis? = when (direction) {
            LayoutDirection.HORIZONTAL -> HORIZONTAL
            LayoutDirection.VERTICAL, LayoutDirection.STACK -> VERTICAL
            null -> null
        }
    }
}
