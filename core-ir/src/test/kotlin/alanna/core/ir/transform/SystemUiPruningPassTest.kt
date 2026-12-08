package alanna.core.ir.transform

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [pruneSystemUiNodes], verifying depth-bounded OS system-chrome removal
 * while preserving root containers, domain components, and deep subtrees (NFR-07).
 */
class SystemUiPruningPassTest {

    /**
     * Verifies that known OS status-bar and home-indicator overlay names are pruned at depth 1 and 2.
     */
    @ParameterizedTest(name = "prunes top-level system-UI node named '{0}'")
    @ValueSource(
        strings = [
            "Status Bar",
            "StatusBar",
            "StatusBar / iPhone 13",
            "Home Indicator",
            "HomeIndicator",
            "System Navigation Bar"
        ]
    )
    fun `prunes known system-UI overlays at depth 1 and depth 2`(systemUiName: String) {
        val nestedOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = systemUiName
        )
        val card = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card",
            children = listOf(TextNode("Title", IrValue.Known(16f)), nestedOverlay)
        )
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Screen",
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), name = systemUiName),
                card
            )
        )

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes())
        assertEquals(1, pruned.children.size)
        val prunedCard = assertIs<ContainerNode>(pruned.children.single())
        assertEquals(1, prunedCard.children.size)
        assertEquals("Title", assertIs<TextNode>(prunedCard.children.single()).text)
    }

    /**
     * A dedicated inset band may be excluded only if it contains no separate application content.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `recognizes an isolated platform band without hiding application text`(containsApplicationText: Boolean) {
        val band = ContainerNode(
            id = "1:3",
            direction = IrValue.Unknown(),
            children = listOf(
                LeafNode(name = "Status Bar", kind = LeafKind.ICON),
                if (containsApplicationText) TextNode("Title", IrValue.Known(16f)) else LeafNode(kind = LeafKind.GENERIC)
            )
        )
        val row = ContainerNode(id = "1:4", direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        val shell = ContainerNode(
            id = "1:2", name = "Top Navigation", direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(band, row)
        )
        val root = ContainerNode(id = "1:1", direction = IrValue.Unknown(), children = listOf(shell))
        val hints = LayoutMatchHints(mapOf(
            "1:2" to DesignSectionHints(DesignVerticalBounds(0f, 104f), false),
            "1:3" to DesignSectionHints(DesignVerticalBounds(0f, 48f), false),
            "1:4" to DesignSectionHints(DesignVerticalBounds(48f, 104f), true)
        ))

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes(matchHints = hints))
        val children = assertIs<ContainerNode>(pruned.children.single()).children

        assertEquals(if (containsApplicationText) listOf("1:3", "1:4") else listOf("1:4"), children.map { it.id })
    }

    /**
     * A vector shape counts as band decoration only when it is a full-width backdrop at the band's top.
     * A small icon of the same kind keeps the band in scope.
     */
    @ParameterizedTest(name = "vector shape {0} dp wide removes band: {1}")
    @CsvSource("375, true", "24, false")
    fun `treats only a full-width vector shape as a band backdrop`(shapeWidthDp: Float, expectPruned: Boolean) {
        val band = ContainerNode(
            id = "1:3",
            direction = IrValue.Unknown(),
            children = listOf(
                LeafNode(name = "Status Bar", kind = LeafKind.ICON),
                LeafNode(id = "1:5", kind = LeafKind.ICON)
            )
        )
        val row = ContainerNode(id = "1:4", direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        val shell = ContainerNode(
            id = "1:2", name = "Top Navigation", direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(band, row)
        )
        val root = ContainerNode(id = "1:1", direction = IrValue.Unknown(), children = listOf(shell))
        val hints = LayoutMatchHints(mapOf(
            "1:2" to DesignSectionHints(DesignVerticalBounds(0f, 110f), false, widthDp = 375f),
            "1:3" to DesignSectionHints(DesignVerticalBounds(0f, 54f), false),
            "1:4" to DesignSectionHints(DesignVerticalBounds(54f, 110f), true),
            // The backdrop may extend below the band, as a sheet background does.
            "1:5" to DesignSectionHints(DesignVerticalBounds(0f, 68f), false, widthDp = shapeWidthDp)
        ))

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes(matchHints = hints))
        val children = assertIs<ContainerNode>(pruned.children.single()).children

        assertEquals(if (expectPruned) listOf("1:4") else listOf("1:3", "1:4"), children.map { it.id })
    }

    /**
     * Verifies that domain components whose names merely contain status-bar words or sit deeper
     * than `maxDepth` are preserved.
     */
    @Test
    fun `preserves root node, domain components containing status bar, and nodes beyond maxDepth`() {
        val deepStatusBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Status Bar"
        )
        val innerRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "InnerRow",
            children = listOf(deepStatusBar)
        )
        val orderStatusBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Order Status Bar",
            children = listOf(innerRow)
        )
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Status Bar",
            children = listOf(orderStatusBar)
        )

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes(maxDepth = 2))
        assertEquals(1, pruned.children.size)
        val preservedOrderBar = assertIs<ContainerNode>(pruned.children.single())
        assertEquals("Order Status Bar", preservedOrderBar.name)
        val preservedInner = assertIs<ContainerNode>(preservedOrderBar.children.single())
        assertEquals(1, preservedInner.children.size)
    }

    /**
     * Verifies that system-UI pruning traverses into ChoiceNode branches and RepeatNode templates.
     */
    @Test
    fun `prunes system-UI overlays inside ChoiceNode and RepeatNode`() {
        val statusBar = LeafNode(kind = LeafKind.GENERIC, name = "Status Bar")
        val content = TextNode("Body", IrValue.Known(14f))
        val choice = ChoiceNode(branches = listOf(ChoiceBranch(listOf(statusBar, content))))
        val repeat = RepeatNode(nodes = listOf(statusBar, content))
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(choice, repeat)
        )

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes(maxDepth = 2))
        val prunedChoice = assertIs<ChoiceNode>(pruned.children[0])
        assertEquals(listOf(content), prunedChoice.branches.single().nodes)
        val prunedRepeat = assertIs<RepeatNode>(pruned.children[1])
        assertEquals(listOf(content), prunedRepeat.nodes)
    }

    /**
     * Builds a root with one top-level container of [heightDp] holding the given [texts] and an icon.
     */
    private fun rootWithTopBar(heightDp: Float, texts: List<String>): ContainerNode {
        val bar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Container",
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(heightDp))),
            children = texts.map { TextNode(it, IrValue.Known(12f)) } + LeafNode(kind = LeafKind.ICON)
        )
        val body = TextNode("Body", IrValue.Known(14f))
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Screen",
            children = listOf(bar, body)
        )
    }

    /**
     * Verifies that a generic-named, short top container with one clock text and icons is pruned.
     */
    @Test
    fun `prunes generic-named status bar with clock text and icons`() {
        val pruned = assertIs<ContainerNode>(rootWithTopBar(24f, listOf("09:41")).pruneSystemUiNodes())
        assertEquals(listOf("Body"), pruned.children.map { (it as TextNode).text })
    }

    /**
     * Verifies that tall containers, extra texts, or non-clock texts are kept.
     */
    @ParameterizedTest(name = "keeps top container with height {0} and texts {1}")
    @MethodSource("keptTopBars")
    fun `keeps top container that is not a status bar`(heightDp: Float, texts: List<String>) {
        val pruned = assertIs<ContainerNode>(rootWithTopBar(heightDp, texts).pruneSystemUiNodes())
        assertEquals(2, pruned.children.size)
    }

    /** Original bounds locate an unnamed bar inside a top-screen overlay. */
    @ParameterizedTest
    @ValueSource(floats = [0f, 60f])
    fun `prunes the generic bar only at the screen top`(barTop: Float) {
        val root = rootWithTopBar(24f, listOf("09:41")).copy(id = "screen")
        val bar = assertIs<ContainerNode>(root.children.first()).copy(
            id = "bar",
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG))
        )
        val header = root.copy(id = "header", isOverlay = true, children = listOf(bar))
        val screen = root.copy(children = listOf(header, root.children.last()))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "screen" to DesignSectionHints(DesignVerticalBounds(0f, 800f), false),
                "header" to DesignSectionHints(DesignVerticalBounds(0f, 100f), false),
                "bar" to DesignSectionHints(DesignVerticalBounds(barTop, barTop + 24f), false, heightDp = 24f)
            )
        )

        val pruned = assertIs<ContainerNode>(screen.pruneSystemUiNodes(matchHints = hints))
        val prunedHeader = assertIs<ContainerNode>(pruned.children.first())

        assertEquals(if (barTop == 0f) emptyList() else listOf(bar), prunedHeader.children)
    }

    /** A clock by itself or alongside a non-icon leaf is ordinary content. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `keeps clock with no status icons`(addGenericLeaf: Boolean) {
        val root = rootWithTopBar(24f, listOf("09:41"))
        val bar = assertIs<ContainerNode>(root.children.first())
        val leaves = bar.children.filterIsInstance<TextNode>()
        val changedBar = bar.copy(children = if (addGenericLeaf) leaves + LeafNode(kind = LeafKind.GENERIC) else leaves)
        val screen = root.copy(children = listOf(changedBar, root.children.last()))

        assertEquals(screen, screen.pruneSystemUiNodes())
    }
    companion object {
        /** Top-bar variants that must not be treated as an OS status bar. */
        @JvmStatic
        fun keptTopBars(): List<Arguments> = listOf(
            Arguments.of(56f, listOf("09:41")),
            Arguments.of(24f, listOf("09:41", "Inbox")),
            Arguments.of(24f, listOf("Title")),
            Arguments.of(24f, emptyList<String>())
        )
    }
}
