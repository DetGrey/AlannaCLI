package alanna.diff.shared

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode

/** How many levels of nested branches and loops are read. Deeper content can have any number of children. */
private const val MAX_CONTROL_FLOW_DEPTH: Int = 32

/** Highest count told apart. A design cannot hold more layers than the largest list. */
private const val MAX_TRACKED_COUNT: Long = Int.MAX_VALUE.toLong() + 1L

/**
 * Inclusive child-count interval `[min, max]` where `max == null` represents an unbounded upper
 * limit (for dynamic [RepeatNode] loops whose iteration count is unknown).
 */
internal data class ChildCountRange(
    val min: Long,
    val max: Long?
) {
    /**
     * Returns true when [count] lies inside this range.
     */
    fun contains(count: Long): Boolean = count >= min && (max == null || count <= max)

    /**
     * Adds two ranges, capping both ends at the tracked maximum.
     */
    operator fun plus(other: ChildCountRange): ChildCountRange {
        val nextMin = (min + other.min).coerceAtMost(MAX_TRACKED_COUNT)
        val nextMax = if (max == null || other.max == null) {
            null
        } else {
            (max + other.max).coerceAtMost(MAX_TRACKED_COUNT)
        }
        return ChildCountRange(nextMin, nextMax)
    }

    /**
     * Formats the range for a message, e.g. `2`, `1..3` or `2+`.
     */
    fun format(): String = when {
        max == null -> "$min+"
        min == max -> min.toString()
        else -> "$min..$max"
    }

    companion object {
        /** Range of a list that draws nothing. */
        val ZERO = ChildCountRange(0L, 0L)

        /** Range of a loop whose number of items is not known. */
        val UNBOUNDED = ChildCountRange(0L, null)

        /**
         * Returns how many design layers [nodes] can be drawn as, with nested `if`/`when` branches and loops
         * counted. For example, `Title(); if (a) { if (b) Icon() }` gives `1..2`.
         *
         * @param nodes Compose siblings.
         */
        fun of(nodes: List<LayoutNode>): ChildCountRange = computeSequenceRange(nodes, depth = 0)

        /** Returns how many design layers a single [node] can be drawn as, see the overload for a list. */
        fun of(node: LayoutNode): ChildCountRange = computeNodeRange(node, depth = 0)
    }
}

/**
 * Computes the aggregate valid child-count interval across an ordered sequence of Compose IR nodes.
 */
private fun computeSequenceRange(nodes: List<LayoutNode>, depth: Int): ChildCountRange {
    if (depth >= MAX_CONTROL_FLOW_DEPTH) {
        return ChildCountRange.UNBOUNDED
    }
    var total = ChildCountRange.ZERO
    for (node in nodes) {
        total += computeNodeRange(node, depth)
    }
    return total
}

/**
 * Computes the valid child-count interval contributed by a single Compose IR child node.
 */
private fun computeNodeRange(node: LayoutNode, depth: Int): ChildCountRange = when (node) {
    is ChoiceNode -> computeChoiceRange(node, depth)
    is RepeatNode -> computeRepeatRange(node, depth)
    // Residual flex/inset spacers remain in IR for debugging but never represent visible Figma nodes.
    is LeafNode if node.kind == LeafKind.SPACER -> ChildCountRange.ZERO
    // Multi-section controls (such as pickers) can correspond to one or more sibling layers in a design.
    is LeafNode if node.isCompositeControl -> ChildCountRange(if (node.isOptional) 0L else 1L, null)
    else -> if (node.isOptional) ChildCountRange(0L, 1L) else ChildCountRange(1L, 1L)
}

/**
 * Computes the union range across all branches of a [ChoiceNode], including 0 when optional.
 */
private fun computeChoiceRange(choice: ChoiceNode, depth: Int): ChildCountRange {
    if (choice.branches.isEmpty()) {
        return ChildCountRange.ZERO
    }

    var minCount = if (choice.isOptional) 0L else Long.MAX_VALUE
    var maxCount: Long? = 0L
    for (branch in choice.branches) {
        val branchRange = computeSequenceRange(branch.nodes, depth + 1)
        if (branchRange.min < minCount) {
            minCount = branchRange.min
        }
        maxCount = when {
            maxCount == null || branchRange.max == null -> null
            branchRange.max > maxCount -> branchRange.max
            else -> maxCount
        }
    }
    return ChildCountRange(minCount, maxCount)
}

/**
 * Computes the valid child-count interval for a [RepeatNode] from its iteration template and count.
 */
private fun computeRepeatRange(repeat: RepeatNode, depth: Int): ChildCountRange {
    val templateRange = computeSequenceRange(repeat.nodes, depth + 1)
    if (templateRange.max == 0L) {
        return ChildCountRange.ZERO
    }

    return when (val count = repeat.count) {
        is IrValue.Known -> {
            val iterations = count.value.coerceAtLeast(0).toLong()
            if (iterations == 0L) {
                ChildCountRange.ZERO
            } else {
                val min = if (repeat.isOptional) 0L else safeMultiply(iterations, templateRange.min)
                val max = templateRange.max?.let { safeMultiply(iterations, it) }
                ChildCountRange(min, max)
            }
        }
        // Dynamic loop count (Unknown/Absent): 0..unbounded so dynamic collections avoid false positives
        is IrValue.Unknown, IrValue.Absent -> ChildCountRange.UNBOUNDED
    }
}

private fun safeMultiply(factor: Long, value: Long): Long {
    if (factor == 0L || value == 0L) return 0L
    if (value > MAX_TRACKED_COUNT / factor) return MAX_TRACKED_COUNT
    return (factor * value).coerceAtMost(MAX_TRACKED_COUNT)
}

/**
 * Returns `true` when a loop builds some of the children of [container], so their number depends on the data.
 * The loop can be a direct child or inside an `if` or `when` branch, e.g.
 * `LazyColumn { when (state) { is Loaded -> items(list) { ... } } }`.
 */
internal fun hasOpenChildCount(container: ContainerNode): Boolean = containsLoop(container.children, depth = 0)

/** Returns `true` when [nodes] hold a loop, directly or in a branch. */
private fun containsLoop(nodes: List<LayoutNode>, depth: Int): Boolean = depth < MAX_CONTROL_FLOW_DEPTH && nodes.any { node ->
    node is RepeatNode || (node is ChoiceNode && node.branches.any { containsLoop(it.nodes, depth + 1) })
}
