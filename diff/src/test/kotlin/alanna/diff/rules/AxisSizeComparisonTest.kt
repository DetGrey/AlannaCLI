package alanna.diff.rules

import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutWeight
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.diff.engine.PairScope
import alanna.diff.engine.ParentScope
import alanna.diff.engine.RunScope
import alanna.diff.engine.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/**
 * Unit tests for the ordered checks behind [compareAxisSizes]: the exceptions that [SizingConstraintRuleTest]
 * does not cover, and the order where two checks apply to the same pair.
 */
class AxisSizeComparisonTest {

    private val rule = SizingConstraintRule()

    /** A slot that centres its text on both sides places a filling and a hugging text the same. */
    @ParameterizedTest(name = "shared slot={0} -> {1} findings")
    @CsvSource("true, 0", "false, 1")
    fun `accepts a filling design text in a shared slot`(sharedSlot: Boolean, findings: Int) {
        val centredText = text(null).copy(textAlign = IrValue.Known(TextAlign.CENTER))
        val context = ValidationContext(pair = PairScope(compareTextInSharedSlot = sharedSlot))

        assertEquals(findings, rule.evaluate(text(SizingRule.FILL()), centredText, context).size)
    }

    /** A size left out of the code is not compared in the other direction. A written size still is. */
    @ParameterizedTest(name = "Compose {0}, written size={1} -> {2} findings")
    @CsvSource("VERTICAL, false, 0", "VERTICAL, true, 1", "HORIZONTAL, false, 1")
    fun `skips a size left out of the code when the directions differ`(
        direction: LayoutDirection,
        written: Boolean,
        findings: Int
    ) {
        val figma = container(LayoutDirection.HORIZONTAL, SizingRule.FIXED(200f))
        val compose = container(direction, if (written) SizingRule.HUG else null)

        assertEquals(findings, rule.evaluate(figma, compose, insideRow).size)
    }

    /** A full-width bottom bar is compared with the width it gets, as an item in a lazy list is. */
    @ParameterizedTest(name = "design {0}dp -> {1}")
    @CsvSource("390, ", "300, FIXED(390dp)")
    fun `compares a fixed design width with the width of a bottom bar`(designDp: Float, actual: String?) {
        val compose = container(LayoutDirection.HORIZONTAL, SizingRule.FILL())
        val hints = LayoutMatchHints(compose = ComposeMatchHintsBuilder().apply { markBottomBar(compose) }.build())
        val context = ValidationContext(
            run = RunScope(matchHints = hints),
            parent = ParentScope(direction = IrValue.Known(LayoutDirection.VERTICAL), composeMaxWidthDp = 390f)
        )

        val diagnostics = rule.evaluate(container(LayoutDirection.HORIZONTAL, SizingRule.FIXED(designDp)), compose, context)

        assertEquals(listOfNotNull(actual), diagnostics.map { it.actual })
    }

    /** `Row(Modifier.fillMaxWidth()) { Text(Modifier.weight(1f)); Text() }` spreads its children like a large design gap. */
    @ParameterizedTest(name = "gap {0}dp, {1} children -> {2} findings")
    @CsvSource("24, 2, 0", "23, 2, 1", "24, 1, 1")
    fun `accepts a weighted child as simulated SPACE_BETWEEN`(gapDp: Float, childCount: Int, findings: Int) {
        val figma = container(LayoutDirection.HORIZONTAL, SizingRule.HUG).copy(spacing = IrValue.Known(Spacing.Uniform(gapDp)))
        val weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
        val children = listOf(text(null).copy(constraints = SizingConstraints(weight = weight)), text(null)).take(childCount)
        val compose = container(LayoutDirection.HORIZONTAL, SizingRule.FILL()).copy(children = children)

        assertEquals(findings, rule.evaluate(figma, compose, insideRow).size)
    }

    /**
     * A 327dp layer fills its 327dp design parent, but a full-width item in a 358dp list is wider. The list check
     * comes first, so the difference is reported.
     */
    @Test
    fun `compares a list item with the list before its design parent`() {
        val context = ValidationContext(
            parent = ParentScope(
                composeMaxWidthDp = 358f,
                isVerticalLazyList = true,
                designBounds = DesignBounds(0f, 0f, 327f, 100f)
            )
        )

        val diagnostics = rule.evaluate(text(SizingRule.FIXED(327f)), text(SizingRule.FILL()), context)

        assertEquals(listOf("FIXED(358dp)"), diagnostics.map { it.actual })
    }

