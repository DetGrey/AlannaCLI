package alanna.diff.rules

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.IrValueComparison
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.compareIrValue
import java.util.Locale

/**
 * Rule 1: Topology, Alignment, and Flow Layout validation rule (A.19 §4.4.6, FR-08, NFR-07).
 *
 * Validates matched `(figma, compose)` [ContainerNode] pairs across four structural concerns:
 * 1. **Container direction:** Verifies `VERTICAL`, `HORIZONTAL`, and `STACK` when both sides are
 *    [IrValue.Known], silently skipping [IrValue.Unknown] (e.g. Figma frames without Auto Layout).
 * 2. **Visible child count:** Computes Compose's valid child-count interval accounting for
 *    `isOptional`, [ChoiceNode] branches, and [RepeatNode] counts, emitting [CHILD_COUNT_MISMATCH]
 *    when the Figma child count falls outside that range.
 * 3. **Container alignment:** Compares `primary` and `counter` axes independently when both sides
 *    are [IrValue.Known] and container directions do not disagree (preventing swapped-axis noise).
 * 4. **Flow layout:** Verifies wrapping flow presence when specified by Figma and compares
 *    `flow.lineSpacing` within [ValidationContext.toleranceDp].
 */
class TopologyRule : LayoutValidationRule {

    override val ruleId: String = RULE_ID

    /**
     * Evaluates topology, child count, alignment, and flow layout conformance for a matched node pair.
     *
     * Non-container pairs are ignored and produce an empty diagnostic list.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context providing dp tolerance and parent metadata.
     * @return Deterministic list of topology diagnostics for this container pair.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> {
        if (figma !is ContainerNode || compose !is ContainerNode) {
            return emptyList()
        }

        // TODO: Diff ContainerNode.isScrollable once Figma overflow/scroll semantics are extracted into IR.
        return buildList {
            val directionMismatch = findDirectionMismatch(figma, compose)
            val directionsCompatible = directionMismatch == null
            if (directionMismatch != null) {
                add(directionMismatch)
            } else {
                // Skip axis alignment when container directions disagree to avoid swapped-axis noise (NFR-07).
                validateAlignment(figma, compose, this)
            }
            validateFlow(figma, compose, directionsCompatible, context, this)
            validateChildCount(figma, compose, this)
        }
    }

    /**
     * Compares container layout directions when both sides are [IrValue.Known].
     *
     * @return A [TOPOLOGY_DIRECTION_MISMATCH] diagnostic when known directions disagree, or `null` otherwise.
     */
    private fun findDirectionMismatch(
        figma: ContainerNode,
        compose: ContainerNode
    ): LayoutDiagnostic? {
        val comparison = compareIrValue(figma.direction, compose.direction)
        if (comparison !is IrValueComparison.BothKnown || comparison.figma == comparison.compose) {
            return null
        }

        return LayoutDiagnostic(
            ruleId = TOPOLOGY_DIRECTION_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected ${comparison.figma.name} container direction, found ${comparison.compose.name}.",
            expected = comparison.figma.name,
            actual = comparison.compose.name
        ).withNodes(figma, compose)
    }

