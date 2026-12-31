package alanna.figma.transform

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.Spacing
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaLayoutSizing
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaTextNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Tests how empty frames that a designer uses as distance are read as gaps. The frame has a 4dp gap. */
class FigmaEmptyFramesTest {

    /** 4dp + the empty 8dp + 4dp. The width of the empty frame does not count in a column, nor its height in a row. */
    @ParameterizedTest
    @EnumSource(FigmaLayoutMode::class, names = ["VERTICAL", "HORIZONTAL"])
    fun `adds an empty frame to the gap around it`(mode: FigmaLayoutMode) {
        val empty = if (mode == FigmaLayoutMode.VERTICAL) empty(width = 10f, height = 8f) else empty(width = 8f, height = 10f)

        assertEquals(Spacing.Uniform(16f), gapOf(listOf(TEXT, empty, TEXT), mode))
    }

    @Test
    fun `keeps the other gaps`() {
        assertEquals(Spacing.Variable(listOf(16f, 4f)), gapOf(listOf(TEXT, empty(), TEXT, TEXT)))
    }

    /** Like `Spacer(Modifier.weight(1f))`, whose size depends on the screen. */
    @Test
    fun `gives no fixed gap for an empty frame that fills the space`() {
        val filling = empty().copy(layoutSizingVertical = FigmaLayoutSizing.FILL)

        assertEquals(Spacing.Variable(listOf(null)), gapOf(listOf(TEXT, filling, TEXT)))
    }

    /** A layer with opacity 0 is not drawn, but Auto Layout keeps its place. */
    @Test
    fun `adds a transparent layer to the gap around it`() {
        val transparent = empty().copy(opacity = 0f, children = listOf(TEXT))

        assertEquals(Spacing.Uniform(16f), gapOf(listOf(TEXT, transparent, TEXT)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("framesThatAddNoGap")
    fun `keeps the gap when no empty frame lies between two layers`(case: String, children: List<FigmaNode>) {
        assertEquals(Spacing.Uniform(GAP_DP), gapOf(children), case)
    }

    /** The lines of a wrapping frame depend on the width, so it is not known between which layers the frame lies. */
    @Test
    fun `keeps the gap of a frame that wraps`() {
        val wrapping = frame(listOf(TEXT, empty(), TEXT), FigmaLayoutMode.HORIZONTAL).copy(layoutWrap = FigmaLayoutWrap.WRAP)

        assertEquals(IrValue.Known(Spacing.Uniform(GAP_DP)), assertIs<ContainerNode>(FigmaIrTransformer.transform(wrapping)).spacing)
    }

    private fun gapOf(children: List<FigmaNode>, mode: FigmaLayoutMode = FigmaLayoutMode.VERTICAL): Spacing {
        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(frame(children, mode)))
        return assertIs<IrValue.Known<Spacing>>(root.spacing).value
    }

    private companion object {
        private const val GAP_DP = 4f
        private val TEXT = FigmaTextNode(id = "text", characters = "Title")

        private fun frame(children: List<FigmaNode>, mode: FigmaLayoutMode) =
            FigmaFrameNode(id = "1:1", layoutMode = mode, itemSpacing = GAP_DP, children = children)

        private fun empty(width: Float = 10f, height: Float = 8f) = FigmaFrameNode(
            id = "empty",
            fills = emptyList(),
            absoluteBoundingBox = FigmaBoundingBox(0f, 0f, width, height),
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.FIXED
        )

        @JvmStatic
        fun framesThatAddNoGap(): List<Arguments> = listOf(
            arguments("before the first layer", listOf(empty(), TEXT, TEXT)),
            arguments("after the last layer", listOf(TEXT, TEXT, empty())),
            arguments("hidden", listOf(TEXT, empty().copy(visible = false), TEXT)),
            arguments("on top of the frame", listOf(TEXT, empty().copy(layoutPositioning = FigmaLayoutPositioning.ABSOLUTE), TEXT)),
            arguments("without a size", listOf(TEXT, empty().copy(absoluteBoundingBox = null), TEXT)),
            arguments("painted", listOf(TEXT, empty().copy(fills = listOf(FigmaPaint(type = FigmaPaintType.SOLID, color = FigmaColor(1f, 0f, 0f, 1f)))), TEXT))
        )
    }
}
