package alanna.core.ir.dump

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.FlowLimit
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class AsciiTreePrinterTest {

    @Test
    fun `shows flow spacing placement and only the limits that were declared`() {
        val node = ContainerNode(
            direction = LayoutDirection.HORIZONTAL,
            spacing = Spacing.Uniform(6f),
            flow = FlowLayout(lineSpacing = Spacing.Uniform(4f), lineArrangement = null, maxLines = FlowLimit(null))
        )

        assertEquals(
            "CONTAINER [HORIZONTAL] constraints=[H:HUG, V:HUG] spacing=6dp flow=wrap lineSpacing=4dp lineArrangement=unknown maxLines=unknown",
            node.toAsciiTree()
        )
    }

    @Test
    fun `shows unknown layout weight separately from the axis rules`() {
        val node = LeafNode(constraints = SizingConstraints(weight = LayoutWeight(null, false)))

        assertEquals(
            "LEAF [GENERIC] constraints=[H:HUG, V:HUG] layoutWeight=unknown (fill=false)",
            node.toAsciiTree()
        )
    }

    @Test
    fun `renders text source kind and declared line settings with unknown typography`() {
        // The title sets a line limit and ellipsis even though its size and weight are unknown.
        val title = TextNode(
            text = "book?.title",
            fontSizeSp = null,
            fontWeight = null,
            textSourceKind = TextSourceKind.EXPRESSION,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        assertEquals(
            "TEXT Expression(book?.title) constraints=[H:HUG, V:HUG] fontSize=unknown weight=unknown maxLines=1 overflow=Ellipsis",
            title.toAsciiTree()
        )
    }

    @Test
    fun `renders branches as separate groups and labels empty alternatives`() {
        val choice = ChoiceNode(
            listOf(ChoiceBranch(listOf(TextNode("Edit", 14f))), ChoiceBranch(emptyList()))
        )

        assertEquals(
            """
            CHOICE [2 branches] constraints=[H:HUG, V:HUG]
            ├── BRANCH 1
            │   └── TEXT "Edit" constraints=[H:HUG, V:HUG] fontSize=14sp
            └── BRANCH 2 (empty)
            """.trimIndent(),
            choice.toAsciiTree()
        )
    }

    @Test
    @DisplayName("Single container root renders without tree branch glyphs")
    fun singleContainerRootRendersWithoutBranches() {
        val root = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            name = "RootColumn",
            constraints = SizingConstraints(horizontal = SizingRule.FILL(), vertical = SizingRule.HUG)
        )

        val output = root.toAsciiTree()

        assertEquals("CONTAINER [VERTICAL] \"RootColumn\" constraints=[H:FILL, V:HUG]", output)
    }

    @Test
    @DisplayName("Container with children uses correct branch glyphs")
    fun containerWithChildrenUsesCorrectBranchGlyphs() {
        val root = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            children = listOf(
                TextNode(text = "First child", fontSizeSp = 16f),
                TextNode(text = "Middle child", fontSizeSp = 14f),
                TextNode(text = "Last child", fontSizeSp = 12f)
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

    @Test
    @DisplayName("Deeply nested hierarchy formats with correct indentation guides")
    fun nestedHierarchyFormatsWithCorrectIndentation() {
        val root = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            name = "Screen",
            children = listOf(
                ContainerNode(
                    direction = LayoutDirection.HORIZONTAL,
                    name = "HeaderRow",
                    children = listOf(
                        LeafNode(kind = LeafKind.ICON, name = "BackIcon"),
                        TextNode(text = "Title", fontSizeSp = 18f)
                    )
                ),
                TextNode(text = "Body text", fontSizeSp = 14f)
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

    @Test
    @DisplayName("Full metadata including spacing, padding, styles, and source location are formatted")
    fun fullMetadataFormatted() {
        val node = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            name = "Card",
            id = "1:42",
            spacing = Spacing.Uniform(16f),
            padding = PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 12f),
            constraints = SizingConstraints(
                horizontal = SizingRule.FILL(weight = 2f),
                vertical = SizingRule.FIXED(200f)
            ),
            style = StyleProperties(
                background = alanna.core.ir.BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF")),
                cornerRadius = CornerRadius.all(8f)
            ),
            sourceLocation = SourceLocation(file = "Card.kt", line = 25, column = 4),
            children = listOf(
                TextNode(
                    text = "Header text",
                    fontSizeSp = 20f,
                    fontWeight = 700,
                    color = ColorValue.Literal("#FF000000"),
                    sourceLocation = SourceLocation(file = "Card.kt", line = 27, column = 8)
                )
            )
        )

        val output = node.toAsciiTree()
        val lines = output.lines()

        val rootLine = lines[0]
        assertTrue(rootLine.contains("CONTAINER [VERTICAL] \"Card\" (id=1:42)"))
        assertTrue(rootLine.contains("constraints=[H:FILL(w=2), V:200dp]"))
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

    @Test
    @DisplayName("Token-based dimensions and symmetric padding are properly represented")
    fun tokenDimensionsAndPaddingRepresented() {
        val node = ContainerNode(
            direction = LayoutDirection.HORIZONTAL,
            padding = PaddingValues(topDp = 10f, startDp = 5f, endDp = 15f, bottomDp = 20f),
            spacing = Spacing.Token(DimensionValue.TokenRef("Spacing.medium", 16f))
        )

        val output = node.toAsciiTree()
        assertTrue(output.contains("spacing=Spacing.medium"))
        assertTrue(output.contains("padding=[L:5dp, T:10dp, R:15dp, B:20dp]"))
    }

    @Test
    @DisplayName("Non-zero decimal values retain their fractions in formatted output")
    fun nonZeroDecimalsRetainFractions() {
        val node = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            spacing = Spacing.Uniform(16.5f),
            padding = PaddingValues.all(12.25f),
            children = listOf(
                TextNode(text = "Subpixel", fontSizeSp = 14.5f)
            )
        )

        val output = node.toAsciiTree()
        assertTrue(output.contains("spacing=16.5dp"))
        assertTrue(output.contains("padding=12.25dp"))
        assertTrue(output.contains("fontSize=14.5sp"))
    }

    @Test
    @DisplayName("Verbose mode includes default zero spacing and padding")
    fun verboseModeIncludesZeroMetrics() {
        val node = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            name = "DefaultBox"
        )

        val nonVerboseOutput = node.toAsciiTree(verbose = false)
        assertFalse(nonVerboseOutput.contains("spacing=0dp"))
        assertFalse(nonVerboseOutput.contains("padding=0dp"))

        val verboseOutput = node.toAsciiTree(verbose = true)
        assertTrue(verboseOutput.contains("spacing=0dp"))
        assertTrue(verboseOutput.contains("padding=0dp"))
    }
}
