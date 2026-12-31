package alanna.diff.engine.folding

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.markOptional
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SpacingToleranceRule
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests how the padding of a divider, e.g. `HorizontalDivider(Modifier.padding(vertical = 8.dp))`, is compared with a
 * design that draws a line without a frame around it.
 */
class DividerMarginFoldingTest {

    private val title = TextNode("Title", IrValue.Known(16f))
    private val body = TextNode("Body", IrValue.Known(16f))
    private val fill = IrValue.Known(SizingRule.FILL())
    private val thin = IrValue.Known(SizingRule.FIXED(1f))
    private val divider = LeafNode(LeafKind.DIVIDER, constraints = SizingConstraints(horizontal = fill, vertical = thin))
    private val line = LeafNode(LeafKind.GENERIC, name = "Line", constraints = divider.constraints)

    private fun padded(padding: PaddingValues, content: LeafNode = divider) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.STACK),
        padding = IrValue.Known(padding),
        children = listOf(content)
    )

    private fun list(vararg children: LayoutNode, spacingDp: Float = 0f, direction: LayoutDirection = LayoutDirection.VERTICAL) =
        ContainerNode(
            direction = IrValue.Known(direction),
            role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(spacingDp)),
            children = children.toList()
        )

    private fun loop(vararg item: LayoutNode) = RepeatNode(nodes = item.toList())

    /** Rules and pairing together, as `rule: expected <> actual`. */
    private fun findings(design: ContainerNode, compose: ContainerNode): List<String> =
        ConformanceDiffEngine(CompositeRuleEngine(SpacingToleranceRule())).diff(design, compose)
            .map { "${it.ruleId}: ${it.expected} <> ${it.actual}" }

    private val above = PaddingValues(topDp = 8f)
    private val aboveAndBelow = PaddingValues.symmetric(verticalDp = 8f)

    /** The space is added to the gap that the container declares itself. */
    @ParameterizedTest
    @CsvSource("VERTICAL", "HORIZONTAL")
    fun `the padding of a divider becomes part of the gaps`(direction: LayoutDirection) {
        val isColumn = direction == LayoutDirection.VERTICAL
        val content = if (isColumn) divider else divider.copy(constraints = SizingConstraints(horizontal = thin, vertical = fill))
        val padding = if (isColumn) aboveAndBelow else PaddingValues.symmetric(horizontalDp = 8f)

        val folded = foldDividerMargins(
            list(title, padded(padding, content), body, spacingDp = 2f, direction = direction),
            list(title, line, body, direction = direction)
        )

        assertEquals(list(title, content, body, spacingDp = 10f, direction = direction), folded)
    }

    @Test
    fun `space on one side of a divider only counts in that gap`() {
        val folded = foldDividerMargins(list(title, padded(above), body), list(title, line, body))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(8f, 0f))), folded.spacing)
    }

    /** `Column { HorizontalDivider(Modifier.padding(top = 8.dp)); Text("Body") }` starts with 8dp of space. */
    @ParameterizedTest
    @EnumSource(PaddingEdge::class, names = ["TOP", "BOTTOM"])
    fun `space at the edge of the container becomes its padding`(edge: PaddingEdge) {
        val box = padded(PaddingValues().withEdge(edge, 8f))
        val isFirst = edge == PaddingEdge.TOP
        val compose = if (isFirst) list(box, body) else list(title, box)
        val design = if (isFirst) list(line, body) else list(title, line)

        val folded = foldDividerMargins(compose, design)

        assertEquals(IrValue.Known(PaddingValues().withEdge(edge, 8f)), folded.padding)
    }

    /** The design shows three items, with or without a divider after the last. */
    @ParameterizedTest
    @CsvSource("false, 0", "true, 8")
    fun `the padding of a divider in a loop counts for every item`(endsWithLine: Boolean, bottomDp: Float) {
        val layers = listOf(title, line, title, line, title) + if (endsWithLine) listOf(line) else emptyList()
        val design = list(*layers.toTypedArray(), spacingDp = 8f).copy(padding = IrValue.Known(PaddingValues(bottomDp = bottomDp)))
        val compose = list(loop(title, padded(aboveAndBelow).markOptional()))

        assertEquals(emptyList(), findings(design, compose))
    }

    @Test
    fun `a heading before a loop keeps its own gap`() {
        val compose = list(body, loop(title, padded(aboveAndBelow)))

        val folded = foldDividerMargins(compose, list(body, title, line, title))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(0f, 8f, 8f))), folded.spacing)
    }

    /** Counter-test: the divider stays as it is when moving its space would change or hide something. */
    @ParameterizedTest
    @ValueSource(strings = ["framed line", "painted box", "distributed", "uncountable loop", "two loops", "unknown padding"])
    fun `keeps the padding on the divider`(case: String) {
        val box = padded(aboveAndBelow)
        val lineDesign = list(title, line, body)
        val (compose, design) = when (case) {
            "framed line" -> list(title, box, body) to list(title, padded(aboveAndBelow, line), body)
            "painted box" -> list(title, box.copy(style = grey), body) to lineDesign
            "distributed" -> list(title, box, body)
                .copy(alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN))) to lineDesign
            "uncountable loop" -> list(loop(title, body, box)) to list(title, body, line, title)
            "two loops" -> list(loop(title, box), loop(body, box)) to list(title, line, body, line)
            else -> list(title, padded(unreadable), body) to lineDesign
        }

        assertSame(compose, foldDividerMargins(compose, design))
    }

    private val grey = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF888888"))))
    private val unreadable = PaddingValues(contributions = mapOf(PaddingEdge.TOP to listOf(IrValue.Unknown("Not read"))))

    /** `if (showLine) HorizontalDivider(...)`, where the design tells whether the divider is drawn. */
    @ParameterizedTest
    @CsvSource("true, 8", "false, 0")
    fun `an optional divider only adds space when the design draws it`(isDrawn: Boolean, gapDp: Float) {
        val compose = list(title, padded(aboveAndBelow).markOptional(), body)
        // The other shape stands in for the text, so the design has a line but one layer less.
        val design = if (isDrawn) list(title, line, body) else list(title, line)

        assertEquals(IrValue.Known(Spacing.Uniform(gapDp)), foldDividerMargins(compose, design).spacing)
    }

    /** `HorizontalDivider(Modifier.padding(horizontal = 16.dp))` is shorter than a design line that fills the column. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `side padding is reported against a line that fills its parent`(isInLoop: Boolean) {
        val box = padded(PaddingValues.symmetric(horizontalDp = 16f))
        val compose = if (isInLoop) list(loop(title, box)) else list(title, box, title)

        val findings = findings(list(title, line, title), compose)

        assertEquals(listOf("PADDING_START_MISMATCH: 0dp <> 16dp", "PADDING_END_MISMATCH: 0dp <> 16dp"), findings)
    }

    /** Counter-test: a shorter design line may have the same space beside it, which its layer does not tell. */
    @Test
    fun `side padding is not compared with a line of a fixed length`() {
        val short = line.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(328f)), vertical = thin))
        val box = padded(PaddingValues.symmetric(horizontalDp = 16f))

        assertEquals(emptyList(), findings(list(title, short, body), list(title, box, body)))
    }

    /** Padding on both axes is split: the gaps take the space above and below, and the box keeps the sides. */
    @Test
    fun `side padding stays on the divider when the other padding is moved`() {
        val sides = PaddingValues.symmetric(horizontalDp = 16f)

        val folded = foldDividerMargins(
            list(title, padded(sides.copy(topDp = 8f, bottomDp = 8f)), body), list(title, line, body)
        )

        assertEquals(list(title, padded(sides), body, spacingDp = 8f), folded)
    }
}
