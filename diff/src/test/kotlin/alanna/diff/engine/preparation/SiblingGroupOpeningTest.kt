package alanna.diff.engine.preparation

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests design sections in Auto Layout whose heading and content the code writes directly after each other. */
class SiblingGroupOpeningTest {

    /** `Card(); Text("Fruit"); Row { ... }; Text("Bread"); Row { ... }` against a card and two sections. */
    @Test
    fun `finds every section whose content the code has as siblings`() {
        assertEquals(listOf(FRUIT, BREAD), findGroupsWrittenAsSiblings(DESIGN, CODE))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherCode")
    fun `keeps the sections when the code does not fit in order`(case: String, code: List<LayoutNode>) {
        assertEquals(emptyList(), findGroupsWrittenAsSiblings(DESIGN, code), case)
    }

    /** The 24dp between the sections and the 8dp inside them are both compared with the code. */
    @Test
    fun `keeps the distances between and inside the sections`() {
        val folded = foldFigmaGroupingWrappers(DESIGN, column(0f, CODE), LayoutMatchHints()).container

        assertEquals(IrValue.Known(Spacing.Variable(listOf(24f, 8f, 24f, 8f))), folded.spacing)
    }

    private companion object {
        private val CARD = row(text("Basket"), text("Open"))
        private val FRUIT = column(8f, listOf(text("Fruit"), row(text("Apple"), text("Pear"))))
        private val BREAD = column(8f, listOf(text("Bread"), row(text("Rye"), text("White"))))
        private val DESIGN = column(24f, listOf(CARD, FRUIT, BREAD))
        private val CODE = listOf(CARD, text("Fruit"), row(text("Plum")), text("Bread"), row(text("Bun")))

        private fun column(gap: Float, children: List<LayoutNode>) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), IrValue.Known(Spacing.Uniform(gap)), children = children)

        private fun row(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        @JvmStatic
        fun otherCode(): List<Arguments> = listOf(
            arguments("a sibling without a layer", CODE + text("Total")),
            arguments("a layer without a sibling", CODE.dropLast(1)),
            arguments("another order", CODE.reversed()),
            arguments("a loop", CODE.dropLast(1) + RepeatNode(nodes = listOf(row(text("Bun"))))),
            arguments("one child for each section", listOf(CARD, FRUIT, BREAD))
        )
    }
}
