package alanna.diff.engine.folding

import alanna.core.ir.Spacing
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests how the folds read the distance between children with [fixedGaps]. */
class GapReadingTest {

    @ParameterizedTest
    @MethodSource("spacings")
    fun `reads one distance for each gap`(spacing: Spacing, count: Int, expected: List<Float?>?) {
        assertEquals(expected, spacing.fixedGaps(count))
    }

    companion object {
        @JvmStatic
        fun spacings(): List<Arguments> = listOf(
            arguments(Spacing.Uniform(8f), 2, listOf(8f, 8f)),
            arguments(Spacing.Uniform(8f), 0, emptyList<Float?>()),
            arguments(Spacing.Variable(listOf(4f, null)), 2, listOf(4f, null)),
            arguments(Spacing.Variable(listOf(4f, 8f)), 1, listOf(4f)),
            arguments(Spacing.Variable(listOf(4f)), 2, null)
        )
    }
}
