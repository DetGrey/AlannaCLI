package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.formatDp
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit tests for [SizingConstraintRule] (Rule 3), covering `FILL`/`HUG`/`FIXED` constraints on
 * both axes, Compose `Absent` semantics (`weight` -> `FILL`, else implicit `HUG`), fixed dp
 * tolerances, `LayoutWeight` mismatches and multi-child unconditional `FILL` warnings,
 * `aspectRatio` tolerance, and `Modifier.offset` warnings (FR-07, FR-08, NFR-03, NFR-07).
 */
class SizingConstraintRuleTest {

    private val rule = SizingConstraintRule()
    private val defaultContext = ValidationContext()

    private fun figmaLeaf(
        constraints: SizingConstraints = SizingConstraints(),
        id: String = "3:10",
        name: String = "CardImage"
    ): LeafNode = LeafNode(
        kind = LeafKind.IMAGE,
        constraints = constraints,
        id = id,
        name = name
    )

    private fun composeLeaf(
        constraints: SizingConstraints = SizingConstraints(),
        line: Int = 25
    ): LeafNode = LeafNode(
        kind = LeafKind.IMAGE,
        constraints = constraints,
        sourceLocation = SourceLocation("Card.kt", line, 9)
    )

    /**
     * Verifies that SizingConstraintRule rejects negative and non-finite aspectRatioTolerance values.
     */
    @ParameterizedTest(name = "rejects invalid aspectRatioTolerance {0}")
    @ValueSource(floats = [-0.01f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY])
    fun `rejects negative or non-finite aspectRatioTolerance`(invalidTolerance: Float) {
        assertFailsWith<IllegalArgumentException> {
            SizingConstraintRule(aspectRatioTolerance = invalidTolerance)
        }
    }

