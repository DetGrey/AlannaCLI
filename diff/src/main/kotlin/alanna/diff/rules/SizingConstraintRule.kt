package alanna.diff.rules

import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.knownValue
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.formatDecimal
import alanna.diff.engine.formatDp
import alanna.diff.rules.SizingConstraintRule.Companion.HARDCODED_OFFSET_WARNING
import kotlin.math.abs

/**
 * Rule 3: Sizing Constraints, Weight, AspectRatio, and Hardcoded Offset Evaluator (FR-07, FR-08, NFR-07).
 *
 * Validates matched `(figma, compose)` [LayoutNode] pairs across four constraint aspects using
 * purely canonical IR semantics:
 * 1. **Horizontal & vertical sizing:** Compares `FILL`, `HUG`, and `FIXED` rules (interpreting
 *    Compose `Absent` as `FILL` when a `weight` is applied on the parent's primary axis, and
 *    otherwise implicit `HUG`, while silently skipping `IrValue.Unknown`). Compares fixed dp
 *    dimensions via [DimensionValue.valueDp] within `ValidationContext.toleranceDp`. See [compareAxisSizes].
 * 2. **Layout weight:** Compares `LayoutWeight.value` and `LayoutWeight.fill` when both sides
 *    provide `Known` weights, and warns when a multi-child linear container uses unconditional
 *    primary-axis `FILL` without `Modifier.weight(...)`.
 * 3. **Aspect ratio:** Compares `constraints.aspectRatio` within [aspectRatioTolerance] when both
 *    sides are `IrValue.Known`.
 * 4. **Hardcoded coordinate offsets:** Emits [HARDCODED_OFFSET_WARNING] (`WARNING`) for static
 *    non-zero `Modifier.offset` / `Modifier.absoluteOffset` coordinates while ignoring `0dp`
 *    no-ops and dynamic lambda offsets (`IrValue.Unknown`).
 *
 * @property aspectRatioTolerance Allowed absolute delta for `aspectRatio` comparisons.
 */
