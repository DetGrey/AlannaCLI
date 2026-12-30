package alanna.diff.shared

import alanna.core.ir.IrValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Unit tests for [compareIrValue], verifying all 3-state [IrValue] combinations (NFR-07).
 */
class IrValueComparisonTest {

    /**
     * Verifies that any [IrValue.Unknown] on either side always produces [IrValueComparison.Skipped]
     * to prevent false-positive layout errors (NFR-07).
     */
    @ParameterizedTest(name = "skips comparison when figma={0}, compose={1}")
    @MethodSource("unknownSkipCases")
    fun `skips comparison whenever either IrValue side is Unknown`(
        figma: IrValue<Float>,
        compose: IrValue<Float>,
        expectedReason: String
    ) {
        val result = compareIrValue(figma, compose)
        val skipped = assertIs<IrValueComparison.Skipped>(result)
        assertEquals(expectedReason, skipped.reason)
    }

    /**
     * Verifies that two [IrValue.Known] values yield [IrValueComparison.BothKnown] carrying both payloads.
     */
    @Test
    fun `returns BothKnown when both Figma and Compose values are Known`() {
        val result = compareIrValue(IrValue.Known(16f), IrValue.Known(12f))
        val bothKnown = assertIs<IrValueComparison.BothKnown<Float>>(result)
        assertEquals(16f, bothKnown.figma)
        assertEquals(12f, bothKnown.compose)
    }

    /**
     * Verifies that two [IrValue.Absent] values yield [IrValueComparison.BothAbsent].
     */
    @Test
    fun `returns BothAbsent when both Figma and Compose values are Absent`() {
        val result = compareIrValue<Float>(IrValue.Absent, IrValue.Absent)
        assertIs<IrValueComparison.BothAbsent>(result)
    }

    /**
     * Verifies that a [IrValue.Known] paired with [IrValue.Absent] yields [IrValueComparison.PresenceMismatch].
     */
    @ParameterizedTest(name = "presence mismatch for figma={0}, compose={1}")
    @MethodSource("presenceMismatchCases")
    fun `returns PresenceMismatch when one side is Known and the other is Absent`(
        figma: IrValue<Float>,
        compose: IrValue<Float>
    ) {
        val result = compareIrValue(figma, compose)
        val mismatch = assertIs<IrValueComparison.PresenceMismatch<Float>>(result)
        assertEquals(figma, mismatch.figma)
        assertEquals(compose, mismatch.compose)
    }

    /**
     * Verifies that compareKnown returns BothKnown when both values are Known and null for
     * Unknown, Absent, or PresenceMismatch combinations.
     */
    @Test
    fun `compareKnown returns BothKnown only when both sides are Known`() {
        val known = compareKnown(IrValue.Known(16f), IrValue.Known(12f))
        val bothKnown = assertIs<IrValueComparison.BothKnown<Float>>(known)
        assertEquals(16f, bothKnown.figma)
        assertEquals(12f, bothKnown.compose)

        assertNull(compareKnown(IrValue.Unknown("x"), IrValue.Known(12f)))
        assertNull(compareKnown(IrValue.Known(16f), IrValue.Absent))
        assertNull(compareKnown<Float>(IrValue.Absent, IrValue.Absent))
    }

    companion object {
        /**
         * Supplies the cases for `skips comparison whenever either IrValue side is Unknown`.
         */
        @JvmStatic
        fun unknownSkipCases(): List<Arguments> = listOf(
            Arguments.of(
                IrValue.Unknown("Figma container lacks Auto Layout direction"),
                IrValue.Known(16f),
                "Figma container lacks Auto Layout direction"
            ),
            Arguments.of(
                IrValue.Known(16f),
                IrValue.Unknown("Unresolved dimension token"),
                "Unresolved dimension token"
            ),
            Arguments.of(
                IrValue.Unknown("Figma unknown"),
                IrValue.Unknown("Compose unknown"),
                "Figma unknown"
            ),
            Arguments.of(
                IrValue.Unknown(null),
                IrValue.Absent,
                "Design value is unknown"
            ),
            Arguments.of(
                IrValue.Absent,
                IrValue.Unknown(null),
                "Compose value is unknown"
            )
        )

        /**
         * Supplies the cases for `returns PresenceMismatch when one side is Known and the other is Absent`.
         */
        @JvmStatic
        fun presenceMismatchCases(): List<Arguments> = listOf(
            Arguments.of(IrValue.Known(8f), IrValue.Absent),
            Arguments.of(IrValue.Absent, IrValue.Known(8f))
        )
    }
}
