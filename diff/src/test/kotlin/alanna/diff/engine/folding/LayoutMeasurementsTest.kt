package alanna.diff.engine.folding

import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.Spacing
import alanna.diff.engine.hasEqualPadding
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/**
 * Tests the small measurements that several folds and pairings share.
 */
class LayoutMeasurementsTest {

    /**
     * Checks when a list of gaps becomes one shared distance.
     */
    @ParameterizedTest
    @MethodSource("gapCases")
    fun `spacingFromGaps is uniform only for known equal gaps`(gaps: List<Float?>, expected: Spacing) {
        assertEquals(expected, spacingFromGaps(gaps))
    }

    /**
     * Checks that both edges of the axis must be readable and equal within the design rounding of 1dp.
     */
    @ParameterizedTest
    @MethodSource("paddingCases")
    fun `hasEqualPadding compares the two edges of the axis`(padding: PaddingValues, axis: LayoutAxis, expected: Boolean) {
        assertEquals(expected, hasEqualPadding(padding, axis))
    }

    companion object {
        @JvmStatic
        fun gapCases(): List<Arguments> = listOf(
            arguments(listOf(8f, 8f), Spacing.Uniform(8f)),
            arguments(listOf(8f, 12f), Spacing.Variable(listOf(8f, 12f))),
            arguments(listOf(8f, null), Spacing.Variable(listOf(8f, null))),
            arguments(listOf(null, 8f), Spacing.Variable(listOf(null, 8f))),
            arguments(emptyList<Float?>(), Spacing.Variable(emptyList()))
        )

        @JvmStatic
        fun paddingCases(): List<Arguments> = listOf(
            arguments(PaddingValues(topDp = 2f, bottomDp = 3f, startDp = 16f), LayoutAxis.VERTICAL, true),
            arguments(PaddingValues(topDp = 2f, bottomDp = 3f, startDp = 16f), LayoutAxis.HORIZONTAL, false),
            arguments(PaddingValues(topDp = 2f, bottomDp = 4f), LayoutAxis.VERTICAL, false),
            arguments(PaddingValues().withContribution(PaddingEdge.TOP, IrValue.Unknown()), LayoutAxis.VERTICAL, false)
        )
    }
}