    /**
     * Verifies that matching FILL, HUG, and FIXED rules on both axes produce no diagnostics.
     */
    @Test
    fun `accepts matching FILL HUG and FIXED sizing on both axes`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(48f))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(48f))
            )
        )
        val hugFigma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            )
        )
        val hugCompose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            )
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
        assertTrue(rule.evaluate(hugFigma, hugCompose, defaultContext).isEmpty())
    }

    /**
     * Verifies that Compose Absent sizing defaults to implicit HUG, matching Figma HUG while
     * detecting missing FILL or FIXED modifiers on the mismatched axis.
     */
    @Test
    fun `treats Compose Absent sizing as implicit HUG and catches missing FILL or FIXED`() {
        val figmaHug = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            )
        )
        val figmaFillAndFixed = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(40f))
            )
        )
        val composeOmitted = composeLeaf(SizingConstraints())

        assertTrue(rule.evaluate(figmaHug, composeOmitted, defaultContext).isEmpty())

        val diagnostics = rule.evaluate(figmaFillAndFixed, composeOmitted, defaultContext)
        assertEquals(2, diagnostics.size)
        assertEquals(SizingConstraintRule.SIZING_HORIZONTAL_MISMATCH, diagnostics[0].ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
        assertEquals("FILL", diagnostics[0].expected)
        assertEquals("HUG", diagnostics[0].actual)

        assertEquals(SizingConstraintRule.SIZING_VERTICAL_MISMATCH, diagnostics[1].ruleId)
        assertEquals("FIXED(40dp)", diagnostics[1].expected)
        assertEquals("HUG", diagnostics[1].actual)
    }

    /**
     * Verifies that axis sizing validation skips silently when either Figma or Compose is Unknown (NFR-07).
     */
    @Test
    fun `skips axis sizing validation when either side is Unknown`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Unknown("Figma sizing unavailable"),
                vertical = IrValue.Known(SizingRule.FILL())
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(100f)),
                vertical = IrValue.Unknown("Unreadable modifier chain")
            )
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * Verifies that FIXED dp dimensions respect configurable [ValidationContext.toleranceDp]
     * on horizontal and vertical axes (FR-07, FR-08).
     */
    @ParameterizedTest(name = "FIXED expected={0}dp actual={1}dp tol={2}dp -> expectError={3}")
    @CsvSource(
        "120.0, 120.0, 1.0, false",
        "120.0, 121.0, 1.0, false",
        "120.0, 119.0, 1.0, false",
        "120.0, 122.0, 1.0, true",
        "120.0, 120.5, 0.0, true"
    )
    fun `validates FIXED dp dimensions using configured toleranceDp`(
        expectedDp: Float,
        actualDp: Float,
        toleranceDp: Float,
        expectError: Boolean
    ) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(expectedDp))))
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(actualDp))))

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(toleranceDp = toleranceDp))

        if (expectError) {
            assertEquals(1, diagnostics.size)
            val finding = diagnostics.single()
            assertEquals(SizingConstraintRule.SIZING_HORIZONTAL_MISMATCH, finding.ruleId)
            assertEquals(DiagnosticSeverity.ERROR, finding.severity)
            assertEquals("FIXED(${formatDp(expectedDp)})", finding.expected)
            assertEquals("FIXED(${formatDp(actualDp)})", finding.actual)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that FIXED constraints backed by DimensionValue.TokenRef evaluate resolved dp
     * measurements and skip unresolved Unknown tokens cleanly.
     */
    @Test
    fun `resolves FIXED DimensionValue TokenRef and skips unresolved Unknown tokens`() {
        val figma = figmaLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(48f))))
        val resolvedCompose = composeLeaf(
            SizingConstraints(
                vertical = IrValue.Known(
                    SizingRule.FIXED(
                        IrValue.Known(DimensionValue.TokenRef("Dimens.buttonHeight", resolvedDp = IrValue.Known(36f)))
                    )
                )
            )
        )
        val unresolvedCompose = composeLeaf(
            SizingConstraints(
                vertical = IrValue.Known(
                    SizingRule.FIXED(
                        IrValue.Known(DimensionValue.TokenRef("Dimens.dynamic", resolvedDp = IrValue.Unknown("Dynamic")))
                    )
                )
            )
        )

        val mismatch = rule.evaluate(figma, resolvedCompose, defaultContext)
        assertEquals(1, mismatch.size)
        assertEquals(SizingConstraintRule.SIZING_VERTICAL_MISMATCH, mismatch.single().ruleId)
        assertEquals("FIXED(48dp)", mismatch.single().expected)
        assertEquals("FIXED(36dp)", mismatch.single().actual)

        assertTrue(rule.evaluate(figma, unresolvedCompose, defaultContext).isEmpty())
    }

    /**
     * Verifies that Modifier.weight on the enclosing container's primary axis satisfies Figma FILL
     * in both Row (HORIZONTAL) and Column (VERTICAL).
     */
    @Test
    fun `accepts Modifier weight on primary axis as satisfying Figma FILL in Row and Column`() {
        val figmaInRow = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val composeInRow = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Absent,
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val rowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        assertTrue(rule.evaluate(figmaInRow, composeInRow, rowContext).isEmpty())

        val figmaInColumn = figmaLeaf(
            SizingConstraints(
                vertical = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val composeInColumn = composeLeaf(
            SizingConstraints(
                vertical = IrValue.Absent,
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val columnContext = defaultContext.withParent(IrValue.Known(LayoutDirection.VERTICAL), siblingCount = 2)

        assertTrue(rule.evaluate(figmaInColumn, composeInColumn, columnContext).isEmpty())
    }

    /**
     * Verifies that Modifier.weight does not silently satisfy Figma FILL on the counter axis.
     */
    @Test
    fun `does not treat Modifier weight as satisfying counter-axis FILL`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Absent,
                vertical = IrValue.Absent,
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val rowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        val diagnostics = rule.evaluate(figma, compose, rowContext)
        // weight covers HORIZONTAL (giving HORIZONTAL mismatch against HUG) and leaves VERTICAL as HUG (giving VERTICAL mismatch against FILL)
        assertEquals(
            listOf(SizingConstraintRule.SIZING_HORIZONTAL_MISMATCH, SizingConstraintRule.SIZING_VERTICAL_MISMATCH),
            diagnostics.map { it.ruleId }
        )
    }

    /**
     * Verifies that differing layout weight values emit LAYOUT_WEIGHT_MISMATCH as ERROR.
     */
    @Test
    fun `emits LAYOUT_WEIGHT_MISMATCH ERROR when weight value disagrees`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                weight = IrValue.Known(LayoutWeight(IrValue.Known(2f), IrValue.Known(true)))
            )
        )
        val rowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        val diagnostics = rule.evaluate(figma, compose, rowContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SizingConstraintRule.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals("1", finding.expected)
        assertEquals("2", finding.actual)
    }

    /**
     * Verifies that weight(fill = false) against Figma FILL emits only LAYOUT_WEIGHT_MISMATCH ERROR
     * without duplicating a horizontal sizing error.
     */
    @Test
    fun `emits only LAYOUT_WEIGHT_MISMATCH ERROR without duplicate axis error when weight fill is false`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(false)))
            )
        )
        val rowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        val diagnostics = rule.evaluate(figma, compose, rowContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SizingConstraintRule.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals("fill=true", finding.expected)
        assertEquals("fill=false", finding.actual)
    }

    /**
     * Verifies that a single-child container using explicit FILL without Modifier.weight emits no warning.
     */
    @Test
    fun `accepts unconditional FILL without weight in single-child Row or Column`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val singleChildRowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 1)

        assertTrue(rule.evaluate(figma, compose, singleChildRowContext).isEmpty())
    }

    /**
     * Verifies that using unconditional FILL without Modifier.weight in a multi-child linear
     * container emits a LAYOUT_WEIGHT_MISMATCH WARNING.
     */
    @Test
    fun `warns with LAYOUT_WEIGHT_MISMATCH WARNING when multi-child Row uses unconditional FILL without weight`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val multiChildRowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        val diagnostics = rule.evaluate(figma, compose, multiChildRowContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SizingConstraintRule.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.WARNING, finding.severity)
        assertEquals("weight", finding.expected)
        assertEquals("FILL", finding.actual)
    }

    /**
     * Verifies that fractional fillMaxWidth(0.5f) in a multi-child Row does not emit the
     * unconditional-FILL weight warning.
     */
    @Test
    fun `does not warn when multi-child Row uses fractional fillMaxWidth`() {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(0.5f))))
        )
        val multiChildRowContext = defaultContext.withParent(IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        assertTrue(rule.evaluate(figma, compose, multiChildRowContext).isEmpty())
    }

    /**
     * Verifies that aspectRatio comparison respects configurable [SizingConstraintRule.aspectRatioTolerance].
     */
    @ParameterizedTest(name = "aspectRatio expected={0} actual={1} tol={2} -> expectError={3}")
    @CsvSource(
        "1.778, 1.78, 0.02, false",
        "1.778, 1.798, 0.02, false",
        "1.778, 1.333, 0.02, true",
        "1.50, 1.54, 0.05, false"
    )
    fun `validates aspectRatio within configured aspectRatioTolerance`(
        expectedRatio: Float,
        actualRatio: Float,
        tolerance: Float,
        expectError: Boolean
    ) {
        val figma = figmaLeaf(SizingConstraints(aspectRatio = IrValue.Known(expectedRatio)))
        val compose = composeLeaf(SizingConstraints(aspectRatio = IrValue.Known(actualRatio)))
        val configuredRule = SizingConstraintRule(aspectRatioTolerance = tolerance)

        val diagnostics = configuredRule.evaluate(figma, compose, defaultContext)

        if (expectError) {
            assertEquals(1, diagnostics.size)
            assertEquals(SizingConstraintRule.ASPECT_RATIO_MISMATCH, diagnostics.single().ruleId)
            assertEquals(DiagnosticSeverity.ERROR, diagnostics.single().severity)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that aspectRatio comparison skips silently when either side is Unknown or Absent.
     */
    @Test
    fun `skips aspectRatio when either side is Unknown or Absent`() {
        val figmaKnown = figmaLeaf(SizingConstraints(aspectRatio = IrValue.Known(1.5f)))
        val composeAbsent = composeLeaf(SizingConstraints(aspectRatio = IrValue.Absent))
        val composeUnknown = composeLeaf(SizingConstraints(aspectRatio = IrValue.Unknown("Unreadable ratio")))

        assertTrue(rule.evaluate(figmaKnown, composeAbsent, defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaKnown, composeUnknown, defaultContext).isEmpty())
    }

    /**
     * Verifies that static non-zero positive, negative, and token offsets emit HARDCODED_OFFSET_WARNING (FR-07).
     */
    @Test
    fun `emits HARDCODED_OFFSET_WARNING for static non-zero positive negative and token offsets`() {
        val figma = figmaLeaf(id = "7:8", name = "FloatingBadge")
        val literalCompose = composeLeaf(
            SizingConstraints(
                offset = IrValue.Known(
                    LayoutOffset(
                        x = IrValue.Known(DimensionValue.Literal(12f)),
                        y = IrValue.Known(DimensionValue.Literal(-4f))
                    )
                )
            )
        )
        val tokenCompose = composeLeaf(
            SizingConstraints(
                offset = IrValue.Known(
                    LayoutOffset(
                        x = IrValue.Known(DimensionValue.TokenRef("Dimens.nudge")),
                        y = IrValue.Known(DimensionValue.Literal(0f))
                    )
                )
            )
        )

        val literalWarnings = rule.evaluate(figma, literalCompose, defaultContext)
        assertEquals(1, literalWarnings.size)
        assertEquals(SizingConstraintRule.HARDCODED_OFFSET_WARNING, literalWarnings.single().ruleId)
        assertEquals(DiagnosticSeverity.WARNING, literalWarnings.single().severity)
        assertEquals("x=12dp, y=-4dp", literalWarnings.single().actual)
        assertEquals("7:8", literalWarnings.single().figmaNodeId)

        val tokenWarnings = rule.evaluate(figma, tokenCompose, defaultContext)
        assertEquals(1, tokenWarnings.size)
        assertEquals("x=Dimens.nudge, y=0dp", tokenWarnings.single().actual)
    }

    /**
     * Verifies that zero no-op offsets and dynamic lambda Unknown offsets do not emit HARDCODED_OFFSET_WARNING.
     */
    @Test
    fun `skips offset warning for zero offset and dynamic lambda Unknown offset`() {
        val figma = figmaLeaf()
        val zeroOffsetCompose = composeLeaf(
            SizingConstraints(
                offset = IrValue.Known(
                    LayoutOffset(
                        x = IrValue.Known(DimensionValue.Literal(0f)),
                        y = IrValue.Known(DimensionValue.Literal(0f))
                    )
                )
            )
        )
        val lambdaOffsetCompose = composeLeaf(
            SizingConstraints(offset = IrValue.Unknown("Dynamic lambda offset"))
        )

        assertTrue(rule.evaluate(figma, zeroOffsetCompose, defaultContext).isEmpty())
        assertTrue(rule.evaluate(figma, lambdaOffsetCompose, defaultContext).isEmpty())
    }

    /**
     * Verifies end-to-end traversal through ConformanceDiffEngine forwarding parentSiblingCount so
     * multi-child unconditional FILL triggers a WARNING while valid weight sizing passes cleanly.
     */
    @Test
    fun `evaluates multi-child Row weight and nested sizing end-to-end in ConformanceDiffEngine`() {
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:1",
            name = "Toolbar",
            children = listOf(
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(16f),
                    id = "1:2",
                    name = "TitleLabel",
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL()),
                        weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
                    )
                ),
                LeafNode(
                    kind = LeafKind.ICON,
                    id = "1:3",
                    name = "CloseIcon",
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                        vertical = IrValue.Known(SizingRule.FIXED(24f))
                    )
                )
            )
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row",
            sourceLocation = SourceLocation("Toolbar.kt", 10, 5),
            children = listOf(
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(16f),
                    sourceLocation = SourceLocation("Toolbar.kt", 11, 9),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL())
                    )
                ),
                LeafNode(
                    kind = LeafKind.ICON,
                    sourceLocation = SourceLocation("Toolbar.kt", 12, 9),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                        vertical = IrValue.Known(SizingRule.FIXED(24f))
                    )
                )
            )
        )

        val engine = ConformanceDiffEngine(CompositeRuleEngine(SizingConstraintRule()))
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SizingConstraintRule.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.WARNING, finding.severity)
        assertEquals("1:2", finding.figmaNodeId)
        assertEquals("TitleLabel", finding.figmaNodeName)
        assertEquals(SourceLocation("Toolbar.kt", 11, 9), finding.sourceLocation)
    }

    /**
     * Verifies that root FIXED viewport sizing accepts Compose FILL and omitted axis sizing,
     * while explicit Compose FIXED(200dp) or HUG at root and Absent sizing inside non-root containers
     * still report SIZING_HORIZONTAL_MISMATCH.
     */
    @ParameterizedTest(name = "root viewport parent={0}, composeH={1} -> mismatches={2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "true  | FILL      | 0",
            "true  | ABSENT    | 0",
            "true  | HUG       | 1",
            "true  | FIXED_200 | 1",
            "false | ABSENT    | 1"
        ]
    )
    fun `allows root FILL or Absent against Figma FIXED viewport while rejecting mismatches`(
        isRoot: Boolean,
        composeSizingKind: String,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:2",
            name = "ScreenRoot",
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(390f)))
        )
        val composeH: IrValue<SizingRule> = when (composeSizingKind) {
            "FILL" -> IrValue.Known(SizingRule.FILL())
            "ABSENT" -> IrValue.Absent
            "HUG" -> IrValue.Known(SizingRule.HUG)
            "FIXED_200" -> IrValue.Known(SizingRule.FIXED(200f))
            else -> error("Unknown sizing kind: $composeSizingKind")
        }
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            constraints = SizingConstraints(horizontal = composeH)
        )
        val context = if (isRoot) defaultContext else defaultContext.withParent(IrValue.Known(LayoutDirection.VERTICAL))

        val diagnostics = rule.evaluate(figma, compose, context)
            .filter { it.ruleId == SizingConstraintRule.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, diagnostics.size)
    }

    /**
     * Verifies that a Figma HUG artboard conforms to a full-viewport Compose root (FILL on both
     * axes, e.g. Scaffold) without sizing errors, while partial-FILL isolated component roots,
     * explicit FIXED roots, and non-root containers still report mismatches (RC-20).
     */
    @ParameterizedTest(name = "figma HUG root={0}, compose=({1}, {2}) -> mismatches={3}")
    @CsvSource(
        delimiter = '|',
        value = [
            "true  | FILL      | FILL      | 0",
            "true  | FILL      | ABSENT    | 1",
            "true  | FILL      | HUG       | 1",
            "true  | FIXED_200 | FIXED_200 | 2",
            "false | FILL      | FILL      | 2"
        ]
    )
    fun `allows Figma HUG root only against full-viewport Compose root`(
        isRoot: Boolean,
        composeHKind: String,
        composeVKind: String,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:231",
            name = "Planning",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            )
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold",
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            constraints = SizingConstraints(
                horizontal = parseSizingRule(composeHKind),
                vertical = parseSizingRule(composeVKind)
            )
        )
        val context = if (isRoot) defaultContext else defaultContext.withParent(IrValue.Known(LayoutDirection.VERTICAL))

        val diagnostics = rule.evaluate(figma, compose, context).filter {
            it.ruleId == SizingConstraintRule.SIZING_HORIZONTAL_MISMATCH ||
                it.ruleId == SizingConstraintRule.SIZING_VERTICAL_MISMATCH
        }

        assertEquals(expectedMismatches, diagnostics.size)
    }

    /**
     * Parses a test sizing specifier string into its corresponding [IrValue] [SizingRule].
     *
     * @param kind Test fixture sizing token name.
     * @return Corresponding [IrValue] sizing rule.
     */
    private fun parseSizingRule(kind: String): IrValue<SizingRule> = when (kind) {
        "FILL" -> IrValue.Known(SizingRule.FILL())
        "ABSENT" -> IrValue.Absent
        "HUG" -> IrValue.Known(SizingRule.HUG)
        "FIXED_200" -> IrValue.Known(SizingRule.FIXED(200f))
        else -> error("Unknown sizing kind: $kind")
    }
}
