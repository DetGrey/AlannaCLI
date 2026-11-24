package alanna.diff.engine

import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.core.ir.transform.PreDiffWarning
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [ValidationContext] and [DiagnosticCollector], verifying tolerance invariants,
 * parent scope derivation, pre-diff warning storage, ordering, and repeat deduplication.
 */
class ValidationContextAndCollectorTest {

    /**
     * Verifies that ValidationContext defaults to 1.0 dp tolerance (FR-08) and empty pre-diff warnings.
     */
    @Test
    fun `ValidationContext uses 1dp default tolerance and preserves pre-diff warnings`() {
        val warning = PreDiffWarning.RedundantBoxWrapper(SourceLocation("Screen.kt", 12, 5))
        val context = ValidationContext(preDiffWarnings = listOf(warning))

        assertEquals(1.0f, context.toleranceDp)
        assertEquals(listOf(warning), context.preDiffWarnings)
        assertEquals(IrValue.Absent, context.parentDirection)
        assertTrue(context.nodePath.isEmpty())
    }

    /**
     * Verifies that ValidationContext rejects negative and non-finite tolerance values.
     */
    @ParameterizedTest(name = "rejects invalid tolerance {0}")
    @ValueSource(floats = [-0.1f, -5.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY])
    fun `ValidationContext rejects negative or non-finite toleranceDp`(invalidTolerance: Float) {
        assertFailsWith<IllegalArgumentException> {
            ValidationContext(toleranceDp = invalidTolerance)
        }
    }

    /**
     * Verifies that withParent returns a new immutable context with updated parentDirection,
     * nodePath, and parentSiblingCount.
     */
    @Test
    fun `withParent updates parentDirection and appends non-blank container labels`() {
        val root = ValidationContext(toleranceDp = 0.5f)
        val child = root.withParent(IrValue.Known(LayoutDirection.VERTICAL), "HeaderColumn", siblingCount = 3)
        val nested = child.withParent(IrValue.Unknown("No Auto Layout"), null)

        assertEquals(IrValue.Absent, root.parentDirection)
        assertEquals(null, root.parentSiblingCount)
        assertEquals(IrValue.Known(LayoutDirection.VERTICAL), child.parentDirection)
        assertEquals(listOf("HeaderColumn"), child.nodePath)
        assertEquals(3, child.parentSiblingCount)
        assertEquals(IrValue.Unknown("No Auto Layout"), nested.parentDirection)
        assertEquals(listOf("HeaderColumn"), nested.nodePath)
        assertEquals(null, nested.parentSiblingCount)
        assertEquals(0.5f, nested.toleranceDp)
    }

    /**
     * Verifies that ValidationContext rejects negative parentSiblingCount values (Fail-Fast).
     */
    @Test
    fun `ValidationContext rejects negative parentSiblingCount`() {
        assertFailsWith<IllegalArgumentException> {
            ValidationContext(parentSiblingCount = -1)
        }
    }

    /**
     * Verifies numerical dp tolerance evaluation on exact matches, inclusive boundaries,
     * and exceeding deltas using [ValidationContext.isWithinTolerance] (FR-08).
     */
    @ParameterizedTest(name = "expected={0}dp, actual={1}dp, tolerance={2}dp -> within={3}")
    @CsvSource(
        "16.0, 16.0, 1.0, true",
        "16.0, 17.0, 1.0, true",
        "16.0, 15.0, 1.0, true",
        "16.0, 17.01, 1.0, false",
        "16.0, 14.99, 1.0, false",
        "16.0, 16.0, 0.0, true",
        "16.0, 16.5, 0.0, false"
    )
    fun `isWithinTolerance evaluates dp delta inclusively around expected value`(
        expectedDp: Float,
        actualDp: Float,
        toleranceDp: Float,
        expectedWithin: Boolean
    ) {
        val context = ValidationContext(toleranceDp = toleranceDp)
        assertEquals(expectedWithin, context.isWithinTolerance(expectedDp, actualDp))
    }

    /**
     * Verifies that non-finite dp measurements safely return false in [ValidationContext.isWithinTolerance].
     */
    @Test
    fun `isWithinTolerance returns false for non-finite measurements`() {
        val context = ValidationContext(toleranceDp = 1.0f)
        assertFalse(context.isWithinTolerance(Float.NaN, 16f))
        assertFalse(context.isWithinTolerance(16f, Float.POSITIVE_INFINITY))
        assertTrue(ValidationContext(toleranceDp = 0f).isWithinTolerance(0f, 0f))
    }

    /**
     * Verifies that DiagnosticCollector preserves insertion order and reports severity flags accurately.
     */
    @Test
    fun `DiagnosticCollector preserves order and tracks error and warning flags`() {
        val collector = DiagnosticCollector()
        assertTrue(collector.isEmpty)
        assertFalse(collector.hasErrors)
        assertFalse(collector.hasWarnings)

        val warning = LayoutDiagnostic("CODE_SMELL", DiagnosticSeverity.WARNING, "Redundant Box")
        val error = LayoutDiagnostic("SPACING_MISMATCH", DiagnosticSeverity.ERROR, "Expected 16dp, found 12dp")
        collector.add(warning)
        collector.add(error)

        assertEquals(2, collector.size)
        assertTrue(collector.hasWarnings)
        assertTrue(collector.hasErrors)
        assertEquals(listOf(warning, error), collector.diagnostics())
    }

    /**
     * Verifies that addAllDeduplicated collapses identical repeat diagnostics while keeping distinct ones.
     */
    @Test
    fun `DiagnosticCollector deduplicates identical diagnostics within repeat scope`() {
        val collector = DiagnosticCollector()
        val seenKeys = linkedSetOf<DiagnosticCollector.DiagnosticKey>()
        val loc = SourceLocation("ListScreen.kt", 42, 9)

        val item1Diag = LayoutDiagnostic("PADDING_MISMATCH", DiagnosticSeverity.ERROR, "Pad mismatch", "16dp", "12dp", loc, "1:1", "Card 1")
        val item2Diag = LayoutDiagnostic("PADDING_MISMATCH", DiagnosticSeverity.ERROR, "Pad mismatch", "16dp", "12dp", loc, "1:2", "Card 2")
        val item3Different = LayoutDiagnostic("PADDING_MISMATCH", DiagnosticSeverity.ERROR, "Pad mismatch", "20dp", "12dp", loc, "1:3", "Card 3")

        collector.addAllDeduplicated(listOf(item1Diag), seenKeys)
        collector.addAllDeduplicated(listOf(item2Diag), seenKeys)
        collector.addAllDeduplicated(listOf(item3Different), seenKeys)

        val result = collector.diagnostics()
        assertEquals(2, result.size)
        assertEquals("16dp", result[0].expected)
        assertEquals("20dp", result[1].expected)
    }
}
