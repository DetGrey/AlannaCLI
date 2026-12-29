package alanna.diff.engine.pairing

import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.IrConformanceDiffVisitor
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.RuleIds
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import alanna.diff.testutils.textWithoutFontSize
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tests how the visitor handles content and a bottom bar grouped under an imported Figma frame.
 */
class ScaffoldContentAlignmentTest {
    /**
     * Verifies that each design section reaches its own Compose counterpart.
     */
    @ParameterizedTest
    @CsvSource("summary, Summary", "item-1, Item", "item-2, Item", "action-panel, Panel")
    fun `visits each opened section against its own Compose counterpart`(figmaId: String, composeName: String) {
        val fixture = createScreen()

        assertEquals(composeName, diff(fixture).pairs[figmaId])
    }

    /** Keeps the grouped content projection when the summary is visible in a conditional item. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `matches a visible optional summary using the same evidence as a required summary`(usePrefixes: Boolean) {
        val fixture = createScreen(
            designButton = if (usePrefixes) "Begin" else "Continue",
            usePricePrefixes = usePrefixes,
            optionalSummary = true
        )

        val pairs = diff(fixture).pairs
        assertEquals(mapOf("summary" to "Summary", "item-1" to "Item", "action-panel" to "Panel"),
            pairs.filterKeys { it in setOf("summary", "item-1", "action-panel") })
    }

    /** Keeps the grouped list and footer paired when the conditional summary is absent from the design. */
    @Test
    fun `matches the repeated section and footer when the summary is hidden`() {
        val result = diff(createScreen(optionalSummary = true, hideSummary = true))

        assertEquals(mapOf("item-1" to "Item", "action-panel" to "Panel"),
            result.pairs.filterKeys { it == "item-1" || it == "action-panel" })
    }

    /**
     * Verifies that moving the summary after the list produces an order-related mismatch.
     */
    @Test
    fun `reports a moved section when positions establish a visible order`() {
        val result = diff(createScreen(summaryAfterItems = true))

        val orderFinding = result.diagnostics.single {
            it.ruleId == RuleIds.CHILD_ORDER_MISMATCH
        }
        assertEquals("summary", orderFinding.figmaNodeId)
    }

    /**
     * Verifies that absent or overlapping bounds leave the comparison independent of layer order.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `matches sections by content when their visual order is unclear`(missingBounds: Boolean) {
        val fixture = createScreen(
            summaryAfterItems = true,
            summaryBounds = if (missingBounds) null else DesignVerticalBounds(10f, 55f)
        )

        assertEquals("Summary", diff(fixture).pairs["summary"])
    }

    /**
     * Verifies that a removed bottom bar remains visible as an unmatched design section.
     */
    @Test
    fun `reports a missing bottom bar without consuming it as a repeated item`() {
        val result = diff(createScreen(omitBottomBar = true))

        assertTrue(result.diagnostics.any {
            it.ruleId == RuleIds.MISSING_NODE_ERROR && it.figmaNodeId == "panel-margin"
        })
    }

    /**
     * Verifies that a frame adding a visual effect cannot be bypassed by the projection.
     */
    @Test
    fun `keeps a shell that adds decoration`() {
        val result = diff(createScreen(openGrouping = false))

        assertFalse(result.pairs.containsKey("action-panel"))
    }

    /**
     * Preserves each section pairing when the price summary loses its exact button-text match.
     */
    @ParameterizedTest
    @CsvSource("summary, Summary", "item-1, Item", "action-panel, Panel")
    fun `matches sections after identifying the price section by two template prefixes`(figmaId: String, composeName: String) {
        val fixture = createScreen(designButton = "Begin", usePricePrefixes = true)

        assertEquals(composeName, diff(fixture).pairs[figmaId])
    }

    /**
     * Keeps the original frame when two sections contain the same price labels.
     */
    @Test
    fun `leaves the price section unresolved when two design sections share the template prefixes`() {
        val fixture = createScreen(designButton = "Begin", usePricePrefixes = true, duplicateSummary = true)

        assertFalse(diff(fixture).pairs.containsKey("action-panel"))
    }

    /**
     * Records visited pairs and the diagnostics produced by the actual comparison visitor.
     */
    private fun diff(fixture: ScreenFixture): Comparison {
        val pairs = mutableMapOf<String, String?>()
        val engine = ConformanceDiffEngine(
            IrConformanceDiffVisitor(nodePairEvaluator = { figma, compose, _ ->
                figma.id?.let { pairs[it] = compose.name }
                emptyList()
            })
        )
        return Comparison(pairs, engine.diff(fixture.figma, fixture.compose, ValidationContext(run = RunScope(matchHints = fixture.hints))))
    }

