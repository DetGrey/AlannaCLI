package alanna.core.ir.transform

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import org.junit.jupiter.params.ParameterizedTest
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
}
