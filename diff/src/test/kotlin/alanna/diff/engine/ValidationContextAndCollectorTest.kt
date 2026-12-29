package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.core.ir.transform.PreDiffWarning
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.NotComparedCollector
import alanna.diff.shared.NotComparedValue
import alanna.diff.shared.ParentScope
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.isWithinDesignRounding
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
     * Verifies that ValidationContext defaults to 0.9 dp tolerance (FR-08) and empty pre-diff warnings.
     */
    @Test
    fun `ValidationContext uses 0_9dp default tolerance and preserves pre-diff warnings`() {
        val warning = PreDiffWarning.RedundantBoxWrapper(SourceLocation("Screen.kt", 12, 5))
        val context = ValidationContext(run = RunScope(preDiffWarnings = listOf(warning)))

        assertEquals(0.9f, context.run.toleranceDp)
        assertEquals(listOf(warning), context.run.preDiffWarnings)
        assertEquals(IrValue.Absent, context.parent.direction)
        assertTrue(context.parent.nodePath.isEmpty())
    }

    /**
     * Verifies that ValidationContext rejects negative and non-finite tolerance values.
     */
    @ParameterizedTest(name = "rejects invalid tolerance {0}")
    @ValueSource(floats = [-0.1f, -5.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY])
    fun `ValidationContext rejects negative or non-finite toleranceDp`(invalidTolerance: Float) {
        assertFailsWith<IllegalArgumentException> {
            ValidationContext(run = RunScope(toleranceDp = invalidTolerance))
        }
    }

    /**
     * Verifies that withParent returns a new immutable context with updated parentDirection,
     * nodePath, and parentSiblingCount.
     */
    @Test
    fun `withParent updates parentDirection and appends non-blank container labels`() {
        val root = ValidationContext(run = RunScope(toleranceDp = 0.5f))
        val child = root.withParent(IrValue.Known(LayoutDirection.VERTICAL), "HeaderColumn", siblingCount = 3)
        val nested = child.withParent(IrValue.Unknown("No Auto Layout"), null)

        assertEquals(IrValue.Absent, root.parent.direction)
        assertEquals(null, root.parent.siblingCount)
        assertEquals(IrValue.Known(LayoutDirection.VERTICAL), child.parent.direction)
        assertEquals(listOf("HeaderColumn"), child.parent.nodePath)
        assertEquals(3, child.parent.siblingCount)
        assertEquals(IrValue.Unknown("No Auto Layout"), nested.parent.direction)
        assertEquals(listOf("HeaderColumn"), nested.parent.nodePath)
        assertEquals(null, nested.parent.siblingCount)
        assertEquals(0.5f, nested.run.toleranceDp)
    }

    /**
     * Verifies that ValidationContext rejects negative parentSiblingCount values (Fail-Fast).
     */
    @Test
    fun `ValidationContext rejects negative parentSiblingCount`() {
        assertFailsWith<IllegalArgumentException> {
            ValidationContext(parent = ParentScope(siblingCount = -1))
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
        val context = ValidationContext(run = RunScope(toleranceDp = toleranceDp))
        assertEquals(expectedWithin, context.isWithinTolerance(expectedDp, actualDp))
    }

    /**
     * Verifies that non-finite dp measurements safely return false in [ValidationContext.isWithinTolerance].
     */
    @Test
    fun `isWithinTolerance returns false for non-finite measurements`() {
        val context = ValidationContext(run = RunScope(toleranceDp = 1.0f))
        assertFalse(context.isWithinTolerance(Float.NaN, 16f))
        assertFalse(context.isWithinTolerance(16f, Float.POSITIVE_INFINITY))
        assertTrue(ValidationContext(run = RunScope(toleranceDp = 0f)).isWithinTolerance(0f, 0f))
    }

    /**
     * With the default tolerance, a rounding difference below 1 dp matches and a difference of
     * exactly 1 dp does not, e.g. a `0.dp` divider against a 1dp design line.
     */
    @ParameterizedTest(name = "expected {0}dp, found {1}dp -> within={2}")
    @CsvSource("48, 47.99, true", "20.5, 20, true", "16, 16.9, true", "1, 0, false", "16, 17, false")
    fun `default tolerance accepts rounding below 1dp but not 1dp`(expected: Float, actual: Float, within: Boolean) {
        assertEquals(within, ValidationContext().isWithinTolerance(expected, actual))
    }

    /**
     * Reading the design allows the 1dp that Figma's odd-pixel split causes, e.g. 2dp above and 3dp
     * below a centred text, but not more. The allowance is fixed and does not follow `--tolerance`.
     */
    @ParameterizedTest(name = "{0}dp and {1}dp -> {2}")
    @CsvSource("2, 3, true", "3, 3.5, true", "2, 4, false")
    fun `reads the design within a fixed 1dp rounding`(first: Float, second: Float, within: Boolean) {
        assertEquals(within, isWithinDesignRounding(first, second))
    }

    /**
     * Verifies that DiagnosticCollector returns diagnostics in the order they were added.
     */
    @Test
    fun `DiagnosticCollector preserves insertion order`() {
        val collector = DiagnosticCollector()
        val warning = LayoutDiagnostic("CODE_SMELL", DiagnosticSeverity.WARNING, "Redundant Box")
        val error = LayoutDiagnostic("SPACING_MISMATCH", DiagnosticSeverity.ERROR, "Expected 16dp, found 12dp")

        collector.add(warning)
        collector.add(error)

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

    /**
     * Verifies that addAllInterleaved inserts out-of-order diagnostics at matching (line, column)
     * positions within a single file, preserves relative order for identical coordinates, and
     * appends diagnostics without a sourceLocation at the end.
     */
    @Test
    fun `DiagnosticCollector addAllInterleaved inserts same-file diagnostics by line and column`() {
        val collector = DiagnosticCollector()
        val first = LayoutDiagnostic("PADDING", DiagnosticSeverity.ERROR, "Line 18", sourceLocation = SourceLocation("Screen.kt", 18, 5))
        val samePosFirst = LayoutDiagnostic("SPACING", DiagnosticSeverity.ERROR, "Line 42 col 10 first", sourceLocation = SourceLocation("Screen.kt", 42, 10))
        collector.addAll(listOf(first, samePosFirst))

        val middle = LayoutDiagnostic("REDUNDANT_BOX", DiagnosticSeverity.WARNING, "Line 24", sourceLocation = SourceLocation("Screen.kt", 24, 5))
        val earlierCol = LayoutDiagnostic("TOKEN", DiagnosticSeverity.WARNING, "Line 42 col 4", sourceLocation = SourceLocation("Screen.kt", 42, 4))
        val samePosSecond = LayoutDiagnostic("OFFSET", DiagnosticSeverity.WARNING, "Line 42 col 10 second", sourceLocation = SourceLocation("Screen.kt", 42, 10))
        val unlocated = LayoutDiagnostic("UNLOCATED", DiagnosticSeverity.WARNING, "No source location", sourceLocation = null)

        collector.addAllInterleaved(listOf(middle, earlierCol, samePosSecond, unlocated))

        assertEquals(
            listOf(first, middle, earlierCol, samePosFirst, samePosSecond, unlocated),
            collector.diagnostics()
        )
    }

    /**
     * Verifies that addAllInterleaved preserves multi-file tree-traversal order across inlined
     * components while interleaving same-file diagnostics (including Windows backslash vs. forward
     * slash path variants) into their matching line positions.
     */
    @Test
    fun `DiagnosticCollector addAllInterleaved preserves multi-file tree order while interleaving per file`() {
        val collector = DiagnosticCollector()
        val screenHeader = LayoutDiagnostic("PADDING", DiagnosticSeverity.ERROR, "Screen header", sourceLocation = SourceLocation("app/src/Screen.kt", 18, 5))
        val inlinedCard = LayoutDiagnostic("SPACING", DiagnosticSeverity.ERROR, "Card spacing", sourceLocation = SourceLocation("app/src/components/HeaderCard.kt", 14, 9))
        val screenFooter = LayoutDiagnostic("OFFSET", DiagnosticSeverity.WARNING, "Screen footer", sourceLocation = SourceLocation("app/src/Screen.kt", 42, 5))
        collector.addAll(listOf(screenHeader, inlinedCard, screenFooter))

        val earlyScreen = LayoutDiagnostic("REDUNDANT_BOX", DiagnosticSeverity.WARNING, "Early screen box", sourceLocation = SourceLocation("app\\src\\Screen.kt", 10, 5))
        val earlyCard = LayoutDiagnostic("REDUNDANT_BOX", DiagnosticSeverity.WARNING, "Early card box", sourceLocation = SourceLocation("app/src/components/HeaderCard.kt", 8, 5))

        collector.addAllInterleaved(listOf(earlyScreen, earlyCard))

        assertEquals(
            listOf(earlyScreen, screenHeader, earlyCard, inlinedCard, screenFooter),
            collector.diagnostics()
        )
    }

    /**
     * Verifies that addAllInterleaved merges reverse-ordered incoming diagnostics across multiple
     * positions (placing exact-match coordinates after the existing line and before later lines)
     * and treats an empty collection as a no-op.
     */
    @Test
    fun `DiagnosticCollector addAllInterleaved merges reverse-ordered warnings and ignores empty input`() {
        val collector = DiagnosticCollector()
        val line10 = LayoutDiagnostic("RULE_A", DiagnosticSeverity.ERROR, "Line 10", sourceLocation = SourceLocation("Screen.kt", 10, 5))
        val line30 = LayoutDiagnostic("RULE_B", DiagnosticSeverity.ERROR, "Line 30", sourceLocation = SourceLocation("Screen.kt", 30, 5))
        collector.addAll(listOf(line10, line30))

        collector.addAllInterleaved(emptyList())
        assertEquals(listOf(line10, line30), collector.diagnostics())

        val line40 = LayoutDiagnostic("WARN_D", DiagnosticSeverity.WARNING, "Line 40", sourceLocation = SourceLocation("Screen.kt", 40, 5))
        val line20 = LayoutDiagnostic("WARN_C", DiagnosticSeverity.WARNING, "Line 20", sourceLocation = SourceLocation("Screen.kt", 20, 5))
        val sameAsLine10 = LayoutDiagnostic("WARN_B", DiagnosticSeverity.WARNING, "Line 10 match", sourceLocation = SourceLocation("Screen.kt", 10, 5))
        val line5 = LayoutDiagnostic("WARN_A", DiagnosticSeverity.WARNING, "Line 5", sourceLocation = SourceLocation("Screen.kt", 5, 1))

        collector.addAllInterleaved(listOf(line40, line20, sameAsLine10, line5))

        assertEquals(
            listOf(line5, line10, sameAsLine10, line20, line30, line40),
            collector.diagnostics()
        )
    }

    /**
     * Verifies that a value seen again at the same Compose location, e.g. once per loop item, is kept once.
     */
    @Test
    fun `NotComparedCollector keeps a repeated value at one location once`() {
        val collector = NotComparedCollector()
        val compose = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), sourceLocation = SourceLocation("Screen.kt", 12, 5))
        val firstItem = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "1:1")
        val secondItem = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "1:2")

        collector.add("text color", "Theme color 'primary' could not be resolved", firstItem, compose)
        collector.add("text color", "Theme color 'primary' could not be resolved", secondItem, compose)

        assertEquals(1, collector.values().size)
    }

    /**
     * Verifies that values without a Compose location are told apart by their Figma node.
     */
    @Test
    fun `NotComparedCollector keeps values without a location apart by Figma node`() {
        val collector = NotComparedCollector()
        val compose = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))

        collector.add("spacing", "Figma value is unknown", ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "1:1"), compose)
        collector.add("spacing", "Figma value is unknown", ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "1:2"), compose)

        assertEquals(listOf("1:1", "1:2"), collector.values().map { it.figmaNodeId })
    }

    /**
     * Verifies that compareOrNote records an unknown side with its reason and returns no comparison.
     */
    @Test
    fun `compareOrNote records an unknown value with its reason`() {
        val context = ValidationContext()
        val figma = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "1:1", name = "Card")
        val compose = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), sourceLocation = SourceLocation("Card.kt", 8, 5))

        val comparison = context.compareOrNote("spacing", figma, compose, IrValue.Known(8f), IrValue.Unknown("Spacing comes from a parameter"))

        assertEquals(null, comparison)
        assertEquals(
            listOf(NotComparedValue("spacing", "Spacing comes from a parameter", SourceLocation("Card.kt", 8, 5), "1:1", "Card")),
            context.run.notCompared.values()
        )
    }

    /**
     * Verifies that compareOrNote leaves known and absent values out of the not-compared list.
     */
    @ParameterizedTest(name = "compose value {0}")
    @ValueSource(strings = ["known", "absent"])
    fun `compareOrNote records nothing for known or absent values`(composeKind: String) {
        val context = ValidationContext()
        val node = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        val composeValue: IrValue<Float> = if (composeKind == "known") IrValue.Known(8f) else IrValue.Absent

        context.compareOrNote("spacing", node, node, IrValue.Known(8f), composeValue)

        assertTrue(context.run.notCompared.values().isEmpty())
    }
}
