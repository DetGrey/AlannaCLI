package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests when a painted label behind a condition, such as a count, pairs with a design label that has another name. */
class PaintedLabelPairingTest {

    /** `Row { Text("Title"); if (count > 0) Badge { Text("$count") } }` against `[Title, [3]]`. */
    @Test
    fun `pairs an optional label with the last label in the design`() {
        assertEquals(listOf(DESIGN_LABEL), partnersOfLabel(listOf(TITLE, DESIGN_LABEL), listOf(TITLE, LABEL)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearLabels")
    fun `does not pair when another element may be meant`(case: String, design: List<LayoutNode>, compose: List<LayoutNode>) {
        assertEquals(emptyList(), partnersOfLabel(design, compose), case)
    }

    private fun partnersOfLabel(design: List<LayoutNode>, compose: List<LayoutNode>): List<LayoutNode> =
        SequentialChildAlignmentStrategy().align(design, compose)
            .filterIsInstance<MatchedPair>().filter { it.compose.name == LABEL.name }.map { it.figma }

    private companion object {
        private val TITLE = text("Title")
        private val DESIGN_LABEL = label("Counter", text("3"))
        private val LABEL = label("Badge", TextNode("", IrValue.Absent)).copy(isOptional = true)

        private fun label(name: String, content: LayoutNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = name,
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#F2B8B5")))),
            children = listOf(content)
        )

        @JvmStatic
        fun unclearLabels(): List<Arguments> = listOf(
            arguments("another text in the code", listOf(TITLE, DESIGN_LABEL), listOf(TITLE, label("Badge", text("New")).copy(isOptional = true))),
            arguments("no paint in the design", listOf(TITLE, DESIGN_LABEL.copy(style = StyleProperties())), listOf(TITLE, LABEL)),
            arguments("more design layers after it", listOf(TITLE, DESIGN_LABEL, text("End")), listOf(TITLE, LABEL, text("End")))
        )
    }
}
