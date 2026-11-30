package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.compareKnown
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
 *    dimensions via [DimensionValue.valueDp] within [ValidationContext.toleranceDp].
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
        validateAxisSizing(figma, compose, SizingAxis.HORIZONTAL, context, this)
        validateAxisSizing(figma, compose, SizingAxis.VERTICAL, context, this)
        validateWeight(figma, compose, context, this)
        validateAspectRatio(figma, compose, this)
        validateHardcodedOffset(figma, compose, this)
    }

    /**
     * Evaluates horizontal or vertical [SizingRule] conformance for a matched node pair.
     */
    private fun validateAxisSizing(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: SizingAxis,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaAxis = axis.select(figma)
        val composeAxis = axis.select(compose)
        if (isRootViewportSizingMatch(figma, compose, figmaAxis, composeAxis, context)) return
        val effectiveComposeAxis = resolveEffectiveComposeSizing(compose, composeAxis, axis, context)

        val (figmaRule, composeRule) = compareKnown(figmaAxis, effectiveComposeAxis) ?: return
        when (figmaRule) {
            is SizingRule.FIXED if composeRule is SizingRule.FIXED ->
                compareFixedMeasures(figma, compose, axis, figmaRule, composeRule, context, diagnostics)

            is SizingRule.FILL if composeRule is SizingRule.FILL -> {
                // TODO: Handle SizingRule.FILL.fraction edge cases (e.g. fillMaxWidth(0.5f) vs. Figma full FILL) once Figma fractional sizing is modeled.
                return
            }

            is SizingRule.HUG if composeRule is SizingRule.HUG -> return
            else -> {
                val expected = formatSizingRule(figmaRule)
                val actual = formatSizingRule(composeRule)
                diagnostics.add(
                    LayoutDiagnostic(
                        ruleId = axis.ruleId,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Expected ${axis.label} sizing $expected, found $actual.",
                        expected = expected,
                        actual = actual
                    ).withNodes(figma, compose)
                )
            }
        }
    }

    /**
     * Allows screen-root Compose containers to conform to root viewport artboards:
     * - Figma `FIXED` viewport bounds accept Compose `FILL` or omitted axis sizing (`RC-16`).
     * - Figma `HUG` artboards accept Compose `FILL` only when Compose explicitly fills both
     *   horizontal and vertical viewport axes, e.g. `Scaffold` or `Modifier.fillMaxSize()` (`RC-20`).
     *
     * @param figma Root Figma node being evaluated.
     * @param compose Root Compose node being evaluated.
     * @param figmaAxis Figma sizing rule along the current axis.
     * @param composeAxis Compose sizing rule along the current axis.
     * @param context Parent direction and tolerance context for the current diff step.
     * @return `true` when the root axis difference represents valid viewport sizing.
     */
    private fun isRootViewportSizingMatch(
        figma: LayoutNode,
        compose: LayoutNode,
        figmaAxis: IrValue<SizingRule>,
        composeAxis: IrValue<SizingRule>,
        context: ValidationContext
    ): Boolean {
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        if (context.parentDirection != IrValue.Absent) return false
        return when (figmaAxis.knownValue()) {
            is SizingRule.FIXED -> composeAxis == IrValue.Absent || composeAxis.knownValue() is SizingRule.FILL
            SizingRule.HUG -> isFullViewportComposeRoot(compose)
            else -> false
        }
    }

    /**
     * Returns `true` when [compose] explicitly fills the device viewport on both axes
     * (such as `Scaffold` or a root container with `Modifier.fillMaxSize()`).
     *
     * @param compose Root Compose container node.
     * @return `true` if both horizontal and vertical constraints are `SizingRule.FILL`.
     */
    private fun isFullViewportComposeRoot(compose: ContainerNode): Boolean =
        compose.constraints.horizontal.knownValue() is SizingRule.FILL &&
            compose.constraints.vertical.knownValue() is SizingRule.FILL

    /**
     * Interprets omitted Compose axis sizing (`Absent`) using canonical IR semantics: `FILL` when
     * `constraints.weight` applies along the parent's primary axis, and implicit `HUG` otherwise.
     */
    private fun resolveEffectiveComposeSizing(
        compose: LayoutNode,
        composeAxis: IrValue<SizingRule>,
        axis: SizingAxis,
        context: ValidationContext
    ): IrValue<SizingRule> {
        if (composeAxis != IrValue.Absent) {
            return composeAxis
        }
        // TODO: Built-in Material 3 full-width components (e.g. TopAppBar, Scaffold, HorizontalDivider) should emit explicit sizing in :compose handlers rather than special-casing component names in :diff (ADR-05).
        return if (axis.isPrimaryIn(context.parentDirection) && compose.constraints.weight is IrValue.Known) {
            IrValue.Known(SizingRule.FILL())
        } else {
            IrValue.Known(SizingRule.HUG)
        }
    }

    /**
     * Compares fixed dp measurements on both sides within [ValidationContext.toleranceDp],
     * skipping unresolved [IrValue.Unknown] measures or tokens (FR-08, NFR-07).
     */
    private fun compareFixedMeasures(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: SizingAxis,
        figmaRule: SizingRule.FIXED,
        composeRule: SizingRule.FIXED,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val mismatch = findDpMismatch(
            expected = figmaRule.measure.resolveDp(),
            actual = composeRule.measure.resolveDp(),
            context = context
        ) ?: return

        val expected = "FIXED(${formatDp(mismatch.expectedDp)})"
        val actual = "FIXED(${formatDp(mismatch.actualDp)})"
        diagnostics.add(
            LayoutDiagnostic(
                ruleId = axis.ruleId,
                severity = DiagnosticSeverity.ERROR,
                message = "Expected ${axis.label} size ${formatDp(mismatch.expectedDp)}, found ${formatDp(mismatch.actualDp)}.",
                expected = expected,
                actual = actual
            ).withNodes(figma, compose)
        )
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

        val weightComparison = compareKnown(figmaWeightValue, composeWeightValue)
        if (weightComparison != null) {
            val expectedWeight = weightComparison.figma
            val actualWeight = weightComparison.compose

            val valueCmp = compareKnown(expectedWeight.value, actualWeight.value)
            if (valueCmp != null && !isWithinWeightTolerance(valueCmp.figma, valueCmp.compose)) {
                val expected = formatDecimal(valueCmp.figma)
                val actual = formatDecimal(valueCmp.compose)
                diagnostics.add(
                    LayoutDiagnostic(
                        ruleId = LAYOUT_WEIGHT_MISMATCH,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Expected layout weight $expected, found $actual.",
                        expected = expected,
                        actual = actual
                    ).withNodes(figma, compose)
                )
            }

            val fillCmp = compareKnown(expectedWeight.fill, actualWeight.fill)
            if (fillCmp != null && fillCmp.figma != fillCmp.compose) {
                diagnostics.add(
                    LayoutDiagnostic(
                        ruleId = LAYOUT_WEIGHT_MISMATCH,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Expected layout weight fill=${fillCmp.figma}, found fill=${fillCmp.compose}.",
                        expected = "fill=${fillCmp.figma}",
                        actual = "fill=${fillCmp.compose}"
                    ).withNodes(figma, compose)
                )
            }
            return
        }

        val siblingCount = context.parentSiblingCount ?: return
        if (siblingCount <= 1 || figmaWeightValue !is IrValue.Known || composeWeightValue != IrValue.Absent) {
            return
        }

        val primaryAxis = primaryAxisFor(context.parentDirection) ?: return
        val explicitPrimarySizing = primaryAxis.select(compose).knownValue() as? SizingRule.FILL ?: return
        val fraction = explicitPrimarySizing.fraction.knownValue()
        if (fraction == null || fraction >= 1f) {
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
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        // TODO: Consider exposing aspectRatioTolerance as an optional CLI flag in [CLI-CORE] if real-world testing requires tuning.
        val (expected, actual) = compareKnown(figma.constraints.aspectRatio, compose.constraints.aspectRatio) ?: return
        if (expected.isFinite() && actual.isFinite() && abs(actual - expected) <= aspectRatioTolerance) {
            return
        }

        val expectedFormatted = formatDecimal(expected)
        val actualFormatted = formatDecimal(actual)
        diagnostics.add(
            LayoutDiagnostic(
                ruleId = ASPECT_RATIO_MISMATCH,
                severity = DiagnosticSeverity.ERROR,
                message = "Expected aspect ratio $expectedFormatted, found $actualFormatted.",
                expected = expectedFormatted,
                actual = actualFormatted
            ).withNodes(figma, compose)
        )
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

    private fun primaryAxisFor(parentDirection: IrValue<LayoutDirection>): SizingAxis? =
        when (parentDirection.knownValue()) {
            LayoutDirection.HORIZONTAL -> SizingAxis.HORIZONTAL
            LayoutDirection.VERTICAL -> SizingAxis.VERTICAL
            else -> null
        }

    private fun isKnownZero(axisOffset: IrValue<DimensionValue>): Boolean =
        axisOffset.knownValue()?.valueDp?.knownValue() == 0f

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

    private fun formatSizingRule(rule: SizingRule): String = when (rule) {
        is SizingRule.FILL -> {
            val fraction = rule.fraction.knownValue()
            if (fraction != null) "FILL(${formatDecimal(fraction)})" else "FILL"
        }
        SizingRule.HUG -> "HUG"
        is SizingRule.FIXED -> {
            val dp = rule.measure.knownValue()?.valueDp?.knownValue()
            if (dp != null) "FIXED(${formatDp(dp)})" else "FIXED"
        }
    }

    private enum class SizingAxis(
        val label: String,
        val ruleId: String,
        val primaryDirection: LayoutDirection
    ) {
        HORIZONTAL("horizontal", SIZING_HORIZONTAL_MISMATCH, LayoutDirection.HORIZONTAL),
        VERTICAL("vertical", SIZING_VERTICAL_MISMATCH, LayoutDirection.VERTICAL);

        fun select(node: LayoutNode): IrValue<SizingRule> = when (this) {
            HORIZONTAL -> node.constraints.horizontal
            VERTICAL -> node.constraints.vertical
        }

        fun isPrimaryIn(parentDirection: IrValue<LayoutDirection>): Boolean =
            parentDirection.knownValue() == primaryDirection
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
