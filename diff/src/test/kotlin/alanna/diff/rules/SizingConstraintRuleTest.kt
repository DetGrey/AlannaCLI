package alanna.diff.rules

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.PairScope
import alanna.diff.shared.ParentScope
import alanna.diff.shared.RuleIds
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.formatDp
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

    /** Compares conditional fixed dimensions using the same tolerance as a single known dimension. */
    @ParameterizedTest
    @CsvSource("24.5,", "28,", "25, 'FIXED(24dp or 28dp)'", "30, 'FIXED(24dp or 28dp)'")
    fun `reports conditional height only when all candidates differ`(expected: Float, actual: String?) {
        val figma = figmaLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(expected))))
        val alternatives = SizingRule.FIXED(IrValue.Unknown(), setOf(28f, 24f))
        val compose = composeLeaf(SizingConstraints(vertical = IrValue.Known(alternatives)))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /**
     * A fixed design height is reported only when it lies outside the Compose height bounds, e.g.
     * a 40dp design button against `Modifier.heightIn(min = 48.dp)`.
     */
    @ParameterizedTest(name = "design {0}dp vs min={1}, max={2} -> {3}")
    @CsvSource(
        "40, 48, , 'HUG(min 48dp)'",
        "40, 40, , ",
        "40.5, 40, , ",
        "52, 48, , ",
        "64, , 56, 'HUG(max 56dp)'",
        "60, 40, 56, 'HUG(min 40dp, max 56dp)'"
    )
    fun `reports a fixed design height outside the height bounds`(
        designDp: Float,
        minDp: Float?,
        maxDp: Float?,
        actual: String?
    ) {
        val figma = figmaLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(designDp))))
        val compose = composeLeaf(
            SizingConstraints(
                vertical = IrValue.Known(SizingRule.HUG),
                minHeight = minDp?.let { IrValue.Known(DimensionValue.Literal(it)) } ?: IrValue.Absent,
                maxHeight = maxDp?.let { IrValue.Known(DimensionValue.Literal(it)) } ?: IrValue.Absent
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /**
     * An unreadable bound, such as `heightIn(min = minHeight())`, or a theme token without a value
     * skips the height comparison.
     */
    @ParameterizedTest(name = "unresolved token={0}")
    @ValueSource(booleans = [false, true])
    fun `skips the height when a bound is unknown`(isToken: Boolean) {
        val bound: IrValue<DimensionValue> = if (isToken) IrValue.Known(DimensionValue.TokenRef("touchTarget")) else IrValue.Unknown()
        val figma = figmaLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(40f))))
        val compose = composeLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.HUG), minHeight = bound))

        assertEquals(emptyList(), rule.evaluate(figma, compose, defaultContext))
    }

    /**
     * Inside its height bounds a button is compared on the height computed from its content: 8dp
     * padding and a 20sp label give 40dp, so a 44dp design button is reported and a 40dp one is not.
     */
    @ParameterizedTest(name = "design {0}dp -> {1}")
    @CsvSource("44, 'HUG(40dp)'", "40, ")
    fun `compares a fixed design height inside the bounds with the content height`(designDp: Float, actual: String?) {
        val figma = designButton(IrValue.Known(SizingRule.FIXED(designDp)), lineHeightSp = 20f)
        val compose = composeButton(touchTarget = IrValue.Absent)
        val context = ValidationContext(
            run = RunScope(matchHints = designHints(labelHeightDp = 20f)),
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        )

        val diagnostics = rule.evaluate(figma, compose, context)

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /** A design label on two lines leaves the content height unknown, so the height is not compared. */
    @Test
    fun `does not compare the content height when a design text wraps`() {
        val figma = designButton(IrValue.Known(SizingRule.FIXED(44f)), lineHeightSp = 20f)
        val context = ValidationContext(
            run = RunScope(matchHints = designHints(labelHeightDp = 40f)),
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        )

        rule.evaluate(figma, composeButton(touchTarget = IrValue.Absent), context)

        assertEquals(listOf("vertical sizing"), context.run.notCompared.values().map { it.property })
    }

    /**
     * A row holding a `TextButton` with a 48dp touch target takes up 48dp, so it is reported against a
     * 40dp design row. Without a taller touch target the hugging row is not compared on height.
     */
    @ParameterizedTest(name = "touch target {0} -> {1}")
    @CsvSource("48, 'HUG(48dp)'", "40, ")
    fun `compares a hugging row with the height its touch targets add`(touchTargetDp: Float, actual: String?) {
        val designRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "row",
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)),
            children = listOf(designButton(IrValue.Known(SizingRule.FIXED(40f)), lineHeightSp = 16f))
        )
        val composeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            sourceLocation = SourceLocation("Header.kt", 12, 9),
            children = listOf(composeButton(touchTarget = IrValue.Known(touchTargetDp)))
        )
        val hints = LayoutMatchHints(
            designBounds = designHints(labelHeightDp = 16f).designBounds + ("row" to DesignBounds(0f, 0f, 320f, 40f))
        )

        val diagnostics = rule.evaluate(designRow, composeRow, ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    private fun designButton(height: IrValue<SizingRule>, lineHeightSp: Float) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        id = "button",
        constraints = SizingConstraints(vertical = height),
        children = listOf(
            TextNode(text = "Add", fontSizeSp = IrValue.Known(16f), lineHeightSp = IrValue.Known(lineHeightSp), id = "label")
        )
    )

    private fun designHints(labelHeightDp: Float) =
        LayoutMatchHints(designBounds = mapOf("label" to DesignBounds(0f, 0f, 40f, labelHeightDp)))

    private fun composeButton(touchTarget: IrValue<Float>) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        name = "Button",
        padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 8f)),
        constraints = SizingConstraints(
            minHeight = IrValue.Known(DimensionValue.Literal(40f)),
            minimumInteractiveSizeDp = touchTarget
        ),
        sourceLocation = SourceLocation("Header.kt", 14, 13),
        children = listOf(TextNode(text = "Add", fontSizeSp = IrValue.Known(16f), lineHeightSp = IrValue.Known(20f)))
    )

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

    /** `offset(x = -Overlap * index)` is calculated when the app runs. A written value on the other axis still counts. */
    @ParameterizedTest(name = "x is calculated, y={0}dp -> {1} warnings")
    @CsvSource("0, 0", "4, 1")
    fun `skips the offset warning for a calculated axis`(yDp: Float, warnings: Int) {
        val offset = LayoutOffset(x = IrValue.Unknown("Calculated offset"), y = IrValue.Known(DimensionValue.Literal(yDp)))
        val compose = composeLeaf(SizingConstraints(offset = IrValue.Known(offset)))

        assertEquals(warnings, rule.evaluate(figmaLeaf(), compose, defaultContext).size)
    }

    /** A weighted text field can be filled or empty, but takes the free width either way. */
    @ParameterizedTest(name = "weight in every alternative={0} -> {1} findings")
    @CsvSource("true, 0", "false, 1")
    fun `recognizes full width in a row with a weighted child in every alternative`(always: Boolean, findings: Int) {
        val design = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val weighted = composeLeaf(SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))))
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(weighted)), ChoiceBranch(listOf(if (always) weighted else composeLeaf()))))
        val row = design.copy(role = ContainerRole.LAYOUT, constraints = SizingConstraints(), children = listOf(weighted, choice))
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = 320f))

        assertEquals(findings, rule.evaluate(design, row, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /** Row weights determine the width only when the children must fill a finite allocation. */
    @ParameterizedTest
    @CsvSource("true, true, false, 0", "false, true, false, 1", "true, false, false, 1", "true, true, true, 1")
    fun `recognizes full width in rows with filling weighted children`(bounded: Boolean, fill: Boolean, scrollable: Boolean, findings: Int) {
        val expected = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val weighted = composeLeaf(SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(fill)))))
        val actual = expected.copy(
            name = "Row", role = ContainerRole.LAYOUT, constraints = SizingConstraints(), children = listOf(weighted), scroll = if (scrollable) ScrollBehavior() else null
        )
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = if (bounded) 320f else null))

        assertEquals(findings, rule.evaluate(expected, actual, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /** Resolves a full-width list item to the available dp and preserves a real width difference. */
    @ParameterizedTest
    @CsvSource("358, 0", "300, 1")
    fun `compares a fixed design width to the available list item width`(designWidth: Float, findings: Int) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidth))))
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = 358f, isVerticalLazyList = true))

        assertEquals(findings, rule.evaluate(figma, compose, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }
    /**
     * Verifies that raw Figma vector icon glyphs accept standard Compose icon boxes within the
     * bounding-box range and flag boxes that are clearly too small or too large.
     */
    @ParameterizedTest(name = "vector icon ({0}x{1}) in Compose box {2}dp -> {3} mismatches")
    @CsvSource(
        "13.33, 13.33, 16, 0",
        "6.67, 3.33, 16, 0",
        "18.0, 18.0, 24, 0",
        "13.33, 13.33, 32, 1",
        "13.33, 13.33, 8, 1",
        "6.67, 3.33, 24, 1"
    )
    fun `validates raw vector icon against standard Compose box bounds`(
        designWidth: Float,
        designHeight: Float,
        composeBoxDp: Float,
        findings: Int
    ) {
        val fixedSlot = IrValue.Known(SizingRule.FIXED(composeBoxDp))
        val icon = LeafNode(
            kind = LeafKind.ICON,
            sourceLocation = SourceLocation("Screen.kt", 6, 5),
            constraints = SizingConstraints(horizontal = fixedSlot, vertical = fixedSlot)
        )
        // A raw Figma vector carries its own glyph size, not the Compose box size.
        val design = icon.copy(
            id = "vector",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(designWidth)),
                vertical = IrValue.Known(SizingRule.FIXED(designHeight))
            )
        )
        val context = ValidationContext(
            run = RunScope(
                matchHints = LayoutMatchHints(
                    designSections = mapOf(
                        "vector" to DesignSectionHints(
                            verticalBounds = null,
                            isUndecoratedFrame = false,
                            widthDp = designWidth,
                            heightDp = designHeight,
                            isVectorDrawing = true
                        )
                    )
                )
            )
        )

        assertEquals(findings, rule.evaluate(design, icon, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /**
     * Verifies that a 24dp Compose icon box passes for a 15dp Figma vector glyph and flags a tiny
     * 6.67dp glyph.
     */
    @ParameterizedTest(name = "24dp Compose icon vs ({0}x{1}) vector -> {2} mismatches")
    @CsvSource("15.0, 15.0, 0", "6.67, 3.33, 1")
    fun `validates 24dp icon box against a vector glyph`(
        designWidth: Float,
        designHeight: Float,
        findings: Int
    ) {
        val composeSize: IrValue<SizingRule> = IrValue.Known(SizingRule.FIXED(ICON_BOX_DP))
        val icon = LeafNode(
            kind = LeafKind.ICON,
            sourceLocation = SourceLocation("AddButton.kt", 47, 13),
            constraints = SizingConstraints(horizontal = composeSize, vertical = composeSize)
        )
        val design = icon.copy(
            id = "vector-unsized",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(designWidth)),
                vertical = IrValue.Known(SizingRule.FIXED(designHeight))
            )
        )
        val context = ValidationContext(
            run = RunScope(
                matchHints = LayoutMatchHints(
                    designSections = mapOf(
                        "vector-unsized" to DesignSectionHints(
                            verticalBounds = null,
                            isUndecoratedFrame = false,
                            widthDp = designWidth,
                            heightDp = designHeight,
                            isVectorDrawing = true
                        )
                    )
                )
            )
        )

        assertEquals(findings, rule.evaluate(design, icon, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }
    /**
     * Verifies that a Figma icon leaf that took over its icon frame size (for example a 20dp
     * `Icon/info` frame around a 16.67dp glyph) is compared exactly with the Compose icon box,
     * while a size smaller than the glyph keeps the glyph range.
     */
    @ParameterizedTest(name = "icon box {0}dp around {1}dp glyph vs Compose {2}dp -> {3} mismatches")
    @CsvSource(
        "20, 16.67, 24, 1",
        "20, 16.67, 20, 0",
        "1, 6.67, 16, 0"
    )
    fun `compares an icon frame size exactly with the Compose icon box`(
        boxDp: Float,
        glyphDp: Float,
        composeBoxDp: Float,
        findings: Int
    ) {
        val icon = LeafNode(
            kind = LeafKind.ICON,
            sourceLocation = SourceLocation("Note.kt", 34, 9),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(composeBoxDp)),
                vertical = IrValue.Known(SizingRule.FIXED(composeBoxDp))
            )
        )
        val design = icon.copy(
            id = "framed-vector",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(boxDp)),
                vertical = IrValue.Known(SizingRule.FIXED(boxDp))
            )
        )
        val context = ValidationContext(
            run = RunScope(
                matchHints = LayoutMatchHints(
                    designSections = mapOf(
                        "framed-vector" to DesignSectionHints(
                            verticalBounds = null,
                            isUndecoratedFrame = false,
                            widthDp = glyphDp,
                            heightDp = glyphDp,
                            isVectorDrawing = true
                        )
                    )
                )
            )
        )

        assertEquals(findings, rule.evaluate(design, icon, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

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
        assertEquals(RuleIds.SIZING_HORIZONTAL_MISMATCH, diagnostics[0].ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
        assertEquals("FILL", diagnostics[0].expected)
        assertEquals("HUG", diagnostics[0].actual)

        assertEquals(RuleIds.SIZING_VERTICAL_MISMATCH, diagnostics[1].ruleId)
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
     * Verifies that FIXED dp dimensions respect configurable `ValidationContext.toleranceDp`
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

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(run = RunScope(toleranceDp = toleranceDp)))

        if (expectError) {
            assertEquals(1, diagnostics.size)
            val finding = diagnostics.single()
            assertEquals(RuleIds.SIZING_HORIZONTAL_MISMATCH, finding.ruleId)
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
        assertEquals(RuleIds.SIZING_VERTICAL_MISMATCH, mismatch.single().ruleId)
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
            listOf(RuleIds.SIZING_HORIZONTAL_MISMATCH, RuleIds.SIZING_VERTICAL_MISMATCH),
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
        assertEquals(RuleIds.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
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
        assertEquals(RuleIds.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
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
        assertEquals(RuleIds.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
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
     * Verifies that a part of the width is reported against a design layer that fills it, also for the only
     * child of a `Row`. A full or an unreadable part, and a child that shares the row, are not reported.
     */
    @ParameterizedTest(name = "{0} with {1} sibling(s), fraction {2} -> {3}")
    @CsvSource(
        "VERTICAL, 2, 0.5, FILL(0.5)",
        "HORIZONTAL, 1, 0.5, FILL(0.5)",
        "HORIZONTAL, 2, 0.5, ",
        "VERTICAL, 2, 1.0, ",
        "VERTICAL, 2, , "
    )
    fun `reports a partial fill against a full design width`(
        parentDirection: LayoutDirection,
        siblingCount: Int,
        fraction: Float?,
        actual: String?
    ) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val knownFraction = fraction?.let { IrValue.Known(it) } ?: IrValue.Unknown("Runtime fraction")
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(knownFraction))))
        val context = defaultContext.withParent(IrValue.Known(parentDirection), siblingCount = siblingCount)

        assertEquals(listOfNotNull(actual), rule.evaluate(figma, compose, context).map { it.actual })
    }

    /**
     * Verifies that a partial fill is not reported when a minimum width can make the node wider.
     */
    @Test
    fun `accepts a partial fill with a minimum width`() {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(0.5f))),
                minWidth = IrValue.Known(DimensionValue.Literal(280f))
            )
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * Verifies that a partial fill is accepted when it is as wide as the design layer, e.g. half of 390dp for a
     * layer that fills a 195dp wide frame, and reported when it is not.
     */
    @ParameterizedTest(name = "{0}dp design layer -> reported={1}")
    @CsvSource("195, false", "390, true")
    fun `compares a partial fill with the measured design width`(designWidthDp: Float, reported: Boolean) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())), id = "part")
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(0.5f)))))
        val context = ValidationContext(
            run = RunScope(matchHints = LayoutMatchHints(designBounds = mapOf("part" to DesignBounds(0f, 0f, designWidthDp, 40f)))),
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.VERTICAL), siblingCount = 1, composeMaxWidthDp = 390f)
        )

        assertEquals(reported, rule.evaluate(figma, compose, context).isNotEmpty())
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
            assertEquals(RuleIds.ASPECT_RATIO_MISMATCH, diagnostics.single().ruleId)
            assertEquals(DiagnosticSeverity.ERROR, diagnostics.single().severity)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * `Modifier.fillMaxWidth().aspectRatio(ratio)` gives the height from the ratio, so the ratio is compared with the
     * measured design layer and the height is not reported as `HUG`.
     */
    @ParameterizedTest(name = "design {0} x {1}dp vs ratio {2} -> {3}")
    @CsvSource(
        "252, 168, 1.5, ",
        "358, 90, 4.0, ",
        "252, 168, 1.0, ASPECT_RATIO_MISMATCH",
        "168, 252, 1.5, ASPECT_RATIO_MISMATCH"
    )
    fun `compares a height given by the aspect ratio with the measured design`(
        widthDp: Float,
        heightDp: Float,
        ratio: Float,
        finding: String?
    ) {
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(heightDp))
            ),
            id = "map"
        )
        val compose = composeLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), aspectRatio = IrValue.Known(ratio))
        )

        val diagnostics = rule.evaluate(figma, compose, measuredContext(widthDp, heightDp))

        assertEquals(listOfNotNull(finding), diagnostics.map { it.ruleId })
    }

    /** A weight sets the width in a `Row`, so the ratio only decides the height. */
    @Test
    fun `compares the width given by a weight and the height given by the aspect ratio`() {
        val figma = figmaLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(80f)), vertical = IrValue.Known(SizingRule.FIXED(80f))),
            id = "map"
        )
        val weight = LayoutWeight(IrValue.Known(1f), IrValue.Known(true))
        val compose = composeLeaf(SizingConstraints(weight = IrValue.Known(weight), aspectRatio = IrValue.Known(1f)))
        val row = ParentScope(direction = IrValue.Known(LayoutDirection.HORIZONTAL), siblingCount = 2)

        val diagnostics = rule.evaluate(figma, compose, defaultContext.copy(parent = row))

        assertEquals(listOf("SIZING_HORIZONTAL_MISMATCH"), diagnostics.map { it.ruleId })
    }

    /** `Modifier.aspectRatio(1f)` alone takes the space from its parent, like a design layer that fills its grid cell. */
    @Test
    fun `accepts an aspect ratio without a size for a filling design layer`() {
        val figma = figmaLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.FIXED(186f))),
            id = "map"
        )
        val context = measuredContext(186f, 186f)

        val diagnostics = rule.evaluate(figma, composeLeaf(SizingConstraints(aspectRatio = IrValue.Known(1f))), context)

        assertEquals(0 to 0, diagnostics.size to context.run.notCompared.values().size)
    }

    /** With only a ratio in the code, a fixed design size cannot be checked and is recorded instead of reported. */
    @Test
    fun `records the sizes when the code only sets an aspect ratio`() {
        val fixed = IrValue.Known(SizingRule.FIXED(50f))
        val figma = figmaLeaf(SizingConstraints(horizontal = fixed, vertical = fixed))
        val context = ValidationContext()

        val diagnostics = rule.evaluate(figma, composeLeaf(SizingConstraints(aspectRatio = IrValue.Known(1f))), context)

        assertEquals(0 to 2, diagnostics.size to context.run.notCompared.values().size)
    }

    /** An unreadable ratio still decides the height, so neither the height nor the ratio is reported. */
    @Test
    fun `does not report a height given by an unreadable aspect ratio`() {
        val figma = figmaLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.FIXED(168f))),
            id = "map"
        )
        val compose = composeLeaf(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), aspectRatio = IrValue.Unknown("Unreadable ratio"))
        )

        assertTrue(rule.evaluate(figma, compose, measuredContext(252f, 168f)).isEmpty())
    }

    /** Builds a context where the design layer `map` measures [widthDp] x [heightDp]. */
    private fun measuredContext(widthDp: Float, heightDp: Float) = ValidationContext(
        run = RunScope(matchHints = LayoutMatchHints(designBounds = mapOf("map" to DesignBounds(0f, 0f, widthDp, heightDp))))
    )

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
        assertEquals(RuleIds.HARDCODED_OFFSET_WARNING, literalWarnings.single().ruleId)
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
            name = "Row", role = ContainerRole.LAYOUT,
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
        assertEquals(RuleIds.LAYOUT_WEIGHT_MISMATCH, finding.ruleId)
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
            .filter { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, diagnostics.size)
    }

    /**
     * Verifies that a Figma HUG artboard conforms to a full-viewport Compose root (FILL on both
     * axes, e.g. Scaffold) without sizing errors, while partial-FILL isolated component roots,
     * explicit FIXED roots, and non-root containers still report mismatches.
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
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            constraints = SizingConstraints(
                horizontal = parseSizingRule(composeHKind),
                vertical = parseSizingRule(composeVKind)
            )
        )
        val context = if (isRoot) defaultContext else defaultContext.withParent(IrValue.Known(LayoutDirection.VERTICAL))

        val diagnostics = rule.evaluate(figma, compose, context).filter {
            it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH ||
                it.ruleId == RuleIds.SIZING_VERTICAL_MISMATCH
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

    /**
     * Verifies scrollable viewport sizing conformance: full FILL scrollable/lazy containers accept
     * Figma HUG on the scroll axis and root-matching FIXED on the cross-axis, while narrower fixed
     * widths, fixed scroll-axis lengths, fractional fills, and non-scrollable containers fail.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "vertical lazy container matches FIXED(390) x HUG | VERTICAL | true | FILL_FULL | FILL_FULL | FIXED_390 | HUG | 0",
            "horizontal lazy container matches HUG x FIXED(844) | HORIZONTAL | true | FILL_FULL | FILL_FULL | HUG | FIXED_844 | 0",
            "rejects narrower FIXED(200) cross-axis on vertical lazy | VERTICAL | true | FILL_FULL | FILL_FULL | FIXED_200 | HUG | 1",
            "rejects fractional FILL(0.5) on lazy cross-axis | VERTICAL | true | FILL_HALF | FILL_FULL | FIXED_390 | HUG | 1",
            "rejects FIXED scroll-axis against FILL | VERTICAL | true | FILL_FULL | FILL_FULL | FIXED_390 | FIXED_400 | 1",
            "rejects non-scrollable Column against FIXED(390) x HUG | VERTICAL | false | FILL_FULL | FILL_FULL | FIXED_390 | HUG | 2",
            "rejects Compose FIXED(200) against FIXED(390) on lazy | VERTICAL | true | FIXED_200 | FILL_FULL | FIXED_390 | HUG | 1"
        ]
    )
    fun `evaluates scrollable viewport sizing against root viewport bounds`(
        scenario: String,
        direction: LayoutDirection,
        isScrollable: Boolean,
        composeHKind: String,
        composeVKind: String,
        figmaHKind: String,
        figmaVKind: String,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(direction),
            id = "main:1",
            name = "Main",
            constraints = SizingConstraints(
                horizontal = parseViewportSizingRule(figmaHKind),
                vertical = parseViewportSizingRule(figmaVKind)
            )
        )
        val compose = ContainerNode(
            direction = IrValue.Known(direction),
            name = if (isScrollable) "LazyColumn" else "Column",
            role = if (isScrollable) ContainerRole.LAZY_LIST else ContainerRole.LAYOUT,
            scroll = if (isScrollable) ScrollBehavior() else null,
            sourceLocation = SourceLocation("Screen.kt", 12, 5),
            constraints = SizingConstraints(
                horizontal = parseViewportSizingRule(composeHKind),
                vertical = parseViewportSizingRule(composeVKind)
            )
        )
        val context = ValidationContext(run = RunScope(rootWidthDp = 390f, rootHeightDp = 844f))
            .withParent(IrValue.Known(LayoutDirection.VERTICAL))

        val diagnostics = rule.evaluate(figma, compose, context).filter {
            it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH ||
                it.ruleId == RuleIds.SIZING_VERTICAL_MISMATCH
        }

        assertEquals(expectedMismatches, diagnostics.size, scenario)
    }

    /**
     * Resolves parameterized sizing rule labels used in scrollable viewport tests.
     *
     * @param kind Symbolic sizing token from the CSV table.
     * @return Corresponding [IrValue] sizing rule.
     */
    private fun parseViewportSizingRule(kind: String): IrValue<SizingRule> = when (kind) {
        "FILL_FULL" -> IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
        "FILL_HALF" -> IrValue.Known(SizingRule.FILL(IrValue.Known(0.5f)))
        "HUG" -> IrValue.Known(SizingRule.HUG)
        "FIXED_200" -> IrValue.Known(SizingRule.FIXED(200f))
        "FIXED_390" -> IrValue.Known(SizingRule.FIXED(390f))
        "FIXED_400" -> IrValue.Known(SizingRule.FIXED(400f))
        "FIXED_844" -> IrValue.Known(SizingRule.FIXED(844f))
        else -> error("Unknown viewport sizing kind: $kind")
    }

    /**
     * Verifies that a weighted Compose child with omitted horizontal sizing (resolved to `FILL`)
     * matches Figma `HUG` when the parent Figma container uses `SPACE_BETWEEN`, while still failing
     * when the parent uses `START`.
     */
    @ParameterizedTest(name = "weighted child in {0} parent -> {1} horizontal mismatches")
    @CsvSource("SPACE_BETWEEN, 0", "START, 1")
    fun `allows weighted child to match Figma HUG inside SPACE_BETWEEN parent`(
        parentPrimary: PrimaryAlignment,
        expectedMismatches: Int
    ) {
        val figma = TextNode(
            text = "Deals",
            fontSizeSp = IrValue.Known(14f),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        )
        val compose = TextNode(
            text = "Deals",
            fontSizeSp = IrValue.Known(14f),
            constraints = SizingConstraints(
                horizontal = IrValue.Absent,
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val context = ValidationContext().withParent(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            parentFigmaPrimaryAlignment = IrValue.Known(parentPrimary)
        )

        val mismatches = rule.evaluate(figma, compose, context)
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that undecorated `HUG` Compose containers (a `Column` or `Box` stretched by a `FILL` child,
     * a `START`-aligned `Row`, and a `START`-aligned `Text`) match Figma `FILL` horizontally,
     * whereas a decorated container still reports a sizing mismatch.
     */
    @ParameterizedTest(name = "{0} -> {1} horizontal mismatches")
    @CsvSource(
        "UNDECORATED_COLUMN_WITH_FILL_CHILD, 0",
        "UNDECORATED_COLUMN_WITH_UNKNOWN_CHILD, 0",
        "UNDECORATED_STACK_WRAPPING_START_TEXT, 0",
        "UNDECORATED_STACK_WITH_FILL_TEXT, 0",
        "UNDECORATED_STACK_WITH_CENTERED_TEXT, 1",
        "UNDECORATED_START_ROW, 0",
        "UNDECORATED_START_TEXT, 0",
        "DECORATED_COLUMN_WITH_FILL_CHILD, 1"
    )
    fun `accepts implicit horizontal FILL on undecorated Compose nodes and rejects decorated ones`(
        scenario: String,
        expectedMismatches: Int
    ) {
        val fillChild = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val (figma, compose) = when (scenario) {
            "UNDECORATED_COLUMN_WITH_FILL_CHILD" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Absent),
                    children = listOf(fillChild)
                )
            )
            "UNDECORATED_COLUMN_WITH_UNKNOWN_CHILD" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Absent),
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            constraints = SizingConstraints(horizontal = IrValue.Unknown("Custom modifier"))
                        )
                    )
                )
            )
            "UNDECORATED_STACK_WRAPPING_START_TEXT" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    constraints = SizingConstraints(horizontal = IrValue.Absent),
                    children = listOf(
                        TextNode(
                            text = "Heading",
                            fontSizeSp = IrValue.Known(14f),
                            textAlign = IrValue.Known(TextAlign.START)
                        )
                    )
                )
            )
            // A centred text that hugs its width does not fill the design frame. One that fills it does.
            "UNDECORATED_STACK_WITH_FILL_TEXT", "UNDECORATED_STACK_WITH_CENTERED_TEXT" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    constraints = SizingConstraints(horizontal = IrValue.Absent),
                    children = listOf(
                        TextNode(
                            text = "Heading",
                            fontSizeSp = IrValue.Known(14f),
                            textAlign = IrValue.Known(TextAlign.CENTER),
                            constraints = SizingConstraints(
                                horizontal = if (scenario == "UNDECORATED_STACK_WITH_FILL_TEXT") {
                                    IrValue.Known(SizingRule.FILL())
                                } else {
                                    IrValue.Absent
                                }
                            )
                        )
                    )
                )
            )
            "UNDECORATED_START_ROW" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    constraints = SizingConstraints(horizontal = IrValue.Absent)
                )
            )
            "UNDECORATED_START_TEXT" -> Pair(
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(14f),
                    textAlign = IrValue.Known(TextAlign.LEFT),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(14f),
                    textAlign = IrValue.Known(TextAlign.START),
                    constraints = SizingConstraints(horizontal = IrValue.Absent)
                )
            )
            "DECORATED_COLUMN_WITH_FILL_CHILD" -> Pair(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF1E1822")))),
                    constraints = SizingConstraints(horizontal = IrValue.Absent),
                    children = listOf(fillChild)
                )
            )
            else -> error("Unknown scenario: $scenario")
        }

        val mismatches = rule.evaluate(figma, compose, ValidationContext())
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that Figma containers with square or unknown corners and unknown elevation (without
     * DesignSectionHints) still qualify as undecorated for implicit horizontal FILL matching.
     */
    @ParameterizedTest(name = "square corners={0}")
    @ValueSource(booleans = [true, false])
    fun `treats Figma node with square or unknown corners and unknown elevation as undecorated for implicit FILL`(square: Boolean) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(
                cornerRadius = if (square) IrValue.Known(CornerRadius.all(0f)) else IrValue.Unknown("Figma corner radius is non-finite (NaN)"),
                elevationDp = IrValue.Unknown("Figma effects do not specify Compose elevation")
            ),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Absent)
        )

        val mismatches = rule.evaluate(figma, compose, ValidationContext())
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(0, mismatches)
    }

    /**
     * Verifies that a Compose container with `FILL` + `SPACE_BETWEEN` matches a Figma `HUG`
     * container whose uniform `itemSpacing >= 24dp` simulates `SPACE_BETWEEN`.
     */
    @ParameterizedTest(name = "figmaGap={0}dp vs FILL+SPACE_BETWEEN -> {1} horizontal mismatches")
    @CsvSource("61, 0", "12, 1")
    fun `allows FILL plus SPACE_BETWEEN against Figma HUG with large simulated spacing`(
        figmaGapDp: Float,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(figmaGapDp)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )

        val mismatches = rule.evaluate(figma, compose, ValidationContext())
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * A design row that hugs a 44dp child measures 44dp, the same as `Row(Modifier.height(44.dp))`.
     * A Compose height that differs from the measured size is still reported.
     */
    @ParameterizedTest
    @CsvSource("44, 0", "52, 1")
    fun `accepts a fixed Compose size equal to the measured size of a hugging design layer`(composeHeight: Float, findings: Int) {
        val figma = figmaLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)), id = "row")
        val compose = composeLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(composeHeight))))
        val context = ValidationContext(run = RunScope(matchHints = LayoutMatchHints(designBounds = mapOf("row" to DesignBounds(0f, 0f, 281f, 44f)))))

        assertEquals(findings, rule.evaluate(figma, compose, context).size)
    }

    /**
     * `Box(contentAlignment = Alignment.Center) { Text("Title", maxLines = 1) }` draws its text where a
     * filling design text with CENTER alignment is drawn. A design alignment the box does not give,
     * or a missing box, keeps the FILL vs HUG message.
     */
    @ParameterizedTest
    @CsvSource("CENTER, CENTER, 0", "LEFT, START, 0", "LEFT, CENTER, 1", "CENTER, , 1")
    fun `accepts a filling design text placed by its Compose box`(designAlign: TextAlign, placement: TextAlign?, findings: Int) {
        val figma = TextNode(
            "Title", IrValue.Known(17f),
            textAlign = IrValue.Known(designAlign),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val compose = TextNode(
            "Title", IrValue.Known(17f),
            // The own END alignment of a one-line text does not move it inside the box.
            textAlign = IrValue.Known(TextAlign.END),
            maxLines = IrValue.Known(1),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        )
        val context = ValidationContext(parent = ParentScope(composeTextPlacement = placement))

        assertEquals(findings, rule.evaluate(figma, compose, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /**
     * A 327dp wide design layer in a 327dp wide parent fills it, as `Modifier.fillMaxWidth()` does.
     * A narrower layer keeps the FIXED vs FILL message.
     */
    @ParameterizedTest
    @CsvSource("327, 0", "300, 1")
    fun `accepts a full Compose fill against a fixed design size equal to the parent space`(designWidth: Float, findings: Int) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidth))))
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val context = ValidationContext(parent = ParentScope(designBounds = DesignBounds(24f, 501f, 351f, 771f)))

        assertEquals(findings, rule.evaluate(figma, compose, context).size)
    }

    /**
     * A filling bar with an 8dp margin on a 412dp wide screen is 396dp wide, and not as wide as the screen.
     */
    @ParameterizedTest
    @CsvSource("396, 0", "412, 1")
    fun `subtracts the margin of a filling container from the parent space`(designWidth: Float, findings: Int) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidth)))
        )
        val compose = figma.copy(
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            margin = IrValue.Known(PaddingValues.all(8f))
        )
        val context = ValidationContext(
            parent = ParentScope(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                designBounds = DesignBounds(0f, 0f, 412f, 917f)
            )
        )

        assertEquals(findings, rule.evaluate(figma, compose, context).size)
    }

    /**
     * A 343dp wide design layer in a section of loose layers, which has no bounds of its own, fills
     * a Compose column that passes 343dp on to its children. A narrower layer keeps the message.
     */
    @ParameterizedTest
    @CsvSource("343, 0", "300, 1")
    fun `accepts a full Compose fill against a fixed design size equal to the Compose width`(designWidth: Float, findings: Int) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidth))))
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = 343f))

        assertEquals(findings, rule.evaluate(figma, compose, context).size)
    }

    /**
     * A design text box of fixed width and a hugging Compose text wrap at the same width when the
     * Compose parent passes that width on. A start-aligned text then draws the same. A narrower box,
     * or a centred text, keeps the message.
     */
    @ParameterizedTest(name = "box={0}, align={1} -> findings={2}")
    @CsvSource("327, LEFT, 0", "318, LEFT, 1", "327, CENTER, 1")
    fun `accepts a hugging Compose text against a fixed design text box of the same wrap width`(
        designWidth: Float,
        designAlign: TextAlign,
        findings: Int
    ) {
        val figma = TextNode(
            text = "A long question heading",
            fontSizeSp = IrValue.Known(22f),
            textAlign = IrValue.Known(designAlign),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidth)))
        )
        val compose = TextNode(
            text = "A long question heading",
            fontSizeSp = IrValue.Known(22f),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        )

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(parent = ParentScope(composeMaxWidthDp = 327f)))

        assertEquals(findings, diagnostics.count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /**
     * A fixed design child that ends at the inner end edge of its row takes the rest of the row, as a
     * Compose child with `Modifier.weight(1f)` does. A child that stops before the edge keeps the message.
     */
    @ParameterizedTest(name = "right edge={0} -> findings={1}")
    @CsvSource("1056, 0", "1040, 1")
    fun `accepts a weighted Compose child against a fixed design child that reaches the row end`(
        rightEdge: Float,
        findings: Int
    ) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(rightEdge - 814f))))
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val context = ValidationContext(
            run = RunScope(matchHints = LayoutMatchHints(designBounds = mapOf("3:10" to DesignBounds(814f, 44f, rightEdge, 66f)))),
            parent = ParentScope(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                designBounds = DesignBounds(771f, 43f, 1056f, 68f)
            )
        )

        assertEquals(findings, rule.evaluate(figma, compose, context).count { it.ruleId == "SIZING_HORIZONTAL_MISMATCH" })
    }

    /**
     * A fixed design width is reported only outside the Compose width bounds, e.g. a 100dp design
     * layer against `Modifier.widthIn(max = 80.dp)`. Inside the bounds it is not compared.
     */
    @ParameterizedTest(name = "design {0}dp vs min={1}, max={2} -> {3}")
    @CsvSource(
        "100, , 80, 'HUG(max 80dp)'",
        "200, 112, 280, ",
        "90, 112, 280, 'HUG(min 112dp, max 280dp)'"
    )
    fun `reports a fixed design width outside the width bounds`(designDp: Float, minDp: Float?, maxDp: Float?, actual: String?) {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designDp))))
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                minWidth = minDp?.let { IrValue.Known(DimensionValue.Literal(it)) } ?: IrValue.Absent,
                maxWidth = maxDp?.let { IrValue.Known(DimensionValue.Literal(it)) } ?: IrValue.Absent
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /** A size finding points at the line of the sizing modifier, e.g. `.height(40.dp)` below the call. */
    @ParameterizedTest(name = "{0} finding points at line {1}")
    @CsvSource("horizontal, 31", "vertical, 32")
    fun `points a size finding at the sizing modifier`(axis: String, expectedLine: Int) {
        val horizontal = axis == "horizontal"
        val figma = figmaLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(if (horizontal) 50f else 40f)),
                vertical = IrValue.Known(SizingRule.FIXED(40f))
            )
        )
        val compose = composeLeaf(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(40f)),
                vertical = IrValue.Known(SizingRule.FIXED(if (horizontal) 40f else 50f)),
                widthLocation = SourceLocation("Card.kt", 31, 13),
                heightLocation = SourceLocation("Card.kt", 32, 13)
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(listOf(expectedLine), diagnostics.map { it.sourceLocation?.line })
    }

    /** "Home" is drawn 19x20dp inside a 24x24dp icon frame. */
    private val homeIcon = leafOfSize(LeafKind.ICON, 24f, 24f).copy(id = "home")

    private fun leafOfSize(kind: LeafKind, width: Float, height: Float) = LeafNode(
        kind = kind,
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(width)),
            vertical = IrValue.Known(SizingRule.FIXED(height))
        )
    )

    private fun homeContext() = ValidationContext(
        run = RunScope(matchHints = LayoutMatchHints(designBounds = mapOf("home" to DesignBounds(2.5f, 2f, 21.5f, 22f))))
    )

    /**
     * Only an `Image` in exactly the size of the drawing may be a cropped file. An `Icon`, or an image
     * in another size, is compared with the 24dp frame.
     */
    @ParameterizedTest(name = "{0} {1}x{2}dp -> {3} findings")
    @CsvSource("IMAGE, 19, 20, 0", "IMAGE, 24, 24, 0", "IMAGE, 18, 18, 2", "IMAGE, 19, 24, 1", "ICON, 19, 20, 2")
    fun `compares an image with the icon frame unless it has the size of the drawing`(
        kind: LeafKind,
        width: Float,
        height: Float,
        findings: Int
    ) {
        assertEquals(findings, rule.evaluate(homeIcon, leafOfSize(kind, width, height), homeContext()).size)
    }

    /** The image file may include the empty space of the frame, so the size is not confirmed as right. */
    @ParameterizedTest(name = "image {0}x{1}dp -> {2} values not compared")
    @CsvSource("19, 20, 1", "24, 24, 0")
    fun `records an image in the size of the drawing as not compared`(width: Float, height: Float, count: Int) {
        val context = homeContext()

        rule.evaluate(homeIcon, leafOfSize(LeafKind.IMAGE, width, height), context)

        assertEquals(count, context.run.notCompared.values().size)
    }

    /**
     * Verifies that unconditional primary-axis `FILL` without `Modifier.weight(...)` is accepted
     * when the node is the sole weighted Figma child and sits at the end of its parent or inside
     * a `Scaffold`, while still warning when followed by other flow children or sharing weight.
     */
    @ParameterizedTest(name = "weightCount={0}, lastFlow={1}, scaffold={2} -> {3} warnings")
    @CsvSource(
        "1, true, false, 0",
        "1, false, true, 0",
        "1, false, false, 1",
        "2, true, false, 1",
        "2, true, true, 1"
    )
    fun `accepts primary-axis FILL without weight only for sole weighted last child or Scaffold`(
        weightCount: Int,
        isLastFlowChild: Boolean,
        parentIsScaffold: Boolean,
        expectedWarnings: Int
    ) {
        val figma = figmaLeaf(
            SizingConstraints(
                vertical = IrValue.Known(SizingRule.FILL()),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
            )
        )
        val compose = composeLeaf(SizingConstraints(vertical = IrValue.Known(SizingRule.FILL())))
        val context = ValidationContext(
            parent = ParentScope(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                siblingCount = 2,
                figmaWeightCount = weightCount,
                isScaffold = parentIsScaffold
            ),
            pair = PairScope(isLastFlowChild = isLastFlowChild)
        )

        val warnings = rule.evaluate(figma, compose, context).filter { it.ruleId == RuleIds.LAYOUT_WEIGHT_MISMATCH }
        assertEquals(expectedWarnings, warnings.size)
    }

    /**
     * Verifies that an undecorated `START`-aligned `Column` with `HUG` matches Figma `FILL`,
     * whereas a decorated `Column` (background or border) or a `CENTER`/`END`-aligned `Column`
     * still reports `SIZING_HORIZONTAL_MISMATCH`.
     */
    @ParameterizedTest(name = "{0} -> {4} horizontal mismatches")
    @CsvSource(
        delimiter = '|',
        value = [
            "undecorated START column          | START  | false | false | 0",
            "undecorated CENTER column         | CENTER | false | false | 1",
            "undecorated END column            | END    | false | false | 1",
            "START column with background      | START  | true  | false | 1",
            "START column with border          | START  | false | true  | 1"
        ]
    )
    fun `allows undecorated START-aligned Column HUG to match Figma FILL`(
        scenario: String,
        counterAlignment: CounterAlignment,
        hasBackground: Boolean,
        hasBorder: Boolean,
        expectedMismatches: Int
    ) {
        val style = StyleProperties(
            background = if (hasBackground) IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFF"))) else IrValue.Absent,
            border = if (hasBorder) IrValue.Known(BorderStroke(1f, ColorValue.Literal("#000000"))) else IrValue.Absent
        )
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(counterAlignment)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            style = style
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(counterAlignment)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG)),
            style = style,
            children = listOf(TextNode(text = "Title", fontSizeSp = IrValue.Known(16f)))
        )

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches, scenario)
    }

    /**
     * Verifies that an undecorated `Column` is stretched to full width when a nested unfixed
     * `Column` holds a `FILL` descendant, while a fixed-width inner `Column` does not stretch it.
     */
    @ParameterizedTest(name = "innerFixed={0} -> {1} horizontal mismatches")
    @CsvSource("false, 0", "true, 1")
    fun `stretches outer Column through nested unfixed Column with full-width descendant`(
        innerFixed: Boolean,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val innerRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val innerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(
                horizontal = if (innerFixed) IrValue.Known(SizingRule.FIXED(120f)) else IrValue.Known(SizingRule.HUG)
            ),
            children = listOf(innerRow)
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG)),
            children = listOf(innerColumn)
        )

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that an undecorated `Row` with a mandatory `weight(1f, fill = true)` child matches
     * Figma `FILL` inside a vertical parent even when `composeMaxWidthDp` is unavailable, while
     * rejecting `fill = false` or placement inside a horizontal parent.
     */
    @ParameterizedTest(name = "parent={0}, fill={1} -> {2} horizontal mismatches")
    @CsvSource(
        "VERTICAL, true, 0",
        "VERTICAL, false, 1",
        "HORIZONTAL, true, 1"
    )
    fun `allows undecorated weighted Row to match Figma FILL in vertical parent without known max width`(
        parentDirection: LayoutDirection,
        weightFill: Boolean,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.LAYOUT,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG)),
            children = listOf(
                TextNode(
                    text = "Weekly goal",
                    fontSizeSp = IrValue.Known(14f),
                    constraints = SizingConstraints(
                        weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(weightFill)))
                    )
                )
            )
        )
        val context = ValidationContext(
            parent = ParentScope(direction = IrValue.Known(parentDirection), composeMaxWidthDp = null)
        )

        val mismatches = rule.evaluate(figma, compose, context)
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that Figma `FIXED` width matches Compose `FILL(fraction)` when the fraction of the
     * parent's available width lies within tolerance, while an incorrect fraction still fails.
     */
    @ParameterizedTest(name = "fraction={0} on 412dp vs FIXED(288dp) -> {1} mismatches")
    @CsvSource("0.7, 0", "0.5, 1")
    fun `compares Figma FIXED width against Compose partial FILL using available width`(
        fraction: Float,
        expectedMismatches: Int
    ) {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(288f)))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(fraction))))
        )
        val context = ValidationContext(
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.VERTICAL), composeMaxWidthDp = 412f)
        )

        val mismatches = rule.evaluate(figma, compose, context)
            .count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /** `Modifier.fillMaxWidth(if (isEditing) 1f else 0.45f)` has no known width, so it is recorded and not reported. */
    @Test
    fun `notes a fixed design width as not compared when the filled part is unknown`() {
        val figma = figmaLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(171f))))
        val compose = composeLeaf(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Unknown("Runtime fraction")))))
        val context = ValidationContext()

        val findings = rule.evaluate(figma, compose, context)

        assertEquals(0 to listOf("horizontal sizing"), findings.size to context.run.notCompared.values().map { it.property })
    }

    /**
     * Verifies that an unsized vector icon whose intrinsic drawable width exceeds `composeMaxWidthDp`
     * is clamped proportionally to `composeMaxWidthDp`, while an explicit size modifier or a mismatched
     * design size still reports errors.
     */
    @ParameterizedTest(name = "{0} -> {3} mismatches")
    @CsvSource(
        delimiter = '|',
        value = [
            "unsized 1000dp icon clamped to 288.4dp matches 288dp | 288 | false | 0",
            "unsized 1000dp icon clamped to 288.4dp fails 200dp   | 200 | false | 2",
            "explicit size(1000.dp) icon is not clamped           | 288 | true  | 2"
        ]
    )
    fun `clamps unsized oversized intrinsic icon to parent max width`(
        scenario: String,
        figmaDp: Float,
        hasExplicitSizeModifier: Boolean,
        expectedMismatches: Int
    ) {
        val figma = leafOfSize(LeafKind.ICON, figmaDp, figmaDp)
        val modifierLocation = if (hasExplicitSizeModifier) SourceLocation("LoadingScreen.kt", 35, 13) else null
        val compose = LeafNode(
            kind = LeafKind.ICON,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(1000f)),
                vertical = IrValue.Known(SizingRule.FIXED(1000f)),
                widthLocation = modifierLocation,
                heightLocation = modifierLocation
            )
        )
        val context = ValidationContext(
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.STACK), composeMaxWidthDp = 288.4f)
        )

        val mismatches = rule.evaluate(figma, compose, context).size

        assertEquals(expectedMismatches, mismatches, scenario)
    }
}

private const val ICON_BOX_DP: Float = 24f
