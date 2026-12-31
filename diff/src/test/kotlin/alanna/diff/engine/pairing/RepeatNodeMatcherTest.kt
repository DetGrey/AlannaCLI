package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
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
     * A design layer named as a navigation bar, e.g. `Tab Bar` after a list, is taken as a list item
     * only when the repeated Compose item is marked as the same navigation region.
     */
    @ParameterizedTest(name = "template marked as bottom bar: {0}, consumed {1}")
    @CsvSource("false, 2", "true, 3")
    fun `takes a named navigation bar only for a template marked as that region`(
        templateIsBottomBar: Boolean,
        expectedConsumed: Int
    ) {
        val item = card("Item")
        val hints = ComposeMatchHintsBuilder().apply {
            if (templateIsBottomBar) markNavigationRegion(item, NavigationRegion.BOTTOM)
        }.build()

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(item), count = IrValue.Unknown()),
            remainingFigma = listOf(card("Item 1"), card("Item 2"), card("Tab Bar")),
            requiredTrailingSlots = 0,
            requiredSiblings = emptyList(),
            matchHints = LayoutMatchHints(compose = hints)
        )

        assertEquals(expectedConsumed, result.consumedFigmaCount)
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
     * container wrappers around repeated TextNodes while returning the unwrapped leaf nodes.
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

    /**
     * An optional section after a loop, e.g. `if (staples.isNotEmpty()) PantrySection()`, takes the
     * last design node when its template text explains the design label and the loop item does not.
     */
    @ParameterizedTest(name = "template beginning recorded: {0}, consumed {1}")
    @CsvSource("true, 2", "false, 3")
    fun `leaves the last design node to an optional section whose text explains it`(
        hasTemplatePrefix: Boolean,
        expectedConsumed: Int
    ) {
        val pantryText = TextNode("\"Pantry staples not added (\$count)\"", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION)
        val category = card("Item").copy(
            children = listOf(TextNode("category.title", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION))
        )
        val pantry = card("Item").copy(children = listOf(pantryText), isOptional = true)
        val hints = ComposeMatchHintsBuilder().apply {
            if (hasTemplatePrefix) recordTextPrefix(pantryText.text, "Pantry staples not added (")
        }.build()

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(category), count = IrValue.Unknown()),
            remainingFigma = listOf(card("Fruits"), card("Meat"), card("Pantry staples not added (4)")),
            requiredTrailingSlots = 0,
            requiredSiblings = emptyList(),
            matchHints = LayoutMatchHints(compose = hints),
            optionalSiblings = listOf(pantry)
        )

        assertEquals(expectedConsumed, result.consumedFigmaCount)
    }

    /**
     * `categories.forEach { Category(it) }; if (a) Others(); if (b) Card { Done() }`, where the design draws a card
     * after the categories. The texts come from data. A last section without a background is a category.
     */
    @ParameterizedTest(name = "background in the design: {0}, consumed {1}")
    @CsvSource("true, 2", "false, 3")
    fun `leaves a painted last section to a later optional sibling with a background`(isPainted: Boolean, expectedConsumed: Int) {
        val paint = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))
        val section = card("Item").copy(
            style = StyleProperties(),
            children = listOf(TextNode("category.title", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION))
        )
        val design = card("Fruits").copy(style = StyleProperties())

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(section), count = IrValue.Unknown()),
            remainingFigma = listOf(design, design, if (isPainted) design.copy(style = paint) else design),
            followingCompose = listOf(section.copy(isOptional = true), section.copy(isOptional = true, style = paint))
        )

        assertEquals(expectedConsumed, result.consumedFigmaCount)
    }

    /**
     * A loop whose template ends with an optional divider matches `[item, divider]` when a divider
     * is present and `item` when the divider is omitted (such as on the final item or when Figma
     * omits dividers between rows).
     */
    @Test
    fun `matches repeat iterations when optional trailing divider is omitted on final item`() {
        val row = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(TextNode("Meal", IrValue.Known(16f)))
        )
        val dividerWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            isOptional = true,
            children = listOf(LeafNode(kind = LeafKind.DIVIDER))
        )
        val figmaDivider = LeafNode(kind = LeafKind.DIVIDER)

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(row, dividerWrapper)),
            remainingFigma = listOf(row, figmaDivider, row, row),
            followingCompose = emptyList()
        )

        assertEquals(3, result.matchedGroups.size)
        assertEquals(listOf(2, 1, 1), result.matchedGroups.map { it.size })
        assertEquals(4, result.consumedFigmaCount)
    }

    /** A header text for a group of rows. */
    private fun header(label: String): TextNode = TextNode(text = label, fontSizeSp = IrValue.Known(14f))

    /** `groups.forEach { Header(it); it.rows.forEach { Row(...) } }` takes each header with all of its rows. */
    @Test
    fun `gives each header the rows of the loop inside the loop`() {
        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(header("group"), RepeatNode(nodes = listOf(card("row"))))),
            remainingFigma = listOf(header("One"), card("a"), card("b"), card("c"), header("Two"), card("d")),
            followingCompose = emptyList()
        )

        assertEquals(listOf(4, 2), result.matchedGroups.map { it.size })
        assertEquals(6, result.consumedFigmaCount)
    }

    /** The inner loop stops at its known count and leaves layers for the siblings declared after the outer loop. */
    @ParameterizedTest(name = "inner count {0}, siblings after {1} -> consumed {2}")
    @CsvSource("2, 0, 3", ", 1, 3", ", 0, 4")
    fun `limits the loop inside a loop by its count and the siblings after it`(
        innerCount: Int?,
        followerCount: Int,
        expectedConsumed: Int
    ) {
        val count: IrValue<Int> = innerCount?.let { IrValue.Known(it) } ?: IrValue.Unknown("dynamic")
        val rows = RepeatNode(nodes = listOf(card("row")), count = count)

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(header("group"), rows)),
            remainingFigma = listOf(header("One"), card("a"), card("b"), card("Summary")),
            followingCompose = List(followerCount) { card("Summary") }
        )

        assertEquals(expectedConsumed, result.consumedFigmaCount)
    }

    /** Only a loop at the end of the item can take several layers. An ordinary last node still takes one. */
    @Test
    fun `gives an ordinary last node one layer`() {
        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(header("group"), card("row"))),
            remainingFigma = listOf(header("One"), card("a"), card("b")),
            followingCompose = emptyList()
        )

        assertEquals(listOf(2), result.matchedGroups.map { it.size })
    }

    /** `Item(); HorizontalDivider()` still takes every item when the design draws no lines. */
    @Test
    fun `matches items when the design has no dividers`() {
        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(card("row"), LeafNode(kind = LeafKind.DIVIDER))),
            remainingFigma = listOf(card("a"), card("b")),
            followingCompose = emptyList()
        )

        assertEquals(listOf(1, 1), result.matchedGroups.map { it.size })
    }

    /**
     * A design row with several pictures is a frame around loop items. A row that holds one item's own content, in
     * the same direction as the item, is not.
     */
    @ParameterizedTest(name = "item direction {0}, {1} children -> {2}")
    @CsvSource("VERTICAL, 2, true", "VERTICAL, 1, false", "HORIZONTAL, 2, false")
    fun `recognises a design row around several loop items`(itemDirection: LayoutDirection, childCount: Int, expected: Boolean) {
        val item = card("Item").copy(direction = IrValue.Known(itemDirection))
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = List(childCount) { item })

        val isFrame = RepeatListPairing(matcher).isFrameOfItems(row, RepeatNode(nodes = listOf(item)), LayoutMatchHints())

        assertEquals(expected, isFrame)
    }

    /**
     * Two siblings after the loop reserve both design layers. The loop still takes the layers that fit it better
     * than every sibling. It leaves them when a sibling fits equally well or better, also when it is not the first.
     */
    @ParameterizedTest(name = "siblings after the loop: {0}, {1} -> consumed {2}")
    @CsvSource("ROW, ROW, 2", "SAME, ROW, 0", "ROW, SAME, 0", "ROW, BETTER, 0")
    fun `takes layers from siblings the design lacks`(first: String, second: String, expectedConsumed: Int) {
        val siblings = mapOf(
            "ROW" to ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                children = listOf(TextNode(text = "Download", fontSizeSp = IrValue.Known(14f)))
            ),
            "SAME" to card("Item"),
            "BETTER" to card("Design")
        )

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(card("Item"))),
            remainingFigma = listOf(card("Design"), card("Design")),
            followingCompose = listOf(siblings.getValue(first), siblings.getValue(second))
        )

        assertEquals(expectedConsumed, result.consumedFigmaCount)
    }

    /** A column that holds the rows of one section. */
    private fun rowsGroup(padding: PaddingValues = PaddingValues(), direction: LayoutDirection = LayoutDirection.VERTICAL) =
        ContainerNode(
            direction = IrValue.Known(direction),
            role = ContainerRole.LAYOUT,
            padding = IrValue.Known(padding),
            children = listOf(RepeatNode(nodes = listOf(card("row"))))
        )

    private val vertical = IrValue.Known(LayoutDirection.VERTICAL)

    /** `if (isOpen) Column { rows.forEach { ... } }` at the end of a loop item becomes an optional inner loop. */
    @ParameterizedTest(name = "as a branch: {0}")
    @ValueSource(booleans = [true, false])
    fun `opens the group around the rows of a section that can be closed`(isBranch: Boolean) {
        val group = rowsGroup(PaddingValues(bottomDp = 8f))
        val shown = if (isBranch) ChoiceNode(listOf(ChoiceBranch(listOf(group)), ChoiceBranch(emptyList()))) else group.copy(isOptional = true)

        val opened = openTrailingLoopGroup(RepeatNode(nodes = listOf(header("section"), shown)), vertical)

        assertEquals(listOf(header("section"), RepeatNode(nodes = listOf(card("row")), isOptional = true)), opened.nodes)
    }

    /** The group keeps its layer when it is always shown, or when it changes how its rows are laid out. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["always shown", "padding", "spacing", "direction", "background"])
    fun `keeps a group that the design should have a layer for`(case: String) {
        val group = when (case) {
            "padding" -> rowsGroup(PaddingValues(startDp = 16f))
            "spacing" -> rowsGroup().copy(spacing = IrValue.Known(Spacing.Uniform(8f)))
            "direction" -> rowsGroup(direction = LayoutDirection.HORIZONTAL)
            "background" -> rowsGroup().copy(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(8f))))
            else -> rowsGroup()
        }.copy(isOptional = case != "always shown")
        val loop = RepeatNode(nodes = listOf(header("section"), group))

        assertEquals(loop, openTrailingLoopGroup(loop, vertical))
    }

    /** A closed section has a header without rows, also between two open ones. */
    @Test
    fun `takes a header without rows when the inner loop is optional`() {
        val rows = RepeatNode(nodes = listOf(card("row")), isOptional = true)

        val result = matcher.match(
            repeat = RepeatNode(nodes = listOf(header("section"), rows)),
            remainingFigma = listOf(header("One"), card("a"), header("Two"), header("Three"), card("b"), card("c")),
            followingCompose = emptyList()
        )

        assertEquals(listOf(2, 1, 3), result.matchedGroups.map { it.size })
    }
}
