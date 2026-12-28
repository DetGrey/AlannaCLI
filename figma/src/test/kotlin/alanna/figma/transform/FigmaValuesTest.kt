package alanna.figma.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.figma.model.FigmaBoundingBox
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit tests for the shared reading of numbers and boxes from a Figma file.
 */
class FigmaValuesTest {

    /** Zero and positive numbers are used as they are. */
    @ParameterizedTest
    @ValueSource(floats = [0f, 12.5f])
    fun `reads a number that is not negative`(value: Float) {
        assertEquals(IrValue.Known(value), readNonNegative(value, "padding"))
    }

    /** A number that cannot be used gives a reason that names the value. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        ", Figma padding is missing",
        "NaN, Figma padding is non-finite (NaN)",
        "-4, Figma padding is negative (-4.0)"
    )
    fun `gives the reason a number cannot be used`(value: Float?, reason: String) {
        assertEquals(IrValue.Unknown(reason), readNonNegative(value, "padding"))
    }

    /** A complete box gives its four edges. */
    @Test
    fun `reads the edges of a box`() {
        assertEquals(DesignBounds(10f, 20f, 110f, 70f), FigmaBoundingBox(10f, 20f, 100f, 50f).validBounds())
    }

    /** A box without a coordinate, or with a size that cannot be used, has no edges. */
    @ParameterizedTest(name = "y={0} width={1} height={2}")
    @CsvSource(", 100, 50", "20, , 50", "20, 100, ", "NaN, 100, 50", "20, -1, 50")
    fun `gives no edges for an incomplete box`(y: Float?, width: Float?, height: Float?) {
        assertNull(FigmaBoundingBox(10f, y, width, height).validBounds())
    }

    /** A layer may cross an edge by the tolerance, but not by more. */
    @ParameterizedTest(name = "right edge at {0} -> {1}")
    @CsvSource("100, true", "101, true", "101.5, false")
    fun `holds a layer that crosses an edge by at most the tolerance`(right: Float, expected: Boolean) {
        val frame = DesignBounds(0f, 0f, 100f, 100f)

        assertEquals(expected, frame.holdsWithin(DesignBounds(10f, 10f, right, 90f), tolerancePx = 1f))
    }
}
