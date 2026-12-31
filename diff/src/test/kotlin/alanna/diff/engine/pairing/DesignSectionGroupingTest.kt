package alanna.diff.engine.pairing

import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * Tests for [DesignSectionGrouping]: loose layers of a design frame without Auto Layout are grouped into
 * one section per Compose container whose texts they hold.
 */
class DesignSectionGroupingTest {

    private fun designText(id: String, text: String): TextNode = TextNode(text, IrValue.Known(17f), id = id, name = text)

    private fun composeText(text: String): TextNode =
        TextNode(text, IrValue.Known(17f), textSourceKind = TextSourceKind.LITERAL)

    private fun column(vararg children: LayoutNode): ContainerNode =
        ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())

    // Design: a picture, a heading 49dp below it, a body text 10dp below that, and a button further down.
    private val picture = ContainerNode(
        IrValue.Unknown("No Auto Layout"),
        id = "picture",
        name = "Picture",
        children = listOf(LeafNode(LeafKind.GENERIC))
    )
    private val heading = designText("heading", "Heading")
    private val body = designText("body", "Body text")
    private val button = ContainerNode(
        IrValue.Unknown("No Auto Layout"),
        id = "button",
        name = "Button",
        children = listOf(designText("button-label", "Continue"))
    )
    private val bounds = mapOf(
        "picture" to DesignBounds(110f, 100f, 265f, 255f),
        "heading" to DesignBounds(35f, 304f, 343f, 345f),
        "body" to DesignBounds(60f, 355f, 315f, 395f),
        "button" to DesignBounds(17f, 600f, 358f, 662f),
        "list" to DesignBounds(19f, 440f, 356f, 700f)
    )
    private val hints = LayoutMatchHints(designBounds = bounds)

    // Compose: Column { Badge(); Text("Heading"); Text("Body text") } followed by Button { Text("Continue") }.
    private val content = column(
        ContainerNode(IrValue.Known(LayoutDirection.STACK), children = listOf(LeafNode(LeafKind.ICON))),
        composeText("Heading"),
        composeText("Body text")
    )
    private val composeButton = ContainerNode(IrValue.Known(LayoutDirection.STACK), children = listOf(composeText("Continue")))

    /** The column's section holds the picture above its texts, ordered top to bottom. */
    @Test
    fun `groups the layers of one column into a section`() {
        val sections = DesignSectionGrouping.group(listOf(button, body, picture, heading), listOf(content, composeButton), hints)

        assertEquals(listOf<LayoutNode>(picture, heading, body), sections.single().section.children)
    }

    /** The gaps between the section's layers are measured from their positions. */
    @Test
    fun `measures the gaps between the grouped layers`() {
        val sections = DesignSectionGrouping.group(listOf(button, body, picture, heading), listOf(content, composeButton), hints)

        assertEquals(IrValue.Known(Spacing.Variable(listOf(49f, 10f))), sections.single().section.spacing)
    }

    /**
     * Unclear cases are left to the normal pairing: a single text, both texts in one layer, a text
     * that also appears in another Compose container, or a column where one of its two texts changed.
     * In the last case the button has an icon next to its label, so the remaining-layers rule has two
     * candidates and stays out.
     */
    @ParameterizedTest
    @ValueSource(strings = ["single text", "one layer", "shared text", "changed text"])
    fun `leaves the layers ungrouped when the texts do not point to a run`(case: String) {
        val (figma, compose) = when (case) {
            "single text" -> listOf(picture, heading, body) to listOf(column(composeText("Heading")), composeButton)
            "one layer" -> {
                val block = ContainerNode(IrValue.Unknown("No Auto Layout"), id = "heading", children = listOf(heading, body))
                listOf(picture, block) to listOf(content)
            }
            "shared text" -> listOf(picture, heading, body) to listOf(content, column(composeText("Heading"), composeText("Other")))
            else -> listOf(picture, heading, body, button) to listOf(
                column(content.children[0], composeText("New heading"), composeText("Body text")),
                composeButton.copy(children = listOf(LeafNode(LeafKind.ICON), composeText("Continue")))
            )
        }

        assertEquals(emptyList(), DesignSectionGrouping.group(figma, compose, hints))
    }

    /** A layer between the anchors that holds another container's text stops the run. */
    @Test
    fun `does not run across a layer that belongs to another container`() {
        val between = button.copy(id = "between")
        val placed = LayoutMatchHints(designBounds = bounds + ("between" to DesignBounds(0f, 347f, 375f, 353f)))

        assertEquals(emptyList(), DesignSectionGrouping.group(listOf(picture, heading, between, body), listOf(content, composeButton), placed))
    }

    /**
     * `LazyColumn { item { Column { ... } }; items(...) }` gets a header section and the list layer,
     * so the header column and the loop each have their own design child.
     */
    @Test
    fun `builds a header section inside a lazy column section`() {
        val list = ContainerNode(IrValue.Unknown("No Auto Layout"), id = "list", name = "List", children = listOf(designText("row", "Row")))
        val lazyColumn = column(content, RepeatNode(listOf(column(TextNode("item.title", IrValue.Known(17f), textSourceKind = TextSourceKind.EXPRESSION)))))

        val section = DesignSectionGrouping.group(listOf(picture, heading, body, list), listOf(lazyColumn), hints).single().section

        val header = assertIs<ContainerNode>(section.children.first())
        assertEquals(listOf<LayoutNode>(picture, heading, body), header.children)
    }

    /**
     * The unordered aligner pairs the section with its Compose column. The column has padding, so it
     * cannot be opened into its children, e.g. `Column(Modifier.padding(top = 51.dp)) { ... }`.
     */
    @Test
    fun `pairs the section with its column during alignment`() {
        val padded = content.copy(padding = IrValue.Known(PaddingValues(topDp = 51f)))
        val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(heading, picture, body),
            composeChildren = listOf(padded),
            figmaDirection = IrValue.Unknown("No Auto Layout"),
            matchHints = hints
        ).steps

        val pair = assertIs<ChildAlignmentStep.MatchedPair>(steps.single())
        assertSame(padded, pair.compose)
    }

    /**
     * A section whose run starts with the Compose column's first child carries the union of its layers'
     * bounds. When the first child has no layer, e.g. a title kept in the design's navigation bar, the
     * run starts lower than the column, so no bounds are given.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `gives a section its bounds only when it starts with the column's first child`(withPicture: Boolean) {
        val layers = if (withPicture) listOf(picture, heading, body, button) else listOf(heading, body, button)

        val section = DesignSectionGrouping.group(layers, listOf(content, composeButton), hints).single()

        val expected = if (withPicture) DesignBounds(35f, 100f, 343f, 395f) else null
        assertEquals(expected, section.bounds)
    }

    // Compose: Column { Image(); Column { Text(question.text); Text("Hint") } }, whose texts mostly come from data.
    private val dataColumn = column(
        LeafNode(LeafKind.IMAGE),
        column(TextNode("question.text", IrValue.Known(22f), textSourceKind = TextSourceKind.EXPRESSION), composeText("Hint"))
    )
    private val hint = designText("hint", "Hint")
    private val dataBounds = LayoutMatchHints(
        designBounds = bounds + ("hint" to DesignBounds(35f, 355f, 120f, 373f))
    )

    /**
     * The only Compose container with several children takes the layers left by its siblings when
     * one of its own texts is among them. It is not formed when that text is missing, or when a second
     * container with several children could take the same layers.
     */
    @ParameterizedTest
    @ValueSource(strings = ["grouped", "text missing", "two containers"])
    fun `groups the remaining layers for the only container with several children`(case: String) {
        val layers = listOf(picture, heading, if (case == "text missing") body else hint)
        val compose = if (case == "two containers") listOf(dataColumn, column(LeafNode(LeafKind.ICON), LeafNode(LeafKind.ICON))) else listOf(dataColumn)

        val sections = DesignSectionGrouping.group(layers, compose, dataBounds)

        val expected = if (case == "grouped") listOf(picture, heading, hint) else null
        assertEquals(expected, sections.singleOrNull()?.members)
    }

    /**
     * In `Column { Image(); Column(Modifier.padding(top = 25.dp)) { ... } }` the space between the
     * picture and the next layer is the inner column's top padding, so the gap is the Compose gap and
     * the nested section gets the rest as its top padding.
     */
    @Test
    fun `compares the space above a padded inner column as its top padding`() {
        val inner = column(TextNode("question.text", IrValue.Known(22f), textSourceKind = TextSourceKind.EXPRESSION), composeText("Hint"))
            .copy(padding = IrValue.Known(PaddingValues(topDp = 49f)))
        val compose = column(LeafNode(LeafKind.IMAGE), inner)

        val section = DesignSectionGrouping.group(listOf(picture, heading, hint), listOf(compose), dataBounds).single().section

        val nested = assertIs<ContainerNode>(section.children.last())
        assertEquals(IrValue.Known(Spacing.Variable(listOf(0f))), section.spacing)
        assertEquals(49f, nested.padding.knownValue()?.topDp)
    }

    // Design: a top bar with a status bar and the heading, which the code writes as the first text of the column.
    private fun topBar(vararg children: LayoutNode) =
        ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), id = "bar", name = "Top bar", children = children.toList())

    private val statusBar = topBar(designText("clock", "9:41")).copy(id = "status", name = "Status bar")
    private val headingBar = topBar(statusBar, heading)

    @Test
    fun `groups the title of a top bar that the code does not have`() {
        val section = DesignSectionGrouping.group(listOf(headingBar, body, button), listOf(content, composeButton), hints).single()

        assertEquals(listOf<LayoutNode>(heading, body), section.section.children)
    }

    /** The bar has a partner through its title, so it must not be reported as missing. */
    @Test
    fun `counts the top bar as used when its title is grouped`() {
        val section = DesignSectionGrouping.group(listOf(headingBar, body, button), listOf(content, composeButton), hints).single()

        assertEquals(listOf<LayoutNode>(headingBar, body), section.members)
    }

    @ParameterizedTest
    @ValueSource(strings = ["top bar in the code", "button in the bar", "bottom bar"])
    fun `leaves a bar out when its title is not alone in the content`(case: String) {
        val codeBar = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(LeafNode(LeafKind.ICON)))
        val (bar, compose) = when (case) {
            "top bar in the code" -> headingBar to listOf(codeBar, content, composeButton)
            "button in the bar" -> topBar(LeafNode(LeafKind.ICON), heading) to listOf(content, composeButton)
            else -> headingBar.copy(name = "Bottom navigation") to listOf(content, composeButton)
        }
        val compositionHints = ComposeMatchHintsBuilder().apply {
            if (case == "top bar in the code") markNavigationRegion(codeBar, NavigationRegion.TOP)
        }.build()

        val sections = DesignSectionGrouping.group(listOf(bar, body, button), compose, hints.copy(compose = compositionHints))

        assertEquals(emptyList(), sections)
    }
}
