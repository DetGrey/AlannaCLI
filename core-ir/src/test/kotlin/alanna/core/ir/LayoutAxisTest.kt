package alanna.core.ir

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Tests that each axis reads its own side of the constraints and bounds. Every value differs, so a swapped
 * width and height is found.
 */
class LayoutAxisTest {
    private val node = LeafNode(
        kind = LeafKind.IMAGE,
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(1f)),
            vertical = IrValue.Known(SizingRule.FIXED(2f)),
            minWidth = IrValue.Known(DimensionValue.Literal(3f)),
            minHeight = IrValue.Known(DimensionValue.Literal(4f)),
            maxWidth = IrValue.Known(DimensionValue.Literal(5f)),
            maxHeight = IrValue.Known(DimensionValue.Literal(6f)),
            widthLocation = SourceLocation("Screen.kt", 7, 1),
            heightLocation = SourceLocation("Screen.kt", 8, 1)
        )
    )
    private val bounds = DesignBounds(left = 10f, top = 20f, right = 110f, bottom = 70f)

    /**
     * Checks the sizing rule read on each axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, 1", "VERTICAL, 2")
    fun `sizingOf reads the axis`(axis: LayoutAxis, expectedDp: Float) {
        assertEquals(expectedDp, axis.sizingOf(node).fixedDpOrNull())
    }

    /**
     * Checks the lower and upper bound read on each axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, 3, 5", "VERTICAL, 4, 6")
    fun `size bounds are read on the axis`(axis: LayoutAxis, minDp: Float, maxDp: Float) {
        val expected = listOf(minDp, maxDp).map { IrValue.Known(DimensionValue.Literal(it)) }
        assertEquals<List<IrValue<DimensionValue>>>(expected, listOf(axis.minBoundOf(node), axis.maxBoundOf(node)))
    }

    /**
     * Checks the source line read on each axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, 7", "VERTICAL, 8")
    fun `sizeLocationOf reads the axis`(axis: LayoutAxis, expectedLine: Int) {
        assertEquals(SourceLocation("Screen.kt", expectedLine, 1), axis.sizeLocationOf(node))
    }

    /**
     * Checks the edges and the length of a design frame on each axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, 10, 110, 100", "VERTICAL, 20, 70, 50")
    fun `design bounds are read on the axis`(axis: LayoutAxis, start: Float, end: Float, length: Float) {
        assertEquals(listOf(start, end, length), listOf(axis.startOf(bounds), axis.endOf(bounds), axis.lengthOf(bounds)))
    }

    /**
     * Checks that a stack and an unread direction have no main axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, HORIZONTAL", "VERTICAL, VERTICAL", "STACK,", ",")
    fun `of returns the main axis of a direction`(direction: LayoutDirection?, expected: LayoutAxis?) {
        assertEquals(expected, LayoutAxis.of(direction))
    }

    /**
     * Checks that a stack counts as vertical when its alignment is read, although it has no main axis.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, HORIZONTAL", "VERTICAL, VERTICAL", "STACK, VERTICAL", ",")
    fun `ofPrimaryAlignment returns the axis of the primary alignment`(direction: LayoutDirection?, expected: LayoutAxis?) {
        assertEquals(expected, LayoutAxis.ofPrimaryAlignment(direction))
    }

    /**
     * Checks that each axis points to the other one.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, VERTICAL", "VERTICAL, HORIZONTAL")
    fun `opposite returns the other axis`(axis: LayoutAxis, expected: LayoutAxis) {
        assertEquals(expected, axis.opposite)
    }

    /**
     * Checks that padding on the other axis does not count, and that a padded edge on the axis does.
     */
    @ParameterizedTest
    @CsvSource(
        "HORIZONTAL, TOP, true", "HORIZONTAL, BOTTOM, true", "HORIZONTAL, START, false", "HORIZONTAL, END, false",
        "VERTICAL, START, true", "VERTICAL, END, true", "VERTICAL, TOP, false", "VERTICAL, BOTTOM, false"
    )
    fun `isZeroOn reads only the edges of the axis`(axis: LayoutAxis, paddedEdge: PaddingEdge, expected: Boolean) {
        assertEquals(expected, PaddingValues().withEdge(paddedEdge, 4f).isZeroOn(axis))
    }

    /**
     * Checks that an edge that could not be read is not taken as zero.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL", "VERTICAL")
    fun `isZeroOn is false for an unreadable edge`(axis: LayoutAxis) {
        assertFalse(PaddingValues().withContribution(axis.endEdge, IrValue.Unknown()).isZeroOn(axis))
    }
}
