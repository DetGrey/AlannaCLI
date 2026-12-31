package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** Tests [joinWrappedRows] with a design that has two rows of cards, where the code has one wrapping row. */
class WrappedRowFoldingTest {

    /** The gap between the rows becomes the distance between lines. */
    @Test
    fun `joins equal rows into one wrapping row`() {
        val joined = join(design(row(A, B), row(C, D)), flowRow(maxItems = IrValue.Known(2)))

        val expected = row(A, B, C, D).copy(flow = FlowLayout(lineSpacing = spacing(LINE_GAP_DP)))
        assertEquals(expected, joined)
    }

    @Test
    fun `accepts a last row with fewer cards`() {
        val joined = join(design(row(A, B), row(C)), flowRow(maxItems = IrValue.Known(2)))

        assertEquals(listOf<LayoutNode>(A, B, C), joined.children)
    }

    /** Two cards that fill a row are each half as wide as the row. */
    @Test
    fun `gives a card that shares its row that share as width`() {
        val card = A.copy(constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))))

        val joined = join(design(row(card, card), row(card, card)), flowRow(maxItems = IrValue.Known(2)))

        val half = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(0.5f))))
        assertEquals(List(4) { half }, joined.children.map { it.constraints })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptDesigns")
    fun `keeps a design that is not the same wrapping row`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(design, joinWrappedRows(design, compose, LayoutMatchHints()), case)
    }

    private fun join(design: ContainerNode, compose: ContainerNode): ContainerNode =
        assertIs<ContainerNode>(joinWrappedRows(design, compose, LayoutMatchHints()))

    private companion object {
        private const val LINE_GAP_DP = 12f
        private const val CARD_GAP_DP = 8f
        private val A = card("a")
        private val B = card("b")
        private val C = card("c")
        private val D = card("d")
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))

        private fun card(id: String) = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text(id)), id = id)

        private fun spacing(dp: Float) = IrValue.Known(Spacing.Uniform(dp))

        private fun row(vararg cards: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), spacing(CARD_GAP_DP), children = cards.toList())

        private fun design(vararg rows: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), spacing(LINE_GAP_DP), children = rows.toList())

        /** `FlowRow(maxItemsInEachRow = maxItems) { cards.forEach { Card(it) } }`. */
        private fun flowRow(maxItems: IrValue<Int>) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(RepeatNode(nodes = listOf(A))),
            flow = FlowLayout(maxItemsPerLine = maxItems)
        )

        @JvmStatic
        fun keptDesigns(): List<Arguments> {
            val twoPerRow = flowRow(IrValue.Known(2))
            val rows = design(row(A, B), row(C, D))
            return listOf(
                arguments("a plain row in the code", rows, twoPerRow.copy(flow = null)),
                arguments("another number per line", rows, flowRow(IrValue.Known(3))),
                arguments("a longer second row", design(row(A), row(B, C)), flowRow(IrValue.Absent)),
                arguments("a painted row", design(row(A, B).copy(style = PAINT), row(C, D)), twoPerRow),
                arguments("one row", design(row(A, B)), twoPerRow),
                arguments("a text between the rows", design(row(A, B), text("More"), row(C, D)), twoPerRow)
            )
        }
    }
}
