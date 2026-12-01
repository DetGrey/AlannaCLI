package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [RepeatNodeMatcher], verifying dynamic and fixed repeat template matching,
 * trailing sibling reservation, multi-node templates, and empty template edge cases.
 */
class RepeatNodeMatcherTest {

    private val matcher = RepeatNodeMatcher()

    private fun card(label: String): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        name = label,
        children = listOf(TextNode(text = label, fontSizeSp = IrValue.Known(14f)))
    )

    /** A margin frame does not turn a horizontal optional section into another vertical item. */
    @Test
    fun `leaves wrapped section for its optional sibling`() {
        val item = card("Item")
        val heading = card("Completed").copy(direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        val wrapper = item.copy(children = listOf(heading), padding = IrValue.Known(PaddingValues(topDp = 24f)))
        val following = item.copy(isOptional = true, children = listOf(heading))

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(item)),
            remainingFigma = listOf(item, wrapper),
            followingCompose = listOf(following)
        )

        assertEquals(1, result.consumedFigmaCount)
    }
    /**
     * Verifies that a dynamic RepeatNode consumes all consecutive matching Figma items
     * and stops before a trailing non-matching sibling.
     */
    @Test
    fun `matches all consecutive items for dynamic RepeatNode and stops before trailing sibling`() {
        val repeat = RepeatNode(nodes = listOf(card("Item")), count = IrValue.Unknown("Dynamic collection size"))
        val footerButton = TextNode(text = "Load More", fontSizeSp = IrValue.Known(14f))
        val figmaChildren = listOf(card("Item 1"), card("Item 2"), card("Item 3"), footerButton)

        val result = matcher.match(
            repeat = repeat,
            remainingFigma = figmaChildren,
            followingCompose = listOf(footerButton)
        )

        assertEquals(3, result.matchedGroups.size)
        assertEquals(3, result.consumedFigmaCount)
    }

    /**
     * Verifies that trailing required siblings of the same structural type are reserved
     * instead of being greedily swallowed by a dynamic RepeatNode.
     */
    @Test
    fun `reserves trailing required sibling of same node type instead of swallowing it`() {
        val repeat = RepeatNode(nodes = listOf(card("Item")), count = IrValue.Unknown())
        val footerCard = card("FooterCard")
        val figmaChildren = listOf(card("Item 1"), card("Item 2"), footerCard)

        val result = matcher.match(
            repeat = repeat,
            remainingFigma = figmaChildren,
            followingCompose = listOf(footerCard)
        )

        assertEquals(2, result.matchedGroups.size)
        assertEquals(2, result.consumedFigmaCount)
    }

    /**
     * Verifies that a multi-node template (e.g. Row followed by Divider) matches grouped iterations accurately.
     */
    @Test
    fun `matches multi-node repeat template across grouped Figma children`() {
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), name = "RowItem")
        val divider = LeafNode(kind = LeafKind.DIVIDER)
        val repeat = RepeatNode(nodes = listOf(row, divider), count = IrValue.Unknown())

        val result = matcher.match(
            repeat = repeat,
            remainingFigma = listOf(row, divider, row, divider),
            followingCompose = emptyList()
        )

        assertEquals(2, result.matchedGroups.size)
        assertEquals(4, result.consumedFigmaCount)
        assertEquals(2, result.matchedGroups[0].size)
    }

    /**
     * Verifies that a RepeatNode with a statically known count caps matched groups at that count.
     */
    @Test
    fun `caps matched iterations at statically known RepeatNode count`() {
        val repeat = RepeatNode(nodes = listOf(card("Star")), count = IrValue.Known(2))
        val figmaChildren = listOf(card("Star 1"), card("Star 2"), card("Star 3"))

        val result = matcher.match(
            repeat = repeat,
            remainingFigma = figmaChildren,
            followingCompose = emptyList()
        )

        assertEquals(2, result.matchedGroups.size)
        assertEquals(2, result.consumedFigmaCount)
    }

    /**
     * Verifies safe handling of empty templates and zero-count repeats without consuming Figma nodes.
     */
    @Test
    fun `returns empty match for empty template or zero known count`() {
        val emptyTemplate = RepeatNode(nodes = emptyList(), count = IrValue.Unknown())
        val zeroCount = RepeatNode(nodes = listOf(card("Item")), count = IrValue.Known(0))

        val emptyResult = matcher.match(emptyTemplate, listOf(card("Item 1")), emptyList())
        val zeroResult = matcher.match(zeroCount, listOf(card("Item 1")), emptyList())

        assertTrue(emptyResult.matchedGroups.isEmpty())
        assertEquals(0, emptyResult.consumedFigmaCount)
        assertTrue(zeroResult.matchedGroups.isEmpty())
        assertEquals(0, zeroResult.consumedFigmaCount)
    }

    /**
     * Verifies that RepeatNodeMatcher unwraps consecutive unstyled, zero-padded 1-child Figma
     * container wrappers around repeated TextNodes while returning the unwrapped leaf nodes (`RC-28`).
     */
    @Test
    fun `matches RepeatNode against consecutive unstyled 1-child Figma text wrappers`() {
        val repeat = RepeatNode(nodes = listOf(TextNode("Item", IrValue.Known(14f))), count = IrValue.Unknown())
        val firstWrapped = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Container",
            children = listOf(TextNode("Item 1", IrValue.Known(14f)))
        )
        val secondWrapped = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Container",
            children = listOf(TextNode("Item 2", IrValue.Known(14f)))
        )

        val result = matcher.match(
            repeat = repeat,
            remainingFigma = listOf(firstWrapped, secondWrapped),
            followingCompose = emptyList()
        )

        assertEquals(2, result.matchedGroups.size)
        assertEquals(2, result.consumedFigmaCount)
        assertEquals("Item 1", assertIs<TextNode>(result.matchedGroups[0].single()).text)
        assertEquals("Item 2", assertIs<TextNode>(result.matchedGroups[1].single()).text)
    }
}
