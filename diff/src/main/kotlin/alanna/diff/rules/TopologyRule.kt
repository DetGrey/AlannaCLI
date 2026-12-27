package alanna.diff.rules

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
import alanna.core.ir.map
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.NodeSimilarityScorer
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.filterVisualComposeNodes
import alanna.diff.engine.formatDp
import alanna.diff.engine.isWithinDesignRounding
import alanna.diff.rules.TopologyRule.Companion.CHILD_COUNT_MISMATCH
import alanna.diff.rules.TopologyRule.Companion.TOPOLOGY_DIRECTION_MISMATCH

/**
 * Rule 1: Topology, Alignment, and Flow Layout validation rule (FR-08, NFR-07).
 *
 * Validates matched `(figma, compose)` [ContainerNode] pairs across four structural concerns:
 * 1. **Container direction:** Verifies `VERTICAL`, `HORIZONTAL`, and `STACK` when both sides are
 *    [IrValue.Known], silently skipping [IrValue.Unknown] (e.g. Figma frames without Auto Layout).
 *    A `HORIZONTAL` and a `VERTICAL` container with one child each are not reported, because the
 *    direction does not move a single child. Their alignment is compared on the same physical axis.
 * 2. **Visible child count:** Computes Compose's valid child-count interval accounting for
 *    `isOptional`, [ChoiceNode] branches, and [RepeatNode] counts, emitting [CHILD_COUNT_MISMATCH]
 *    when the Figma child count falls outside that range.
 * 3. **Container alignment:** Compares `primary` and `counter` axes independently when both sides
 *    are [IrValue.Known] and container directions do not disagree (preventing swapped-axis noise).
 * 4. **Flow layout:** Verifies wrapping flow presence when specified by Figma and compares
 *    `flow.lineSpacing` within `ValidationContext.toleranceDp`.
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
            // `Row { X() }` and `Column { X() }` place their one child the same way, so only the
            // physical alignment is compared, e.g. Figma counter CENTER (vertical) vs Compose primary.
            val axisSwapped = asSingleChildAxisSwap(figma, compose)
            val directionMismatch = if (axisSwapped != null) null else findDirectionMismatch(figma, compose, context)
            val directionsCompatible = directionMismatch == null && axisSwapped == null
            when {
                directionMismatch != null -> add(directionMismatch)
                axisSwapped != null -> validateAlignment(figma, axisSwapped, context, this)
                // Skip axis alignment when container directions disagree to avoid swapped-axis noise (NFR-07).
                else -> validateAlignment(figma, compose, context, this)
            }
            validateFlow(figma, compose, directionsCompatible, context, this)
            validateChildCount(figma, compose, context, this)
        }
    }

    /**
     * Compares container layout directions when both sides are [IrValue.Known], allowing a single-child
     * `STACK` (`Box`) to align with a single-child `HORIZONTAL` or `VERTICAL` Auto Layout container.
     *
     * A direction that is unknown on one side, e.g. a design frame without Auto Layout, is recorded
     * in [context] as not compared.
     *
     * @return A [TOPOLOGY_DIRECTION_MISMATCH] diagnostic when known directions disagree, or `null` otherwise.
     */
    private fun findDirectionMismatch(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext
    ): LayoutDiagnostic? {
        val (expectedDir, actualDir) = context.compareOrNote(
            "layout direction", figma, compose, figma.direction, compose.direction
        ) ?: return null
        if (expectedDir == actualDir || NodeSimilarityScorer.isSingleChildStackEquivalent(figma, compose)) {
            return null
        }

        return LayoutDiagnostic(
            ruleId = TOPOLOGY_DIRECTION_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected ${expectedDir.name} container direction, found ${actualDir.name}.",
            expected = expectedDir.name,
            actual = actualDir.name
        ).withNodes(figma, compose)
    }

    /**
     * Returns [compose] seen in [figma]'s direction when both are linear containers with opposite
     * directions and exactly one child each. A `Column { Row() }` then compares with a design
     * `Content` (HORIZONTAL) holding one frame without a direction message. The alignments are swapped
     * so the same physical axis is compared: the column's counter (horizontal) alignment becomes the
     * primary alignment, and its primary (vertical) alignment becomes the counter alignment.
     *
     * @param figma Design container.
     * @param compose Compose container paired with [figma].
     * @return [compose] with [figma]'s direction and swapped alignments, or `null` when this does not apply.
     */
    private fun asSingleChildAxisSwap(figma: ContainerNode, compose: ContainerNode): ContainerNode? {
        val figmaDir = figma.direction.knownValue() ?: return null
        val composeDir = compose.direction.knownValue() ?: return null
        val linear = setOf(LayoutDirection.HORIZONTAL, LayoutDirection.VERTICAL)
        if (figmaDir == composeDir || figmaDir !in linear || composeDir !in linear) return null
        if (figma.children.size != 1) return null
        // A loop or a condition can produce more than one child at runtime.
        val sole = filterVisualComposeNodes(compose.children).singleOrNull() ?: return null
        if (sole is RepeatNode || sole is ChoiceNode) return null
        return compose.copy(
            direction = figma.direction,
            alignment = Alignment(
                primary = compose.alignment.counter.map { it.toPrimary() },
                // With one child, `SpaceBetween` puts it at the start, and `SpaceAround`/`SpaceEvenly` in the middle.
                counter = compose.alignment.primary.map { primary ->
                    when (primary) {
                        PrimaryAlignment.CENTER, PrimaryAlignment.SPACE_AROUND, PrimaryAlignment.SPACE_EVENLY -> CounterAlignment.CENTER
                        PrimaryAlignment.END -> CounterAlignment.END
                        PrimaryAlignment.START, PrimaryAlignment.SPACE_BETWEEN -> CounterAlignment.START
                    }
                }
            )
        )
    }

    /**
     * Validates `alignment.primary` and `alignment.counter` independently when both sides are
     * [IrValue.Known]. Aligns physical horizontal/vertical axes when pairing `HORIZONTAL` with `STACK`,
     * since `STACK` (`Box`) stores vertical placement in `primary` and horizontal placement in `counter`.
     */
    private fun validateAlignment(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaDir = figma.direction.knownValue()
        val composeDir = compose.direction.knownValue()
        val isHorizontalStackPair =
            (figmaDir == LayoutDirection.HORIZONTAL && composeDir == LayoutDirection.STACK) ||
                (figmaDir == LayoutDirection.STACK && composeDir == LayoutDirection.HORIZONTAL)

        if (isHorizontalStackPair) {
            validateSwappedHorizontalStackAlignment(figma, compose, context, diagnostics)
            return
        }

        val composePrimary = compose.alignment.primary.knownValue()
        val primary = if (composePrimary == PrimaryAlignment.SPACE_AROUND || composePrimary == PrimaryAlignment.SPACE_EVENLY) {
            // Figma has no such alignment, so the design's gaps are measured instead.
            compareSharedFreeSpace(figma, compose, composePrimary, context, diagnostics)
            null
        } else {
            context.compareOrNote("primary alignment", figma, compose, figma.alignment.primary, compose.alignment.primary)
        }
        if (primary != null &&
            primary.figma != primary.compose &&
            !isPrimaryAlignmentEquivalent(figma, compose, primary.figma, primary.compose, context) &&
            !hasNoFreeSpace(figma, primaryAxisIsHorizontal(figmaDir), context)
        ) {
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

        val counter = context.compareOrNote(
            "counter alignment", figma, compose, figma.alignment.counter, compose.alignment.counter
        )
        if (counter != null &&
            counter.figma != counter.compose &&
            !isCounterAlignmentNoOp(figma, compose) &&
            !hasNoFreeSpace(figma, primaryAxisIsHorizontal(figmaDir)?.not(), context)
        ) {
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
     * Compares `Arrangement.SpaceEvenly` or `Arrangement.SpaceAround` with the gaps measured in the
     * design, because Figma has no alignment that shares out the free space this way.
     * - `SpaceEvenly` gives the same gap at both edges and between the children.
     * - `SpaceAround` gives half a gap at each edge and a whole gap between the children.
     *
     * The free space is the design container's size on the primary axis, minus its padding and the
     * children's sizes. Each measured gap is compared with the gap the arrangement gives. For example,
     * three 60dp tabs in a 360dp row with `SpaceEvenly` need 45dp everywhere, so a design with 16dp
     * edges and 74dp between the tabs gives `Expected gaps edges 16dp, between 74dp, found SPACE_EVENLY(45dp)`.
     * The finding points at the arrangement argument. When the design positions, the padding or
     * the direction cannot be read, or there are fewer than two children, the alignment is recorded
     * as not compared.
     *
     * @param figma Design container.
     * @param compose Compose container with `SPACE_EVENLY` or `SPACE_AROUND`.
     * @param arrangement The Compose arrangement.
     * @param context Context with the design bounds, the tolerance and the record of values not compared.
     * @param diagnostics Output list for a finding.
     */
    private fun compareSharedFreeSpace(
        figma: ContainerNode,
        compose: ContainerNode,
        arrangement: PrimaryAlignment,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val gaps = measureDesignGaps(figma, compose.direction.knownValue(), context)
        if (gaps == null) {
            context.noteNotCompared(
                "primary alignment",
                "${arrangement.name} has no Figma alignment, and the design gaps could not be measured",
                figma,
                compose
            )
            return
        }
        val (edgeGaps, betweenGaps) = gaps
        val free = edgeGaps.sum() + betweenGaps.sum()
        val count = betweenGaps.size + 1
        val (edgeDp, betweenDp) = if (arrangement == PrimaryAlignment.SPACE_EVENLY) {
            (free / (count + 1)).let { it to it }
        } else {
            free / (2 * count) to free / count
        }
        val matches = edgeGaps.all { context.isWithinTolerance(it, edgeDp) } &&
            betweenGaps.all { context.isWithinTolerance(it, betweenDp) }
        if (matches) return
        val expected = "edges ${edgeGaps.joinToString("/") { formatDp(it) }}, between ${betweenGaps.joinToString("/") { formatDp(it) }}"
        val actual = if (arrangement == PrimaryAlignment.SPACE_EVENLY) {
            "${arrangement.name}(${formatDp(edgeDp)})"
        } else {
            "${arrangement.name}(edges ${formatDp(edgeDp)}, between ${formatDp(betweenDp)})"
        }
        val diagnostic = LayoutDiagnostic(
            ruleId = ALIGNMENT_PRIMARY_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected gaps $expected, found $actual.",
            expected = expected,
            actual = actual
        ).withNodes(figma, compose)
        diagnostics.add(compose.spacingLocations.firstOrNull()?.let { diagnostic.copy(sourceLocation = it) } ?: diagnostic)
    }

    /**
     * Measures the gaps along the primary axis of a design container from its children's positions:
     * the two edge gaps inside the padding, and each gap between neighbours in order of position.
     *
     * @param figma Design container.
     * @param direction Direction of the Compose container, which sets the primary axis.
     * @param context Context with the design bounds.
     * @return The edge gaps (start, end) and the gaps between children, or `null` when they cannot be measured.
     */
    private fun measureDesignGaps(
        figma: ContainerNode,
        direction: LayoutDirection?,
        context: ValidationContext
    ): Pair<List<Float>, List<Float>>? {
        val horizontal = when (direction) {
            LayoutDirection.HORIZONTAL -> true
            LayoutDirection.VERTICAL -> false
            else -> return null
        }
        val children = figma.children.filterNot { it.isOverlay }
        if (children.size < 2) return null
        val parent = context.run.matchHints.findDesignBounds(figma) ?: return null
        val padding = when (val value = figma.padding) {
            IrValue.Absent -> PaddingValues()
            else -> value.knownValue()?.takeIf { it.contributions.isEmpty() } ?: return null
        }
        // Each child's start and end on the primary axis, in order of position.
        val spans = children.map { child ->
            val bounds = context.run.matchHints.findDesignBounds(child) ?: return null
            if (horizontal) bounds.left to bounds.right else bounds.top to bounds.bottom
        }.sortedBy { it.first }
        val start = if (horizontal) parent.left + padding.startDp else parent.top + padding.topDp
        val end = if (horizontal) parent.right - padding.endDp else parent.bottom - padding.bottomDp
        val edgeGaps = listOf(spans.first().first - start, end - spans.last().second)
        val betweenGaps = spans.zipWithNext { previous, next -> next.first - previous.second }
        return edgeGaps to betweenGaps
    }

    /**
     * Returns `true` when the primary axis of a design container with [direction] runs left to right.
     * A stack keeps its vertical placement in `primary`, so it counts as top to bottom.
     * Returns `null` when the direction is not known.
     */
    private fun primaryAxisIsHorizontal(direction: LayoutDirection?): Boolean? = when (direction) {
        LayoutDirection.HORIZONTAL -> true
        LayoutDirection.VERTICAL, LayoutDirection.STACK -> false
        null -> null
    }

    /**
     * Returns `true` when the design's children fill the container on one physical axis, so the
     * alignment on that axis cannot move them. For example, a 44dp tall cell whose one child is also
     * 44dp tall draws that child at the same place with `CENTER` and with `START`.
     * On the primary axis of a row or column the children sit side by side, so this only holds for
     * a single child. On the counter axis, and in a stack, every child must fill the space, e.g. two
     * 40dp buttons in a 40dp tall row.
     * The check uses the measured design bounds and the container's padding on that axis.
     *
     * @param figma Design container.
     * @param horizontal `true` for the left-right axis, `false` for top-bottom, `null` when unknown.
     * @param context Validation context with the design bounds and the dp tolerance.
     * @return `true` when the free space on that axis is within tolerance of zero.
     */
    private fun hasNoFreeSpace(figma: ContainerNode, horizontal: Boolean?, context: ValidationContext): Boolean {
        if (horizontal == null) return false
        val direction = figma.direction.knownValue()
        val isPrimaryAxis = (direction == LayoutDirection.HORIZONTAL && horizontal) ||
            (direction == LayoutDirection.VERTICAL && !horizontal)
        val children = if (isPrimaryAxis) {
            listOfNotNull(figma.children.singleOrNull())
        } else {
            figma.children.filterNot { it.isOverlay }
        }
        if (children.isEmpty()) return false
        val parentBounds = context.run.matchHints.findDesignBounds(figma) ?: return false
        val padding = when (val value = figma.padding) {
            IrValue.Absent -> PaddingValues()
            else -> value.knownValue()?.takeIf { it.contributions.isEmpty() } ?: return false
        }
        val space = if (horizontal) {
            parentBounds.right - parentBounds.left - padding.startDp - padding.endDp
        } else {
            parentBounds.bottom - parentBounds.top - padding.topDp - padding.bottomDp
        }
        return children.all { child ->
            val childBounds = context.run.matchHints.findDesignBounds(child) ?: return false
            val childSize = if (horizontal) childBounds.right - childBounds.left else childBounds.bottom - childBounds.top
            isWithinDesignRounding(space, childSize)
        }
    }

    /**
     * Returns `true` when [figmaPrimary] and [composePrimary] produce equivalent visual placement:
     * - A design child fills the primary axis, e.g. a title with `FILL` in a top bar, so there is no
     *   free space for the alignment to distribute.
     * - Both containers hug their content on the primary axis (zero free space to distribute).
     * - Figma uses `SPACE_BETWEEN` with `composePrimary == START` on a single-child container.
     * - Figma uses `SPACE_BETWEEN` with `composePrimary == START` on a multi-child linear Compose
     *   container that uses a positive `Modifier.weight(...)` child to push trailing siblings.
     */
    private fun isPrimaryAlignmentEquivalent(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaPrimary: PrimaryAlignment,
        composePrimary: PrimaryAlignment,
        context: ValidationContext
    ): Boolean {
        if (hasChildFillingPrimaryAxis(figma)) {
            return true
        }
        val composeHugs = isHugOnPrimaryAxis(compose, allowAbsent = !hasWeightOnPrimaryAxis(compose, context))
        if (isHugOnPrimaryAxis(figma, allowAbsent = false) && composeHugs) {
            return true
        }
        if (figmaPrimary != PrimaryAlignment.SPACE_BETWEEN || composePrimary != PrimaryAlignment.START) {
            return false
        }
        if (figma.children.size == 1) {
            return true
        }
        return hasWeightedPushChild(compose)
    }

    /**
     * Returns `true` when an in-flow child of the design [container] fills its primary axis, e.g.
     * `layoutGrow: 1` in a Figma row. That child takes all free space, so the alignment cannot move
     * any child. Overlays placed absolutely do not take part in the layout and are skipped.
     */
    private fun hasChildFillingPrimaryAxis(container: ContainerNode): Boolean {
        val horizontal = when (container.direction.knownValue()) {
            LayoutDirection.HORIZONTAL -> true
            LayoutDirection.VERTICAL -> false
            else -> return false
        }
        return container.children.any { child ->
            val rule = if (horizontal) child.constraints.horizontal else child.constraints.vertical
            !child.isOverlay && rule.knownValue() is SizingRule.FILL
        }
    }

    /**
     * Returns `true` when [container] hugs its content along its own primary layout axis (`HUG` or,
     * when [allowAbsent] is `true`, omitted `Absent`).
     */
    private fun isHugOnPrimaryAxis(container: ContainerNode, allowAbsent: Boolean): Boolean {
        val rule = when (container.direction.knownValue()) {
            LayoutDirection.HORIZONTAL -> container.constraints.horizontal
            LayoutDirection.VERTICAL -> container.constraints.vertical
            else -> return false
        }
        return isHugOrImplicitHug(rule, allowAbsent = allowAbsent)
    }

    /**
     * Returns `true` when the weight of [container] sets its size along its own primary axis. A weight
     * works along the parent's axis: `Row { Column(Modifier.weight(1f)) }` sets the width of the
     * column, which is still only as tall as its content. Counts as `true` when the parent's axis is
     * not known.
     */
    private fun hasWeightOnPrimaryAxis(container: ContainerNode, context: ValidationContext): Boolean {
        if (container.constraints.weight == IrValue.Absent) return false
        val parentDirection = context.parent.direction.knownValue()
        val isLinearParent = parentDirection == LayoutDirection.HORIZONTAL || parentDirection == LayoutDirection.VERTICAL
        return !isLinearParent || parentDirection == container.direction.knownValue()
    }

    /**
     * Returns `true` when [container] hugs its content along its counter axis (`HUG` or, when
     * [allowAbsent] is `true`, omitted `Absent`).
     */
    private fun isHugOnCounterAxis(container: ContainerNode, allowAbsent: Boolean): Boolean {
        val rule = when (container.direction.knownValue()) {
            LayoutDirection.HORIZONTAL -> container.constraints.vertical
            LayoutDirection.VERTICAL -> container.constraints.horizontal
            LayoutDirection.STACK -> container.constraints.horizontal
            null -> return false
        }
        return isHugOrImplicitHug(rule, allowAbsent = allowAbsent)
    }

    /**
     * Returns `true` when [rule] resolves to `HUG` (explicit `HUG`, or `Absent` when [allowAbsent] holds).
     */
    private fun isHugOrImplicitHug(rule: IrValue<SizingRule>, allowAbsent: Boolean): Boolean = when (rule) {
        IrValue.Absent -> allowAbsent
        is IrValue.Known -> rule.value == SizingRule.HUG
        is IrValue.Unknown -> false
    }

    /**
     * Returns `true` when counter alignment has no visual effect because both containers hug their
     * counter axis and either only one child exists or all visible Compose children share the same
     * fixed counter-axis size within [ValidationContext.DESIGN_ROUNDING_DP].
     */
    private fun isCounterAlignmentNoOp(
        figma: ContainerNode,
        compose: ContainerNode
    ): Boolean {
        if (!isHugOnCounterAxis(figma, allowAbsent = false) || !isHugOnCounterAxis(compose, allowAbsent = true)) {
            return false
        }
        if (figma.children.size == 1) {
            return true
        }
        val composeDir = compose.direction.knownValue() ?: return false
        val visualChildren = compose.children.filterNot { it is LeafNode && it.kind == LeafKind.SPACER }
        if (visualChildren.size < 2) {
            return false
        }
        val fixedSizes = visualChildren.map { child ->
            if (child is ChoiceNode || child is RepeatNode) return false
            val counterRule = when (composeDir) {
                LayoutDirection.HORIZONTAL -> child.constraints.vertical
                LayoutDirection.VERTICAL, LayoutDirection.STACK -> child.constraints.horizontal
            }
            val fixed = counterRule.knownValue() as? SizingRule.FIXED ?: return false
            fixed.measure.knownValue()?.valueDp?.knownValue() ?: return false
        }
        val first = fixedSizes.first()
        return fixedSizes.all { isWithinDesignRounding(first, it) }
    }

    /**
     * Returns `true` when [compose] is a linear (`HORIZONTAL` or `VERTICAL`) container with at least
     * two visible children and at least one direct visible child carrying a finite positive weight.
     */
    private fun hasWeightedPushChild(compose: ContainerNode): Boolean {
        val direction = compose.direction.knownValue()
        if (direction != LayoutDirection.HORIZONTAL && direction != LayoutDirection.VERTICAL) {
            return false
        }
        val visualChildren = compose.children.filterNot { it is LeafNode && it.kind == LeafKind.SPACER }
        if (visualChildren.size < 2) {
            return false
        }
        return visualChildren.any { child ->
            val weight = child.constraints.weight.knownValue()?.value?.knownValue()
            weight != null && weight.isFinite() && weight > 0f
        }
    }

    /**
     * Compares physical axes between a `HORIZONTAL` container (`primary=horizontal, counter=vertical`)
     * and a `STACK` container (`primary=vertical, counter=horizontal`).
     */
    private fun validateSwappedHorizontalStackAlignment(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaPrimary = figma.alignment.primary.knownValue()
        val composeCounter = compose.alignment.counter.knownValue()
        if (figmaPrimary != null &&
            composeCounter != null &&
            figmaPrimary != composeCounter.toPrimary() &&
            !isPrimaryAlignmentEquivalent(figma, compose, figmaPrimary, composeCounter.toPrimary(), context) &&
            !hasNoFreeSpace(figma, primaryAxisIsHorizontal(figma.direction.knownValue()), context)
        ) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = ALIGNMENT_PRIMARY_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected primary alignment ${figmaPrimary.name}, found ${composeCounter.name}.",
                    expected = figmaPrimary.name,
                    actual = composeCounter.name
                ).withNodes(figma, compose)
            )
        }

        val figmaCounter = figma.alignment.counter.knownValue()
        val composePrimary = compose.alignment.primary.knownValue()
        if (figmaCounter != null &&
            composePrimary != null &&
            figmaCounter.toPrimary() != composePrimary &&
            !isCounterAlignmentNoOp(figma, compose) &&
            !hasNoFreeSpace(figma, primaryAxisIsHorizontal(figma.direction.knownValue())?.not(), context)
        ) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = ALIGNMENT_COUNTER_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected counter alignment ${figmaCounter.name}, found ${composePrimary.name}.",
                    expected = figmaCounter.name,
                    actual = composePrimary.name
                ).withNodes(figma, compose)
            )
        }
    }

    /**
     * Converts a 3-position [CounterAlignment] to its matching [PrimaryAlignment] for cross-axis checks.
     */
    private fun CounterAlignment.toPrimary(): PrimaryAlignment = when (this) {
        CounterAlignment.START -> PrimaryAlignment.START
        CounterAlignment.CENTER -> PrimaryAlignment.CENTER
        CounterAlignment.END -> PrimaryAlignment.END
    }

    /**
     * Validates wrapping [FlowLayout] presence and cross-line spacing (`lineSpacing`) within
     * `ValidationContext.toleranceDp` when [directionsCompatible] holds.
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
     * within `ValidationContext.toleranceDp` (FR-08, NFR-07).
     */
    private fun validateFlowLineSpacing(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaFlow: FlowLayout,
        composeFlow: FlowLayout,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val (expectedLineSpacing, actualLineSpacing) =
            context.compareOrNote("flow line spacing", figma, compose, figmaFlow.lineSpacing, composeFlow.lineSpacing) ?: return

        val mismatch = findDpMismatch(
            expected = expectedLineSpacing.gapDp(0),
            actual = actualLineSpacing.gapDp(0),
            context = context,
            property = "flow line spacing",
            figma = figma,
            compose = compose
        ) ?: return

        val expectedDp = formatDp(mismatch.expectedDp)
        val actualDp = formatDp(mismatch.actualDp)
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

    /**
     * Verifies that the visible Figma child count falls within the valid child-count interval
     * implied by Compose's children (`isOptional`, [ChoiceNode], and [RepeatNode]).
     */
    private fun validateChildCount(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (context.pair.skipChildCountCheck) {
            return
        }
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
        // Residual flex/inset spacers remain in IR for debugging but never represent visible Figma nodes.
        is LeafNode if node.kind == LeafKind.SPACER -> ChildCountRange.ZERO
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
     * Inclusive child-count interval `[min, max]` where `max == null` represents an unbounded upper
     * limit (for dynamic [RepeatNode] loops whose iteration count is unknown).
     */
    private data class ChildCountRange(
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