    /**
     * Validates `alignment.primary` and `alignment.counter` independently when both sides are
     * [IrValue.Known]. Assumes container directions do not disagree so primary/counter axes align.
     */
    private fun validateAlignment(
        figma: ContainerNode,
        compose: ContainerNode,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val primary = compareIrValue(figma.alignment.primary, compose.alignment.primary)
        if (primary is IrValueComparison.BothKnown && primary.figma != primary.compose) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = ALIGNMENT_PRIMARY_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected primary alignment ${primary.figma.name}, found ${primary.compose.name}.",
                    expected = primary.figma.name,
                    actual = primary.compose.name
                ).withNodes(figma, compose)
            )
        }

        val counter = compareIrValue(figma.alignment.counter, compose.alignment.counter)
        if (counter is IrValueComparison.BothKnown && counter.figma != counter.compose) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = ALIGNMENT_COUNTER_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected counter alignment ${counter.figma.name}, found ${counter.compose.name}.",
                    expected = counter.figma.name,
                    actual = counter.compose.name
                ).withNodes(figma, compose)
            )
        }
    }

    /**
     * Validates wrapping [FlowLayout] presence and cross-line spacing (`lineSpacing`) within
     * [ValidationContext.toleranceDp] when [directionsCompatible] holds.
     */
    private fun validateFlow(
        figma: ContainerNode,
        compose: ContainerNode,
        directionsCompatible: Boolean,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaFlow = figma.flow
        if (figmaFlow == null) {
            // TODO: Compare Compose FlowLayout against non-wrapping Figma containers once FigmaIrTransformer extracts layoutWrap = "WRAP".
            return
        }

        val composeFlow = compose.flow
        if (composeFlow == null) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = FLOW_LAYOUT_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected a wrapping FlowLayout container (FlowRow/FlowColumn), found non-wrapping container.",
                    expected = "FlowLayout",
                    actual = compose.name ?: "Container"
                ).withNodes(figma, compose)
            )
            return
        }

        // Flow direction (FlowRow vs. FlowColumn) is validated via ContainerNode.direction above.
        if (directionsCompatible) {
            validateFlowLineSpacing(figma, compose, figmaFlow, composeFlow, context, diagnostics)
        }

        // TODO: Diff flow.lineArrangement once Figma counterAxisAlignContent is extracted into IR.
        // TODO: Diff flow.maxItemsPerLine and flow.maxLines once Figma flow line limits are represented in IR.
    }

    /**
     * Compares `flow.lineSpacing` when both sides provide a known dp distance, ignoring deltas
     * within [ValidationContext.toleranceDp] (FR-08, NFR-07).
     */
    private fun validateFlowLineSpacing(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaFlow: FlowLayout,
        composeFlow: FlowLayout,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val spacingComparison = compareIrValue(figmaFlow.lineSpacing, composeFlow.lineSpacing)
        if (spacingComparison !is IrValueComparison.BothKnown) {
            return
        }

        val dpComparison = compareIrValue(
            spacingComparison.figma.gapDp(0),
            spacingComparison.compose.gapDp(0)
        )
        if (dpComparison !is IrValueComparison.BothKnown) {
            return
        }

        if (!context.isWithinTolerance(dpComparison.figma, dpComparison.compose)) {
            val expectedDp = formatDp(dpComparison.figma)
            val actualDp = formatDp(dpComparison.compose)
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = FLOW_LINE_SPACING_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected $expectedDp flow line spacing, found $actualDp.",
                    expected = expectedDp,
                    actual = actualDp
                ).withNodes(figma, compose)
            )
        }
    }

    /**
     * Verifies that the visible Figma child count falls within the valid child-count interval
     * implied by Compose's children (`isOptional`, [ChoiceNode], and [RepeatNode]).
     */
    private fun validateChildCount(
        figma: ContainerNode,
        compose: ContainerNode,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaCount = figma.children.size.toLong()
        val composeRange = computeSequenceRange(compose.children, depth = 0)
        if (composeRange.contains(figmaCount)) {
            return
        }

        val actualFormatted = composeRange.format()
        diagnostics.add(
            LayoutDiagnostic(
                ruleId = CHILD_COUNT_MISMATCH,
                severity = DiagnosticSeverity.ERROR,
                message = "Expected $figmaCount visible child(ren) from Figma, but Compose produces $actualFormatted.",
                expected = figmaCount.toString(),
                actual = actualFormatted
            ).withNodes(figma, compose)
        )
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

    private fun formatDp(value: Float): String {
        val formatted = String.format(Locale.ROOT, "%.2f", value)
            .trimEnd('0')
            .trimEnd('.')
        return "${formatted}dp"
    }

    /**
     * Inclusive child-count interval `[min, max]` where `max == null` represents an unbounded upper
     * limit (for dynamic [RepeatNode] loops whose iteration count is unknown).
     */
    private data class ChildCountRange(
        val min: Long,
        val max: Long?
    ) {
        fun contains(count: Long): Boolean = count >= min && (max == null || count <= max)

        operator fun plus(other: ChildCountRange): ChildCountRange {
            val nextMin = (min + other.min).coerceAtMost(MAX_TRACKED_COUNT)
            val nextMax = if (max == null || other.max == null) {
                null
            } else {
                (max + other.max).coerceAtMost(MAX_TRACKED_COUNT)
            }
            return ChildCountRange(nextMin, nextMax)
        }

        fun format(): String = when {
            max == null -> "$min+"
            min == max -> min.toString()
            else -> "$min..$max"
        }

        companion object {
            val ZERO = ChildCountRange(0L, 0L)
            val UNBOUNDED = ChildCountRange(0L, null)
        }
    }

    companion object {
        /** Unique identifier registering this rule in [CompositeRuleEngine]. */
        const val RULE_ID: String = "TOPOLOGY"

        /** Diagnostic ID emitted when known container layout directions disagree. */
        const val TOPOLOGY_DIRECTION_MISMATCH: String = "TOPOLOGY_DIRECTION_MISMATCH"

        /** Diagnostic ID emitted when Figma visible child count falls outside Compose's valid child range. */
        const val CHILD_COUNT_MISMATCH: String = "CHILD_COUNT_MISMATCH"

        /** Diagnostic ID emitted when known primary-axis alignments disagree. */
        const val ALIGNMENT_PRIMARY_MISMATCH: String = "ALIGNMENT_PRIMARY_MISMATCH"

        /** Diagnostic ID emitted when known counter-axis alignments disagree. */
        const val ALIGNMENT_COUNTER_MISMATCH: String = "ALIGNMENT_COUNTER_MISMATCH"

        /** Diagnostic ID emitted when Figma specifies a wrapping FlowLayout while Compose does not. */
        const val FLOW_LAYOUT_MISMATCH: String = "FLOW_LAYOUT_MISMATCH"

        /** Diagnostic ID emitted when known FlowLayout line spacings differ beyond dp tolerance. */
        const val FLOW_LINE_SPACING_MISMATCH: String = "FLOW_LINE_SPACING_MISMATCH"

        private const val MAX_CONTROL_FLOW_DEPTH: Int = 32
        private const val MAX_TRACKED_COUNT: Long = Int.MAX_VALUE.toLong() + 1L
    }
}