class SizingConstraintRule(
    private val aspectRatioTolerance: Float = DEFAULT_ASPECT_RATIO_TOLERANCE
) : LayoutValidationRule {

    init {
        require(aspectRatioTolerance.isFinite() && aspectRatioTolerance >= 0f) {
            "Aspect ratio tolerance must be a finite non-negative value, but was $aspectRatioTolerance."
        }
    }

    override val ruleId: String = RULE_ID

    /**
     * Evaluates sizing constraints, weight, aspect ratio, and hardcoded coordinate offsets
     * for a matched node pair.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context providing dp tolerance and enclosing parent metadata.
     * @return Deterministic list of sizing diagnostics for this node pair.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> = buildList {
        addAll(compareAxisSizes(figma, compose, context))
        validateWeight(figma, compose, context, this)
        validateAspectRatio(figma, compose, context, this)
        validateHardcodedOffset(figma, compose, this)
        // TODO: Account for SizingConstraints.minimumInteractiveSizeDp (e.g. 48 dp from `Modifier.minimumInteractiveComponentSize()`) when comparing sizes. Figma has no matching field, so today it only stops wrapper folding.
    }

    /**
     * Validates `LayoutWeight` proportions and `fill` behavior when both sides specify weights,
     * and warns if a multi-child linear container uses unconditional `FILL` without `weight`.
     */
    private fun validateWeight(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaWeightValue = figma.constraints.weight
        val composeWeightValue = compose.constraints.weight

        val weightComparison = context.compareOrNote("layout weight", figma, compose, figmaWeightValue, composeWeightValue)
        if (weightComparison != null) {
            val expectedWeight = weightComparison.figma
            val actualWeight = weightComparison.compose

            val valueCmp = context.compareOrNote("layout weight", figma, compose, expectedWeight.value, actualWeight.value)
            if (valueCmp != null && !isWithinWeightTolerance(valueCmp.figma, valueCmp.compose)) {
                val expected = formatDecimal(valueCmp.figma)
                val actual = formatDecimal(valueCmp.compose)
                diagnostics.add(valueMismatch(LAYOUT_WEIGHT_MISMATCH, "layout weight", expected, actual, figma, compose))
            }

            val fillCmp = context.compareOrNote("layout weight fill", figma, compose, expectedWeight.fill, actualWeight.fill)
            if (fillCmp != null && fillCmp.figma != fillCmp.compose) {
                diagnostics.add(valueMismatch(LAYOUT_WEIGHT_MISMATCH, "layout weight", "fill=${fillCmp.figma}", "fill=${fillCmp.compose}", figma, compose))
            }
        } else if (figmaWeightValue is IrValue.Known && composeWeightValue == IrValue.Absent) {
            warnAboutFillWithoutWeight(figma, compose, context, diagnostics)
        }
    }

    /**
     * Warns when a child that has a weight in the design uses `Modifier.fillMaxWidth()` or
     * `Modifier.fillMaxHeight()` next to siblings instead of `Modifier.weight(...)`.
     */
    private fun warnAboutFillWithoutWeight(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val siblingCount = context.parent.siblingCount ?: return
        if (siblingCount <= 1) return
        // In Compose, unconditional FILL on the sole filling child at the end of a linear container
        // (or inside a Scaffold content slot) fills the remaining space just like Modifier.weight(1f).
        if (context.parent.figmaWeightCount <= 1 && (context.pair.isLastFlowChild || context.parent.isScaffold)) {
            return
        }

        val primaryAxis = LayoutAxis.of(context.parent.direction.knownValue()) ?: return
        val explicitPrimarySizing = primaryAxis.sizingOf(compose).knownValue() ?: return
        if (canBeFullFill(explicitPrimarySizing)) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = LAYOUT_WEIGHT_MISMATCH,
                    severity = DiagnosticSeverity.WARNING,
                    message = "Expected Modifier.weight(...) for primary-axis FILL in a multi-child container instead of unconditional FILL.",
                    expected = "weight",
                    actual = formatSizingRule(explicitPrimarySizing)
                ).withNodes(figma, compose)
            )
        }
    }

    /**
     * Validates `constraints.aspectRatio` within [aspectRatioTolerance] when both sides are [IrValue.Known].
     */
    private fun validateAspectRatio(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        // TODO: Consider exposing aspectRatioTolerance as an optional CLI flag in [CLI-CORE] if real-world testing requires tuning.
        val (expected, actual) = context.compareOrNote(
            "aspect ratio", figma, compose, figma.constraints.aspectRatio, compose.constraints.aspectRatio
        ) ?: return
        if (expected.isFinite() && actual.isFinite() && abs(actual - expected) <= aspectRatioTolerance) {
            return
        }

        val expectedFormatted = formatDecimal(expected)
        val actualFormatted = formatDecimal(actual)
        diagnostics.add(valueMismatch(ASPECT_RATIO_MISMATCH, "aspect ratio", expectedFormatted, actualFormatted, figma, compose))
    }

    /**
     * Warns when Compose uses a static non-zero `Modifier.offset` or `Modifier.absoluteOffset`
     * instead of declarative layout spacing, padding, or alignment (FR-07).
     */
    private fun validateHardcodedOffset(
        figma: LayoutNode,
        compose: LayoutNode,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val offset = compose.constraints.offset.knownValue() ?: return
        if (isKnownZero(offset.x) && isKnownZero(offset.y)) {
            return
        }

        val formattedOffset = "x=${formatOffsetAxis(offset.x)}, y=${formatOffsetAxis(offset.y)}"
        diagnostics.add(
            LayoutDiagnostic(
                ruleId = HARDCODED_OFFSET_WARNING,
                severity = DiagnosticSeverity.WARNING,
                message = "Avoid hardcoded coordinate offset ($formattedOffset); prefer layout spacing, padding, or alignment.",
                actual = formattedOffset
            ).withNodes(figma, compose)
        )
    }

    private fun isWithinWeightTolerance(expected: Float, actual: Float): Boolean =
        expected.isFinite() && actual.isFinite() && abs(actual - expected) <= WEIGHT_TOLERANCE

    private fun isKnownZero(axisOffset: IrValue<DimensionValue>): Boolean =
        axisOffset.knownValue()?.valueDp?.knownValue() == 0f

    /**
     * Formats one offset axis for a message: a dp value, a token name, `unknown` or `0dp`.
     */
    private fun formatOffsetAxis(axisOffset: IrValue<DimensionValue>): String = when (axisOffset) {
        is IrValue.Known -> when (val dim = axisOffset.value) {
            is DimensionValue.Literal -> formatDp(dim.dp)
            is DimensionValue.TokenRef -> {
                val resolved = dim.resolvedDp.knownValue()
                if (resolved != null) formatDp(resolved) else dim.name
            }
        }
        is IrValue.Unknown -> "unknown"
        IrValue.Absent -> "0dp"
    }

    companion object {
        /** Unique identifier registering this rule in [CompositeRuleEngine]. */
        const val RULE_ID: String = "SIZING_CONSTRAINT"

        /** Diagnostic ID emitted when horizontal sizing rules or fixed widths disagree. */
        const val SIZING_HORIZONTAL_MISMATCH: String = "SIZING_HORIZONTAL_MISMATCH"

        /** Diagnostic ID emitted when vertical sizing rules or fixed heights disagree. */
        const val SIZING_VERTICAL_MISMATCH: String = "SIZING_VERTICAL_MISMATCH"

        /** Diagnostic ID emitted when layout weights disagree or unconditional FILL is used without weight in multi-child containers. */
        const val LAYOUT_WEIGHT_MISMATCH: String = "LAYOUT_WEIGHT_MISMATCH"

        /** Diagnostic ID emitted when explicit aspect ratios differ beyond tolerance. */
        const val ASPECT_RATIO_MISMATCH: String = "ASPECT_RATIO_MISMATCH"

        /** Diagnostic warning ID emitted when Compose applies static coordinate offsets via `Modifier.offset`. */
        const val HARDCODED_OFFSET_WARNING: String = "HARDCODED_OFFSET_WARNING"

        /** Default absolute tolerance allowed when comparing `aspectRatio` ratios. */
        const val DEFAULT_ASPECT_RATIO_TOLERANCE: Float = 0.02f

        private const val WEIGHT_TOLERANCE: Float = 0.01f
    }
}
