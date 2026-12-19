package alanna.core.ir.dump

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AsciiTreePrinterTest {

    /**
     * Checks that the ASCII printer shows flow spacing placement and only the limits that were declared.
     */
    @Test
    fun `shows flow spacing placement and only the limits that were declared`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(6f)),
            flow = FlowLayout(IrValue.Known(Spacing.Uniform(4f)), IrValue.Unknown(), maxLines = IrValue.Unknown())
        )

        assertEquals(
            "CONTAINER [HORIZONTAL] constraints=[H:absent, V:absent] spacing=6dp flow=wrap lineSpacing=4dp lineArrangement=unknown maxLines=unknown",
            node.toAsciiTree()
        )
    }

    /**
     * Checks that the ASCII printer shows a container's role before its layout metrics.
     */
    @Test
    fun `shows the container role before the layout metrics`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.SURFACE
        )

        assertEquals(
            "CONTAINER [VERTICAL] constraints=[H:absent, V:absent] role=SURFACE",
            node.toAsciiTree()
        )
    }

    /**
     * Checks that the ASCII printer shows unknown layout weight separately from the axis rules.
     */
    @Test
    fun `shows unknown layout weight separately from the axis rules`() {
        val node = LeafNode(constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Unknown(), IrValue.Known(false)))))

        assertEquals(
            "LEAF [GENERIC] constraints=[H:absent, V:absent] layoutWeight=unknown (fill=false)",
            node.toAsciiTree()
        )
    }

    /** The margin is shown after the padding, so inner and outer space can be told apart. */
    @Test
    fun `shows the margin after the padding`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues()),
            margin = IrValue.Known(PaddingValues.symmetric(horizontalDp = 8f))
        )

        assertTrue(node.toAsciiTree().endsWith("margin=[H:8dp, V:0dp]"), node.toAsciiTree())
    }

    /** The height bounds from `heightIn` or a button's minimum height follow the axis rules. */
    @Test
    fun `shows height bounds after the axis rules`() {
        val node = LeafNode(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG), minHeight = IrValue.Known(DimensionValue.Literal(40f))))

        assertEquals(
            "LEAF [GENERIC] constraints=[H:absent, V:HUG] heightBounds=[min=40dp, max=absent]",
            node.toAsciiTree()
        )
    }

    /**
     * Checks that the ASCII printer renders text source kind and declared line settings with unknown typography.
     */
    @Test
    fun `renders text source kind and declared line settings with unknown typography`() {
        // The title sets a line limit and ellipsis even though its size and weight are unknown.
        val title = TextNode(
            text = "book?.title",
            fontSizeSp = IrValue.Unknown(),
            fontWeight = IrValue.Unknown(),
            textSourceKind = TextSourceKind.EXPRESSION,
            maxLines = IrValue.Known(1),
            overflow = IrValue.Known(TextOverflow.Ellipsis)
        )

        assertEquals(
            "TEXT Expression(book?.title) constraints=[H:absent, V:absent] fontSize=unknown weight=unknown maxLines=1 overflow=Ellipsis align=unknown",
            title.toAsciiTree()
        )
    }

    /**
     * Checks that the ASCII printer renders branches as separate groups and labels empty alternatives.
     */
    @Test
    fun `renders branches as separate groups and labels empty alternatives`() {
        val choice = ChoiceNode(
            listOf(ChoiceBranch(listOf(TextNode("Edit", IrValue.Known(14f)))), ChoiceBranch(emptyList()))
        )

        assertEquals(
            """
            CHOICE [2 branches] constraints=[H:absent, V:absent]
            ├── BRANCH 1
            │   └── TEXT "Edit" constraints=[H:absent, V:absent] fontSize=14sp align=unknown
            └── BRANCH 2 (empty)
            """.trimIndent(),
            choice.toAsciiTree()
        )
    }

    /**
     * Checks that the ASCII printer formats RepeatNode with count and template child nodes.
     */
    @Test
    fun `renders RepeatNode with count and template child nodes`() {
        val repeatNode = RepeatNode(
            nodes = listOf(TextNode("Item", IrValue.Known(16f))),
            count = IrValue.Known(3)
        )

        assertEquals(
            """
            REPEAT [count=3] constraints=[H:absent, V:absent]
            └── TEXT "Item" constraints=[H:absent, V:absent] fontSize=16sp align=unknown
            """.trimIndent(),
            repeatNode.toAsciiTree()
        )
    }

    /**
     * Checks that a root with no children has no branch connector.
     */
    @Test
    fun `single container root renders without tree branch glyphs`() {
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "RootColumn",
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.HUG))
        )

        val output = root.toAsciiTree()

        assertEquals("CONTAINER [VERTICAL] \"RootColumn\" constraints=[H:FILL, V:HUG]", output)
    }

    /**
     * Checks the connectors for siblings and the last child in a container.
     */
    @Test
    fun `container with children uses correct branch glyphs`() {
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(text = "First child", fontSizeSp = IrValue.Known(16f)),
                TextNode(text = "Middle child", fontSizeSp = IrValue.Known(14f)),
                TextNode(text = "Last child", fontSizeSp = IrValue.Known(12f))
            )
        )

        val output = root.toAsciiTree()
        val lines = output.lines()

        assertEquals(4, lines.size)
        assertTrue(lines[0].startsWith("CONTAINER [VERTICAL]"))
        assertTrue(lines[1].startsWith("├── TEXT \"First child\""))
        assertTrue(lines[2].startsWith("├── TEXT \"Middle child\""))
        assertTrue(lines[3].startsWith("└── TEXT \"Last child\""))
    }

    /**
     * Checks that descendants are indented under their parent branches.
     */
    @Test
    fun `deeply nested hierarchy formats with correct indentation guides`() {
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Screen",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "HeaderRow",
                    children = listOf(
                        LeafNode(kind = LeafKind.ICON, name = "BackIcon"),
                        TextNode(text = "Title", fontSizeSp = IrValue.Known(18f))
                    )
                ),
                TextNode(text = "Body text", fontSizeSp = IrValue.Known(14f))
            )
        )

        val output = root.toAsciiTree()
        val lines = output.lines()

        assertEquals(5, lines.size)
        assertTrue(lines[0].contains("\"Screen\""))
        assertTrue(lines[1].startsWith("├── CONTAINER [HORIZONTAL] \"HeaderRow\""))
        assertTrue(lines[2].startsWith("│   ├── LEAF [ICON] \"BackIcon\""))
        assertTrue(lines[3].startsWith("│   └── TEXT \"Title\""))
        assertTrue(lines[4].startsWith("└── TEXT \"Body text\""))
    }

    /**
     * Checks the ASCII output for nodes with layout, style, typography, and source metadata.
     */
    @Test
    fun `full metadata including spacing, padding, styles, and source location are formatted`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card",
            id = "1:42",
            spacing = IrValue.Known(Spacing.Uniform(16f)),
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 12f)),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(2f))),
                vertical = IrValue.Known(SizingRule.FIXED(200f))
            ),
            style = StyleProperties(
                background = IrValue.Known(alanna.core.ir.BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF"))),
                cornerRadius = IrValue.Known(CornerRadius.all(8f))
            ),
            sourceLocation = SourceLocation(file = "Card.kt", line = 25, column = 4),
            children = listOf(
                TextNode(
                    text = "Header text",
                    fontSizeSp = IrValue.Known(20f),
                    fontWeight = IrValue.Known(700),
                    color = IrValue.Known(ColorValue.Literal("#FF000000")),
                    sourceLocation = SourceLocation(file = "Card.kt", line = 27, column = 8)
                )
            )
        )

        val output = node.toAsciiTree()
        val lines = output.lines()

        val rootLine = lines[0]
        assertTrue(rootLine.contains("CONTAINER [VERTICAL] \"Card\" (id=1:42)"))
        assertTrue(rootLine.contains("constraints=[H:FILL(fraction=2.0), V:200dp]"))
        assertTrue(rootLine.contains("spacing=16dp"))
        assertTrue(rootLine.contains("padding=[H:24dp, V:12dp]"))
        assertTrue(rootLine.contains("bg=#FFFFFFFF"))
        assertTrue(rootLine.contains("corner=8dp"))
        assertTrue(rootLine.contains("[Card.kt:25:4]"))

        val childLine = lines[1]
        assertTrue(childLine.contains("└── TEXT \"Header text\""))
        assertTrue(childLine.contains("fontSize=20sp"))
        assertTrue(childLine.contains("weight=700"))
        assertTrue(childLine.contains("color=#FF000000"))
        assertTrue(childLine.contains("[Card.kt:27:8]"))
    }

    /**
     * Checks that token names are shown for dimensions and padding.
     */
    @Test
    fun `token-based dimensions and symmetric padding are properly represented`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 5f, endDp = 15f, bottomDp = 20f)),
            spacing = IrValue.Known(Spacing.Token(DimensionValue.TokenRef("Spacing.medium", IrValue.Known(16f))))
        )

        val output = node.toAsciiTree()
        assertTrue(output.contains("spacing=Spacing.medium"))
        assertTrue(output.contains("padding=[L:5dp, T:10dp, R:15dp, B:20dp]"))
    }

    /**
     * Checks that fractional dimensions and text sizes retain their decimal values.
     */
    @Test
    fun `non-zero decimal values retain their fractions in formatted output`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(16.5f)),
            padding = IrValue.Known(PaddingValues.all(12.25f)),
            children = listOf(
                TextNode(text = "Subpixel", fontSizeSp = IrValue.Known(14.5f))
            )
        )

        val output = node.toAsciiTree()
        assertTrue(output.contains("spacing=16.5dp"))
        assertTrue(output.contains("padding=12.25dp"))
        assertTrue(output.contains("fontSize=14.5sp"))
    }

    /**
     * Checks that verbose output includes default zero spacing and padding.
     */
    @Test
    fun `verbose mode includes default zero spacing and padding`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "DefaultBox"
        )

        val nonVerboseOutput = node.toAsciiTree(verbose = false)
        assertFalse(nonVerboseOutput.contains("spacing=0dp"))
        assertFalse(nonVerboseOutput.contains("padding=0dp"))

        val verboseOutput = node.toAsciiTree(verbose = true)
        assertTrue(verboseOutput.contains("spacing=0dp"))
        assertTrue(verboseOutput.contains("padding=0dp"))
    }

    /**
     * Checks that a node that may be left out at runtime is marked optional after its header.
     */
    @Test
    fun `marks an optional node after its header`() {
        val node = LeafNode(kind = LeafKind.SPACER, isOptional = true)

        assertEquals("LEAF [SPACER] optional constraints=[H:absent, V:absent]", node.toAsciiTree())
    }

    /**
     * Checks that colours mark the node type, the role and unknown values, and leave the source location plain.
     */
    @Test
    fun `colours the type role and unknown values but not the source location`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.SURFACE,
            spacing = IrValue.Unknown("Spacing comes from a parameter"),
            sourceLocation = SourceLocation("Card.kt", 3, 5)
        )

        val output = node.toAsciiTree(ansiEnabled = true)

        assertEquals(
            "${CYAN}CONTAINER$RESET [VERTICAL] constraints=[H:absent, V:absent] ${MAGENTA}role=SURFACE$RESET " +
                "spacing=${YELLOW}unknown (Spacing comes from a parameter)$RESET ${SourceLocation("Card.kt", 3, 5).toBracketedString()}",
            output
        )
    }

    /**
     * Checks that the word unknown inside a quoted text preview is not coloured.
     */
    @Test
    fun `leaves quoted text uncoloured`() {
        val node = TextNode(text = "unknown", fontSizeSp = IrValue.Known(14f), name = "unknown (title)")

        val output = node.toAsciiTree(ansiEnabled = true)

        assertTrue(output.contains("$RESET \"unknown\" \"unknown (title)\" constraints="), output)
    }

    /**
     * Checks that the tree has no escape codes when colours are off.
     */
    @Test
    fun `adds no escape codes when colours are off`() {
        val node = ContainerNode(direction = IrValue.Unknown("No Auto Layout"), role = ContainerRole.LAYOUT, isOptional = true)

        assertFalse(node.toAsciiTree(ansiEnabled = false).contains('\u001B'))
    }

    private companion object {
        const val RESET = "\u001B[0m"
        const val CYAN = "\u001B[36m"
        const val MAGENTA = "\u001B[35m"
        const val YELLOW = "\u001B[33m"
    }
}