    /**
     * A full-width scrolling container nested in a 358dp list is compared with the list's width before a
     * design layer as wide as the 390dp screen is accepted for a scrolling container.
     */
    @Test
    fun `compares a nested scrolling container with the list before the screen`() {
        val compose = container(LayoutDirection.VERTICAL, SizingRule.FILL()).copy(scroll = ScrollBehavior())
        val context = ValidationContext(
            run = RunScope(rootWidthDp = 390f),
            parent = ParentScope(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                composeMaxWidthDp = 358f,
                isVerticalLazyList = true
            )
        )

        val diagnostics = rule.evaluate(container(LayoutDirection.VERTICAL, SizingRule.FIXED(390f)), compose, context)

        assertEquals(listOf("FIXED(358dp)"), diagnostics.map { it.actual })
    }

    /** A text that wraps at the design width is settled before its bounds, so nothing is recorded as not compared. */
    @ParameterizedTest(name = "available width {0}dp -> {1} values not compared")
    @CsvSource("327, 0", "300, 1")
    fun `accepts a text of the same wrap width before comparing its bounds`(availableDp: Float, notCompared: Int) {
        val compose = text(null).copy(
            constraints = SizingConstraints(maxWidth = IrValue.Known(DimensionValue.Literal(400f)))
        )
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = availableDp))

        rule.evaluate(text(SizingRule.FIXED(327f)), compose, context)

        assertEquals(notCompared, context.run.notCompared.values().size)
    }

    /** A 327dp design text wraps at the smaller of the available width and `Modifier.widthIn(max = ...)`. */
    @ParameterizedTest(name = "available {0}dp, max {1}dp -> {2}")
    @CsvSource("327, 200, HUG(max 200dp)", "327, 400, ", "500, 327, ", "500, 200, HUG(max 200dp)")
    fun `compares a design text with the width where the Compose text wraps`(availableDp: Float, maxDp: Float, actual: String?) {
        val compose = text(null).copy(
            constraints = SizingConstraints(maxWidth = IrValue.Known(DimensionValue.Literal(maxDp)))
        )
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = availableDp))

        val diagnostics = rule.evaluate(text(SizingRule.FIXED(327f)), compose, context)

        assertEquals(listOfNotNull(actual), diagnostics.map { it.actual })
    }

    /** Without a readable upper bound, the wrap width is not known, also when the parent passes on the design width. */
    @Test
    fun `records a text with an unknown maximum width as not compared`() {
        val compose = text(null).copy(constraints = SizingConstraints(maxWidth = IrValue.Unknown("not read")))
        val context = ValidationContext(parent = ParentScope(composeMaxWidthDp = 327f))

        rule.evaluate(text(SizingRule.FIXED(327f)), compose, context)

        assertEquals(listOf("not read"), context.run.notCompared.values().map { it.reason })
    }

    /** An unknown design size is only recorded when no earlier check has settled the size. */
    @ParameterizedTest(name = "Compose {0} -> {1} values not compared")
    @CsvSource("VERTICAL, 0", "HORIZONTAL, 1")
    fun `skips a size in the other direction before recording an unknown size`(direction: LayoutDirection, notCompared: Int) {
        val figma = container(LayoutDirection.HORIZONTAL, null)
            .copy(constraints = SizingConstraints(horizontal = IrValue.Unknown("not read")))

        rule.evaluate(figma, container(direction, null), insideRow)

        assertEquals(notCompared, insideRow.run.notCompared.values().size)
    }

    /** Context of a child in a row, so the pair is not treated as the root of the screen. */
    private val insideRow = ValidationContext(parent = ParentScope(direction = IrValue.Known(LayoutDirection.HORIZONTAL)))

    private fun widthOf(rule: SizingRule?) =
        SizingConstraints(horizontal = if (rule == null) IrValue.Absent else IrValue.Known(rule))

    private fun text(width: SizingRule?) =
        TextNode(text = "Title", fontSizeSp = IrValue.Known(16f), constraints = widthOf(width))

    private fun container(direction: LayoutDirection, width: SizingRule?) =
        ContainerNode(direction = IrValue.Known(direction), constraints = widthOf(width))
}
