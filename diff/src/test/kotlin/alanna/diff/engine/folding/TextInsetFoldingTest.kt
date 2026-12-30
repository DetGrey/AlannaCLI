package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests [moveTextInsetsToParent] with a chip whose label has its own frame with 8dp at the sides.
 */
class TextInsetFoldingTest {

    /**
     * The 8dp before the label is added to the -4dp gap, and the 8dp after it to the chip's 8dp end padding.
     */
    @Test
    fun `adds the space around a label to the gap and the end padding`() {
        val opened = moveTextInsetsToParent(chip(LABEL_FRAME), row(ICON, LABEL), LayoutMatchHints())

        val expected = row(ICON, LABEL).copy(
            padding = IrValue.Known(PaddingValues(startDp = 8f, endDp = 16f)),
            spacing = IrValue.Known(Spacing.Uniform(4f))
        )
        assertEquals(expected, opened)
    }

    /**
     * A label frame that is more than space beside the text keeps its layer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("keptFrames")
    fun `keeps a label frame that is more than space`(case: String, frame: ContainerNode) {
        val design = chip(frame)

        assertSame(design, moveTextInsetsToParent(design, row(ICON, LABEL), LayoutMatchHints()), case)
    }

    /**
     * Without a Compose child for each design child, it is not known which text the frame belongs to.
     */
    @Test
    fun `keeps the label frame when the code has no icon`() {
        val design = chip(LABEL_FRAME)

        assertSame(design, moveTextInsetsToParent(design, row(LABEL), LayoutMatchHints()))
    }

    companion object {
        private val ICON = LeafNode(LeafKind.ICON)
        private val LABEL = TextNode("Flights booked", IrValue.Known(14f))
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#F9F9F9"))))
        private val LABEL_FRAME = row(LABEL).copy(
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 8f)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        )

        private fun row(vararg children: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        /** Builds `[icon, labelFrame]` with 8dp side padding and a -4dp gap, as in the Material 3 Design Kit. */
        private fun chip(labelFrame: ContainerNode) = row(ICON, labelFrame).copy(
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 8f)),
            spacing = IrValue.Known(Spacing.Uniform(-4f))
        )

        @JvmStatic
        fun keptFrames(): List<Arguments> = listOf(
            arguments("painted", LABEL_FRAME.copy(style = PAINT)),
            arguments("padded on all sides", LABEL_FRAME.copy(padding = IrValue.Known(PaddingValues.all(8f)))),
            arguments(
                "fills the chip",
                LABEL_FRAME.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
            )
        )
    }
}
