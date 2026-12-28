package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.IrConformanceDiffVisitor
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.NodePairEvaluator
import alanna.diff.engine.RunScope
import alanna.diff.engine.ValidationContext
import alanna.diff.rules.SpacingToleranceRule
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Verifies generalized sibling-margin matching and outer spacing across both bottom-bar forms and
 * general vertical containers wrapping multi-row Material surfaces.
 */
class SiblingMarginAlignmentTest {
    private val surface = StyleProperties(
        background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))),
        cornerRadius = IrValue.Known(CornerRadius.all(24f))
    )

    /**
     * Checks that each Figma row reaches its own Compose row.
     */
    @ParameterizedTest
    @CsvSource("upper, Add row", "lower, Price row")
    fun `compares the two rows at the correct depth`(id: String, composeName: String) {
        assertEquals(composeName, compare().pairs[id])
    }

    /**
     * Checks that the remaining row is not used as a counterpart for the deleted row.
     */
    @ParameterizedTest
    @ValueSource(ints = [0, 1])
    fun `reports which row is missing`(missingRow: Int) {
        val missingId = listOf("upper", "lower")[missingRow]

        assertTrue(compare(missingRow = missingRow).diagnostics.any {
            it.ruleId == IrConformanceDiffVisitor.RULE_MISSING_NODE_ERROR && it.figmaNodeId == missingId
        })
    }

    /**
     * Checks that only a confirmed shadow is omitted from the form's content.
     */
    @ParameterizedTest
    @CsvSource("true, false", "false, true")
    fun `reports an independent visible layer but not a confirmed shadow`(confirmedShadow: Boolean, expected: Boolean) {
        val reportsLayer = compare(confirmedShadow = confirmedShadow).diagnostics.any {
            it.ruleId == IrConformanceDiffVisitor.RULE_MISSING_NODE_ERROR && it.figmaNodeId == "surface-layer"
        }

        assertEquals(expected, reportsLayer)
    }

    /**
     * Checks that the margin comparison respects tolerance and excludes interior padding.
     */
    @ParameterizedTest
    @CsvSource("10, 0", "10.5, 0", "14, 1")
    fun `checks the visible gap before the form`(composeGap: Float, expectedFindings: Int) {
        val actual = compare(composeGap = composeGap).diagnostics.count {
            it.ruleId == SpacingToleranceRule.SPACING_MISMATCH && it.figmaNodeId == "form" && it.expected == "10dp"
        }

        assertEquals(expectedFindings, actual)
    }

    /** A Surface's outer padding forms the gap; its inner Row padding belongs inside the paint. */
    @Test
    fun `compares the outer Surface gap separately from the contents`() {
        val findings = compare(composeGap = 8f, surfacePrevious = true).diagnostics
            .filter { it.ruleId == SpacingToleranceRule.SPACING_MISMATCH }

        assertEquals(listOf("10dp" to "8dp"), findings.map { it.expected to it.actual })
    }

    /**
     * Checks that a gap is evaluated only if the previous control is paired.
     */
    @Test
    fun `skips outer gap when there is no preceding control`() {
        assertTrue(compare(omitPrevious = true, composeGap = 14f).diagnostics.none {
            it.ruleId == SpacingToleranceRule.SPACING_MISMATCH && it.figmaNodeId == "form"
        })
    }

    /**
     * Recovers the correct footer alternative when another branch was selected after one form row was removed.
     */
    @Test
    fun `recovers a footer alternative with one matching row and matching paint`() {
        val summary = column("summary", listOf(text("Summary")))
        val items = column("list", listOf(column("first", emptyList()), column("second", emptyList())))
        val designForm = column("form", listOf(row("upper", "Add item"), row("lower", "Price")), surface)
        val margin = column("margin", listOf(designForm)).copy(padding = IrValue.Known(PaddingValues(topDp = 10f)))
        val designFooter = column("design-footer", listOf(margin))
        val grouping = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            id = "shell",
            children = listOf(items, summary, designFooter)
        )
        val main = column("main", listOf(grouping))
        val repeated = RepeatNode(nodes = listOf(column("list item", emptyList())))
        val lazyList = column("compose-list", listOf(summary, repeated)).copy(role = ContainerRole.LAZY_LIST)
        val reducedForm = column("reduced", listOf(row("upper", "Add item")), surface)
        val correctFooter = column("correct", listOf(reducedForm))
        val otherFooter = column("other", listOf(text("Other")))
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(otherFooter)), ChoiceBranch(listOf(correctFooter))))
        val scaffold = column("scaffold", listOf(lazyList, choice))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "list" to DesignSectionHints(null, true),
                "shell" to DesignSectionHints(null, true),
                "margin" to DesignSectionHints(null, true)
            ),
            compose = ComposeMatchHintsBuilder().also { it.markBottomBar(choice) }.build()
        )
        val steps = listOf(
            ChildAlignmentStep.MatchedPair(main, lazyList),
            ChildAlignmentStep.UnmatchedCompose(otherFooter)
        )

        val matchedFooter = ScaffoldContentAlignment.align(steps, scaffold, hints)
            .filterIsInstance<ChildAlignmentStep.MatchedPair>().single { it.figma === designFooter }

        assertSame(correctFooter, matchedFooter.compose)
    }

    /**
     * Verifies that a 2-layer Compose Material Card wrapping an inner padded Column with the two
     * form rows folds cleanly in SiblingMarginAlignment against Figma's painted two-row form.
     */
    @Test
    fun `folds Card wrapping padded Column inside Scaffold bottom bar against two-row Figma form`() {
        val summary = column("summary", listOf(text("Summary")))
        val items = column("list", listOf(column("first", emptyList()), column("second", emptyList())))
        val designForm = column("form", listOf(row("upper", "Add item..."), row("lower", "Price (kr.)")), surface)
            .copy(padding = IrValue.Known(PaddingValues.all(8f)))
        val margin = column("margin", listOf(designForm)).copy(padding = IrValue.Known(PaddingValues(topDp = 10f)))
        val designFooter = column("design-footer", listOf(margin))
        val grouping = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            id = "shell",
            children = listOf(items, summary, designFooter)
        )
        val main = column("main", listOf(grouping))
        val repeated = RepeatNode(nodes = listOf(column("list item", emptyList())))
        val lazyList = column("compose-list", listOf(summary, repeated)).copy(role = ContainerRole.LAZY_LIST)
        val composeCardForm = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card", role = ContainerRole.SURFACE,
            style = surface,
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "Column", role = ContainerRole.LAYOUT,
                    padding = IrValue.Known(PaddingValues.all(8f)),
                    children = listOf(row("Add row", "Add item..."), row("Price row", "Price (kr.)"))
                )
            )
        )
        val composeFooter = column("footer", listOf(composeCardForm))
        val scaffold = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Scaffold", role = ContainerRole.SCAFFOLD, children = listOf(lazyList, composeFooter))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "list" to DesignSectionHints(null, true),
                "shell" to DesignSectionHints(null, true),
                "margin" to DesignSectionHints(null, true)
            ),
            compose = ComposeMatchHintsBuilder().also { it.markBottomBar(composeFooter) }.build()
        )
        val pairs = mutableMapOf<String, String?>()
        val engine = ConformanceDiffEngine(nodePairEvaluator = { expected, actual, _ ->
            expected.id?.let { pairs[it] = actual.name }
            emptyList()
        })

        engine.diff(column("screen", listOf(main)), scaffold, ValidationContext(run = RunScope(matchHints = hints)))
        assertEquals("Add row", pairs["upper"])
        assertEquals("Price row", pairs["lower"])
    }

    /**
     * Verifies that SiblingMarginAlignment works outside bottom bars on a regular vertical Column
     * with a preceding Card and a 3-row wrapped section.
     */
    @Test
    fun `aligns general non-bottomBar Card and three-row wrapped section`() {
        val header = row("header", "Header").copy(style = surface)
        val section = column(
            "section",
            listOf(row("r1", "Title"), row("r2", "Subtitle"), row("r3", "Action")),
            surface
        )
        val margin = column("margin", listOf(section)).copy(padding = IrValue.Known(PaddingValues(topDp = 12f)))
        val design = column("content", listOf(header, margin))

        val composeHeader = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card", role = ContainerRole.SURFACE,
            style = surface,
            padding = IrValue.Known(PaddingValues(bottomDp = 8f)),
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            children = listOf(row("HeaderRow", "Header"))
        )
        val composeSection = column("compose-section", listOf(row("C1", "Title"), row("C2", "Subtitle"), row("C3", "Action")), surface)
        val compose = column("compose-content", listOf(composeHeader, composeSection))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "margin" to DesignSectionHints(null, true),
                "header" to DesignSectionHints(DesignVerticalBounds(0f, 40f), false),
                "section" to DesignSectionHints(DesignVerticalBounds(52f, 180f), false)
            )
        )

        val diagnostics = ConformanceDiffEngine(nodePairEvaluator = NodePairEvaluator.NO_OP)
            .diff(design, compose, ValidationContext(run = RunScope(matchHints = hints)))

        assertTrue(diagnostics.any {
            it.ruleId == SpacingToleranceRule.SPACING_MISMATCH && it.expected == "12dp" && it.actual == "8dp"
        })
    }

    /**
     * Visits a design and Compose footer and records the pairs reached by the comparison.
     */
    private fun compare(
        missingRow: Int? = null,
        confirmedShadow: Boolean = true,
        composeGap: Float = 10f,
        omitPrevious: Boolean = false,
        surfacePrevious: Boolean = false
    ): Comparison {
        val labels = listOf("Add item...", "Price (kr.)")
        val designRows = listOf(row("upper", labels[0]), row("lower", labels[1]))
        val composeRows = listOf(row("Add row", labels[0]), row("Price row", labels[1]))
        val form = column("form", listOf(LeafNode(id = "surface-layer", isOverlay = true)) + designRows, surface)
        val margin = column("margin", listOf(form)).copy(padding = IrValue.Known(PaddingValues(topDp = 10f)))
        val review = row("review", "Review").copy(style = surface)
        val design = column("design", listOf(review, margin))

        val composeForm = column("details", composeRows.filterIndexed { index, _ -> index != missingRow }, surface)
            .copy(padding = IrValue.Known(PaddingValues.all(10f)))
        val reviewPlaceholder = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(text("Review")),
            padding = IrValue.Known(PaddingValues(bottomDp = composeGap))
        )
        val reviewControl = if (surfacePrevious) {
            val control = reviewPlaceholder.copy(
                name = "Surface",
                role = ContainerRole.SURFACE,
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                style = surface,
                sourceLocation = SourceLocation("Review.kt", 12, 4),
                children = listOf(row("Row", "Review").copy(role = ContainerRole.LAYOUT, padding = IrValue.Known(PaddingValues(bottomDp = 7f))))
            )
            ChoiceNode(listOf(ChoiceBranch(listOf(control)), ChoiceBranch(emptyList())))
        } else reviewPlaceholder
        val footer = column("footer", if (omitPrevious) listOf(composeForm) else listOf(reviewControl, composeForm))
        val composeHints = ComposeMatchHintsBuilder().also { it.markBottomBar(footer) }.build()
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "margin" to DesignSectionHints(null, true),
                "review" to DesignSectionHints(DesignVerticalBounds(0f, 48f), false),
                "form" to DesignSectionHints(
                    DesignVerticalBounds(58f, 174f), false,
                    if (confirmedShadow) setOf("surface-layer") else emptySet()
                )
            ),
            compose = composeHints
        )
        val pairs = mutableMapOf<String, String?>()
        val engine = ConformanceDiffEngine(nodePairEvaluator = { expected, actual, _ ->
            expected.id?.let { pairs[it] = actual.name }
            emptyList()
        })
        val diagnostics = engine.diff(design, footer, ValidationContext(run = RunScope(matchHints = hints)))
        return Comparison(pairs, diagnostics)
    }

    /** Creates a vertical panel with optional paint. */
    private fun column(id: String, children: List<LayoutNode>, style: StyleProperties = StyleProperties()): ContainerNode =
        ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), id = id, children = children, style = style)

    /** Creates a horizontal row with a visible hint. */
    private fun row(name: String, label: String): ContainerNode =
        ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), id = name, name = name, children = listOf(text(label)))

    /** Creates a plain visible label. */
    private fun text(label: String): TextNode = TextNode(label, IrValue.Absent)

    private data class Comparison(val pairs: Map<String, String?>, val diagnostics: List<LayoutDiagnostic>)
}
