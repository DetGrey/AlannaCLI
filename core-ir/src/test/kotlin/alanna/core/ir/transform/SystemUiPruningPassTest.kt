package alanna.core.ir.transform

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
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
            "System / Status Bar",
            "System / System / Status Bar",
            "iOS / Home Indicator",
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
        val navTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Navigation / AppTopBar"
        )
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Status Bar",
            children = listOf(orderStatusBar, navTopBar)
        )

        val pruned = assertIs<ContainerNode>(root.pruneSystemUiNodes(maxDepth = 2))
        assertEquals(2, pruned.children.size)
        val preservedOrderBar = assertIs<ContainerNode>(pruned.children[0])
        assertEquals("Order Status Bar", preservedOrderBar.name)
        assertEquals("Navigation / AppTopBar", assertIs<ContainerNode>(pruned.children[1]).name)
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
    private fun fixedHeight(dp: Float) = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(dp)))

    /** A 24 dp band at the bottom of the screen holding only a 4 dp handle, as in Android gesture navigation. */
    private fun gestureBar(barHeight: Float = 24f, handle: LayoutNode = LeafNode(constraints = fixedHeight(4f))) =
        ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Navigation bar",
            constraints = fixedHeight(barHeight),
            children = listOf(handle)
        )

    private fun screenEndingWith(vararg bottom: LayoutNode) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        name = "Screen",
        children = listOf(TextNode("Body", IrValue.Known(14f))) + bottom
    )

    /**
     * Verifies that an Android gesture bar at the bottom of the screen is pruned, also when an
     * overlay such as a FAB follows it in the layer list.
     */
    @ParameterizedTest(name = "prunes gesture bar, overlay after it: {0}")
    @ValueSource(booleans = [false, true])
    fun `prunes a gesture bar at the bottom of the screen`(overlayAfter: Boolean) {
        val fab = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), name = "FAB", isOverlay = true)
        val screen = if (overlayAfter) screenEndingWith(gestureBar(), fab) else screenEndingWith(gestureBar())

        val pruned = assertIs<ContainerNode>(screen.pruneSystemUiNodes())

        assertEquals(screen.children.filterNot { it.name == "Navigation bar" }, pruned.children)
    }

    /**
     * Verifies that bars that are not a gesture bar stay: a bottom navigation with icons, a bar that
     * is too tall, a tall shape instead of a handle, and a gesture-like bar that is not the last child.
     */
    @ParameterizedTest(name = "keeps bottom band: {0}")
    @MethodSource("keptBottomBands")
    fun `keeps a bottom band that is not a gesture bar`(case: String, screen: ContainerNode) {
        assertEquals(screen, screen.pruneSystemUiNodes())
    }

    /** Verifies that design bounds keep a gesture-like band that does not end at the screen bottom. */
    @ParameterizedTest(name = "band ending at {0} dp on an 800 dp screen is pruned: {1}")
    @CsvSource("800, true", "700, false")
    fun `uses design bounds for the screen bottom`(barBottom: Float, expectPruned: Boolean) {
        val bar = gestureBar().copy(id = "bar")
        val screen = screenEndingWith(bar).copy(id = "screen")
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "screen" to DesignSectionHints(DesignVerticalBounds(0f, 800f), false),
                "bar" to DesignSectionHints(DesignVerticalBounds(barBottom - 24f, barBottom), false, heightDp = 24f)
            )
        )

        val pruned = assertIs<ContainerNode>(screen.pruneSystemUiNodes(matchHints = hints))

        assertEquals(if (expectPruned) 1 else 2, pruned.children.size)
    }

    companion object {
        @JvmStatic
        fun keptBottomBands(): List<Arguments> {
            val test = SystemUiPruningPassTest()
            val bottomNavigation = test.gestureBar(barHeight = 24f, handle = LeafNode(kind = LeafKind.ICON, constraints = test.fixedHeight(4f)))
            return listOf(
                Arguments.of("icon instead of handle", test.screenEndingWith(bottomNavigation)),
                Arguments.of("band taller than 24 dp", test.screenEndingWith(test.gestureBar(barHeight = 48f))),
                Arguments.of("shape taller than a handle", test.screenEndingWith(test.gestureBar(handle = LeafNode(constraints = test.fixedHeight(20f))))),
                Arguments.of("not the last flow child", test.screenEndingWith(test.gestureBar(), TextNode("Footer", IrValue.Known(12f))))
            )
        }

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
