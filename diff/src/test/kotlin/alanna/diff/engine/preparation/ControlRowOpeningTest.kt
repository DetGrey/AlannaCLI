package alanna.diff.engine.preparation

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests [openRowsAroundControls] with an input bar, where the code has the text field in a row of its own.
 */
class ControlRowOpeningTest {

    /**
     * The date box, which the design does not have, stays beside the field so it is reported as extra.
     */
    @Test
    fun `opens a row around a text field that the design has directly in the bar`() {
        val opened = openRowsAroundControls(row(row(DATE, FIELD), ACTION), DESIGN, LayoutMatchHints())

        assertEquals(listOf(DATE, FIELD, ACTION), opened.children)
    }

    /**
     * A text field without a value has its label in the middle, so the code draws it as one of two forms.
     */
    @Test
    fun `picks the form of the field that the design shows`() {
        val field = ChoiceNode(listOf(ChoiceBranch(listOf(row(text("Add tip")))), ChoiceBranch(listOf(FIELD))))

        val opened = openRowsAroundControls(row(row(field), ACTION), DESIGN, LayoutMatchHints())

        assertEquals(listOf<LayoutNode>(FIELD, ACTION), opened.children)
    }

    /**
     * `Modifier.fillMaxWidth()` on the field fills the inner row, which itself takes 80% of the bar.
     */
    @Test
    fun `gives a filling field the width of its row`() {
        val rowWidth = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(0.8f))))
        val field = FIELD.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))

        val opened = openRowsAroundControls(row(row(field).copy(constraints = rowWidth), ACTION), DESIGN, LayoutMatchHints())

        assertEquals(listOf<LayoutNode>(FIELD.copy(constraints = rowWidth), ACTION), opened.children)
    }

    /**
     * A row that paints, pads or may be hidden, or whose field is unknown or not unique, is compared as it is.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("keptRows")
    fun `keeps a row that cannot be opened safely`(case: String, inner: ContainerNode) {
        val compose = row(inner, ACTION)

        assertSame(compose, openRowsAroundControls(compose, DESIGN, LayoutMatchHints()), case)
    }

    /**
     * When the design has the row too, the rows are compared with each other.
     */
    @Test
    fun `keeps a row that the design has too`() {
        val compose = row(row(DATE, FIELD), ACTION)

        assertSame(compose, openRowsAroundControls(compose, compose, LayoutMatchHints()))
    }

    companion object {
        private val DATE = container(LayoutDirection.STACK, text("24"))
        private val FIELD = container(LayoutDirection.VERTICAL, text("Add tip"), text("95"))
        private val ACTION = row(text("Add"))
        private val DESIGN = row(FIELD, ACTION)

        /** Rows that hold a field but must be kept. */
        @JvmStatic
        fun keptRows(): List<Arguments> = listOf(
            arguments("painted", row(FIELD).copy(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#3A233D")))))),
            arguments("padded", row(FIELD).copy(padding = IrValue.Known(PaddingValues.all(8f)))),
            arguments("optional", row(FIELD).copy(isOptional = true)),
            arguments("other text", row(container(LayoutDirection.VERTICAL, text("Search")))),
            arguments("two fields", row(FIELD, FIELD))
        )

        private fun row(vararg children: LayoutNode) = container(LayoutDirection.HORIZONTAL, *children)

        private fun container(direction: LayoutDirection, vararg children: LayoutNode) =
            ContainerNode(
                direction = IrValue.Known(direction),
                children = children.toList(),
                role = ContainerRole.LAYOUT
            )
    }
}
