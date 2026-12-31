package alanna.figma.model

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Tests that tilted layers get the size they have before they are turned, and that other layers keep their box. */
class TiltedLayerBoundsTest {

    /** The upright box around a 200 x 100dp layer at (0, 0) that is turned [degrees] around its centre. */
    private fun boxOfTurnedLayer(degrees: Double): FigmaBoundingBox {
        val angle = Math.toRadians(degrees)
        val width = 200 * abs(cos(angle)) + 100 * abs(sin(angle))
        val height = 200 * abs(sin(angle)) + 100 * abs(cos(angle))
        return FigmaBoundingBox(
            x = ((200 - width) / 2).toFloat(),
            y = ((100 - height) / 2).toFloat(),
            width = width.toFloat(),
            height = height.toFloat()
        )
    }

    private fun radians(degrees: Double): Float = Math.toRadians(degrees).toFloat()

    private fun assertBox(expected: FigmaBoundingBox, actual: FigmaBoundingBox?) {
        val numbers = { box: FigmaBoundingBox? -> listOf(box?.x, box?.y, box?.width, box?.height) }
        numbers(expected).zip(numbers(actual)).forEach { (want, got) -> assertEquals(want!!, got!!, TOLERANCE_DP) }
    }

    @ParameterizedTest(name = "{0} degrees")
    @CsvSource("2", "-2", "-12", "29")
    fun `finds the size and position of a tilted layer`(degrees: Double) {
        val layer = FigmaVectorNode(rotation = radians(degrees), absoluteBoundingBox = boxOfTurnedLayer(degrees))

        val corrected = assertIs<FigmaVectorNode>(layer.withUntiltedBounds())

        assertBox(FigmaBoundingBox(x = 0f, y = 0f, width = 200f, height = 100f), corrected.absoluteBoundingBox)
    }

    /** A quarter turn shows the box as it is, and close to 45 degrees the size cannot be found. */
    @ParameterizedTest(name = "{0} degrees")
    @CsvSource("0", "90", "180", "-90", "45", "40")
    fun `keeps the box of a layer that is not tilted or tilted too much`(degrees: Double) {
        val layer = FigmaVectorNode(rotation = radians(degrees), absoluteBoundingBox = boxOfTurnedLayer(degrees))

        assertEquals<FigmaNode>(layer, layer.withUntiltedBounds())
    }

    /** Only the parent holds a rotation in the file, but its children are turned with it. */
    @Test
    fun `corrects the children of a tilted layer`() {
        val child = FigmaTextNode(absoluteBoundingBox = boxOfTurnedLayer(2.0))
        val card = FigmaFrameNode(rotation = radians(2.0), children = listOf(child))

        val corrected = assertIs<FigmaFrameNode>(card.withUntiltedBounds()).children.single()

        assertEquals(200f, assertIs<FigmaTextNode>(corrected).absoluteBoundingBox?.width!!, TOLERANCE_DP)
    }

    /** No rectangle turned 20 degrees has a box this flat, so the numbers cannot be used. */
    @Test
    fun `keeps a box that no tilted rectangle can have`() {
        val layer = FigmaVectorNode(rotation = radians(20.0), absoluteBoundingBox = FigmaBoundingBox(y = 0f, width = 100f, height = 1f))

        assertEquals<FigmaNode>(layer, layer.withUntiltedBounds())
    }

    @Test
    fun `corrects tilted layers when a document is read`() {
        val json = """{"nodes": {"1:2": {"document": {"id": "1:2", "type": "RECTANGLE", "rotation": -0.0349066,
            "absoluteBoundingBox": {"x": 0, "y": 0, "width": 33.0973, "height": 33.0973}}}}}"""

        val document = assertIs<FigmaVectorNode>(FigmaJsonParser.extractDocument(json))

        assertEquals(32f, document.absoluteBoundingBox?.width!!, TOLERANCE_DP)
    }

    private companion object {
        private const val TOLERANCE_DP = 0.01f
    }
}