    /**
     * Builds a Figma parent with layer order different from its visible order and an embedded bottom bar.
     */
    private fun createScreen(
        summaryAfterItems: Boolean = false,
        summaryBounds: DesignVerticalBounds? = DesignVerticalBounds(10f, 40f),
        omitBottomBar: Boolean = false,
        openGrouping: Boolean = true,
        designButton: String = "Continue",
        usePricePrefixes: Boolean = false,
        duplicateSummary: Boolean = false,
        optionalSummary: Boolean = false,
        hideSummary: Boolean = false
    ): ScreenFixture {
        val composeHints = ComposeMatchHintsBuilder()
        val designPrices = if (usePricePrefixes) listOf(textWithoutFontSize("Expected total: 180"), textWithoutFontSize("Potential deals: 32")) else emptyList()
        val summary = section("summary", "Summary", textWithoutFontSize(designButton), *designPrices.toTypedArray())
        val items = section(
            "list", "Items",
            section("item-1", "First", textWithoutFontSize("Item label")),
            section("item-2", "Second", textWithoutFontSize("Item label"))
        )
        val panel = section("action-panel", "Actions", textWithoutFontSize("Add"), textWithoutFontSize("Amount"))
        val panelMargin = frame("panel-margin", panel)
        val scaffoldHeader = section("header", "Header", textWithoutFontSize("Heading"))
        val sections = (if (hideSummary) listOf(items, panelMargin) else listOf(items, summary, panelMargin)) +
            if (duplicateSummary) listOf(summary.copy(id = "duplicate-summary")) else emptyList()
        val design = section("screen", "Screen", scaffoldHeader, section("main", "Main",
            frame("shell", *sections.toTypedArray())
        ))

        val composePrices = if (usePricePrefixes) {
            listOf(template("Expected total: ", composeHints), template("Potential deals: ", composeHints))
        } else emptyList()
        val summaryItem = section(null, "Summary", textWithoutFontSize("Continue"), *composePrices.toTypedArray())
            .copy(isOptional = optionalSummary)
        val repeatingItem = RepeatNode(nodes = listOf(section(null, "Item", textWithoutFontSize("Item label"))))
        val content = if (summaryAfterItems) listOf(repeatingItem, summaryItem) else listOf(summaryItem, repeatingItem)
        val composeChildren = buildList {
            add(scaffoldHeader.copy(id = null))
            add(section(null, "LazyColumn").copy(role = ContainerRole.LAZY_LIST, children = content))
            if (!omitBottomBar) {
                val footer = section(null, "Panel", textWithoutFontSize("Add"), textWithoutFontSize("Amount"))
                composeHints.markBottomBar(footer)
                add(footer)
            }
        }
        val designHints = mapOf(
            "shell" to DesignSectionHints(null, openGrouping),
            "summary" to DesignSectionHints(summaryBounds, false),
            "list" to DesignSectionHints(DesignVerticalBounds(45f, 90f), true),
            "panel-margin" to DesignSectionHints(null, true)
        )
        return ScreenFixture(
            design,
            section(null, "Scaffold").copy(role = ContainerRole.SCAFFOLD, children = composeChildren),
            LayoutMatchHints(designHints, composeHints.build())
        )
    }

    /**
     * Creates a vertical section.
     */
    private fun section(id: String?, name: String, vararg children: LayoutNode): ContainerNode =
        ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), id = id, name = name, children = children.toList())

    /**
     * Creates an unstyled frame without Auto Layout.
     */
    private fun frame(id: String, vararg children: LayoutNode): ContainerNode =
        ContainerNode(
            IrValue.Unknown("No Auto Layout"), id = id, children = children.toList()
        )

    /**
     * Creates a text node whose value begins with a known label and ends with a runtime expression.
     */
    private fun template(prefix: String, collect: ComposeMatchHintsBuilder): TextNode {
        val expression = "\"$prefix\${amount()}\""
        collect.recordTextPrefix(expression, prefix)
        return TextNode(expression, IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
    }

    private data class ScreenFixture(
        val figma: ContainerNode,
        val compose: ContainerNode,
        val hints: LayoutMatchHints
    )
    private data class Comparison(val pairs: Map<String, String?>, val diagnostics: List<LayoutDiagnostic>)
}
