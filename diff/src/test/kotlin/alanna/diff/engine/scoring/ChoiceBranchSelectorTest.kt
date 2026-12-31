package alanna.diff.engine.scoring

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [ChoiceBranchSelector], verifying deterministic selection across 0-node,
 * 1-node, and multi-node [ChoiceBranch] alternatives at root and container levels (NFR-06).
 */
class ChoiceBranchSelectorTest {

    private val selector = ChoiceBranchSelector()

    /**
     * Verifies that an empty branch is selected when following Compose siblings align directly
     * with the remaining Figma children.
     */
    @Test
    fun `selects empty branch when following sibling aligns directly with Figma child`() {
        val badge = LeafNode(kind = LeafKind.ICON, name = "PromoBadge")
        val divider = LeafNode(kind = LeafKind.DIVIDER)
        val saveButton = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "SaveButton",
            children = listOf(text("Save"))
        )
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(badge, divider)),
                ChoiceBranch(emptyList())
            )
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = listOf(saveButton),
            remainingFigma = listOf(saveButton)
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * Verifies that a multi-node branch is selected when its ordered nodes match the leading Figma siblings.
     */
    @Test
    fun `selects multi-node branch when its nodes match leading Figma children`() {
        val title = text("Welcome")
        val subtitle = text("Choose a plan")
        val button = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), name = "Continue")
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(emptyList()),
                ChoiceBranch(listOf(title, subtitle))
            )
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = listOf(button),
            remainingFigma = listOf(title, subtitle, button)
        )

        assertEquals(listOf(title, subtitle), selected.nodes)
    }

    /**
     * Verifies that a 1-node branch with matching text beats an alternative of the same node type.
     */
    @Test
    fun `selects matching single-node branch using text similarity`() {
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(text("Pro"))),
                ChoiceBranch(listOf(text("Free")))
            )
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = listOf(text("Free"))
        )

        assertEquals(listOf(text("Free")), selected.nodes)
    }

    /**
     * Verifies that an optional ChoiceNode without an explicit empty branch can select an implicit
     * empty branch when Figma has no matching child.
     */
    @Test
    fun `selects implicit empty alternative for optional ChoiceNode when Figma has no remaining children`() {
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(text("State A"))),
                ChoiceBranch(listOf(text("State B")))
            ),
            isOptional = true
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = emptyList()
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * Verifies that root-level ChoiceNode selection picks the branch matching the Figma root container structure.
     */
    @Test
    fun `selects best-matching branch for root-level ChoiceNode`() {
        val loadingBranch = ChoiceBranch(listOf(LeafNode(kind = LeafKind.GENERIC, name = "Spinner")))
        val contentBranch = ChoiceBranch(
            listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(text("Headline"))
                )
            )
        )
        val choice = ChoiceNode(branches = listOf(loadingBranch, contentBranch))
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Headline"))
        )

        val selected = selector.selectForSingleNode(figmaRoot, choice)

        assertEquals(contentBranch, selected)
    }

    /**
     * Verifies deterministic declaration-order tie-breaking when two branches yield identical scores (NFR-06).
     */
    @Test
    fun `breaks ties deterministically in favor of earliest branch in declaration order`() {
        val firstBranch = ChoiceBranch(listOf(text("Alpha")))
        val secondBranch = ChoiceBranch(listOf(text("Beta")))
        val choice = ChoiceNode(branches = listOf(firstBranch, secondBranch))

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = listOf(text("Gamma"))
        )

        assertEquals(firstBranch, selected)
    }

    /**
     * Verifies that when two non-empty branches tie on position 0, bounded subtree overlap breaks
     * the tie in favor of the branch matching Figma's actual content (e.g. filled cart vs. empty state).
     */
    @Test
    fun `breaks ties using bounded subtree content overlap for empty vs filled state branches`() {
        val emptyBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(text("Your bag is empty"))
        )
        val filledCartList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAZY_LIST,
            children = listOf(
                RepeatNode(nodes = listOf(text("Road Bike"))),
                text("Checkout")
            )
        )
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(emptyBox)),
                ChoiceBranch(listOf(filledCartList))
            )
        )
        val figmaRemaining = listOf(
            text("Your cart qualifies for free shipping"),
            ContainerNode(
                direction = IrValue.Unknown(),
                name = "Items",
                children = listOf(text("Road Bike"), text("Helmet"))
            ),
            text("Checkout")
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = figmaRemaining
        )

        assertEquals(listOf(filledCartList), selected.nodes)
    }

    /**
     * Verifies that an optional container branch (such as an AlertDialog) selects the empty
     * branch instead of matching an unrelated remaining Figma container on Container==Container points alone.
     */
    @Test
    fun `selects empty branch over unrelated optional dialog container`() {
        val alertDialog = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "AlertDialog",
            children = listOf(text("Quick Add"), text("Save"))
        )
        val figmaHeader = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Header",
            children = listOf(text("Shopping Mode"))
        )
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(alertDialog)),
                ChoiceBranch(emptyList())
            )
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = listOf(figmaHeader)
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * Verifies that [ChoiceBranchSelector.selectInUnorderedOrOverlayContainer] gives each direct
     * Figma sibling its own subtree-signal budget so a large leading subtree cannot starve trailing
     * overlay siblings such as Fixed Bottom Bar.
     */
    @Test
    fun `selects trailing overlay branch even when preceding Main subtree exceeds 24 signals`() {
        val largeMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Main",
            children = (1..30).map { index -> text("Item $index") }
        )
        val figmaFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Fixed Bottom Bar",
            isOverlay = true,
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val planningFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "PlanningFooter",
            children = listOf(text("Review"), text("Add Item"))
        )
        val shoppingFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ShoppingFooter",
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val footerChoice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(planningFooter)),
                ChoiceBranch(listOf(shoppingFooter))
            )
        )

        val selected = selector.selectInUnorderedOrOverlayContainer(
            choice = footerChoice,
            figmaSiblings = listOf(largeMain, figmaFooter)
        )

        assertEquals(listOf(shoppingFooter), selected.nodes)
    }

    /**
     * Verifies that [ChoiceBranchSelector.selectInUnorderedOrOverlayContainer] selects the text
     * branch matching a non-leading Figma sibling instead of pairing an indicator leaf with `figma[0]`.
     */
    @Test
    fun `selects literal text branch over loading indicator regardless of Figma sibling position`() {
        val figmaBackground = LeafNode(kind = LeafKind.GENERIC, name = "Rectangle 660")
        val figmaLabel = text("Reservation")
        val loadingIndicator = LeafNode(kind = LeafKind.GENERIC, name = "CircularProgressIndicator")
        val label = text("Reservation")
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(loadingIndicator)),
                ChoiceBranch(listOf(label))
            )
        )

        val selected = selector.selectInUnorderedOrOverlayContainer(
            choice = choice,
            figmaSiblings = listOf(figmaBackground, figmaLabel)
        )

        assertEquals(listOf(label), selected.nodes)
    }

    /**
     * Verifies that more than 24 uniquely named intermediate Figma containers at depths 1-2 do not
     * exhaust the text collection budget before deeper leaf texts at depths 4-5 are visited.
     */
    @Test
    fun `selects ShoppingList over PlanningList even when named frames exceed 24 before depth 5 texts`() {
        val namedFrames = (1..26).map { index ->
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                name = "NamedFrame$index"
            )
        }
        val nestedContent = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Level1",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "Level2",
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            name = "Level3",
                            children = listOf(text("Estimated Total"), text("Bought"))
                        )
                    )
                )
            )
        )
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Main",
            children = namedFrames + nestedContent
        )
        val planningList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn", role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(listOf(text("PlanningCategory")), count = IrValue.Unknown()))
        )
        val shoppingList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn", role = ContainerRole.LAZY_LIST,
            children = listOf(
                text("Estimated Total"),
                text("Bought"),
                RepeatNode(listOf(text("ShoppingCategory")), count = IrValue.Unknown())
            )
        )
        val listChoice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(planningList)),
                ChoiceBranch(listOf(shoppingList))
            )
        )

        val selected = selector.selectInUnorderedOrOverlayContainer(
            choice = listChoice,
            figmaSiblings = listOf(figmaMain)
        )

        assertEquals(listOf(shoppingList), selected.nodes)
    }

    /**
     * Verifies that an empty box that draws a ring, e.g.
     * `Box(Modifier.size(25.dp).border(2.dp, color, CircleShape))`, is picked for a design ellipse
     * over a branch that holds an icon. An empty box that draws nothing gives no such evidence, so
     * the first branch is kept.
     */
    @ParameterizedTest(name = "box draws a border={0} -> picks the empty box={1}")
    @CsvSource("true, true", "false, false")
    fun `picks an empty painted box for a design shape leaf`(painted: Boolean, picksBox: Boolean) {
        val ring = StyleProperties(border = IrValue.Known(BorderStroke(2f, ColorValue.Literal("#1F000000"))))
        val ellipse = LeafNode(kind = LeafKind.GENERIC, name = "Ellipse 2", style = ring)
        val checked = ChoiceBranch(listOf(
            ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), name = "Box", role = ContainerRole.LAYOUT,
                children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon")))
        ))
        val empty = ChoiceBranch(listOf(
            ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), name = "EmptyIndicator",
                style = if (painted) ring else StyleProperties())
        ))

        val selected = selector.selectForSingleNode(ellipse, ChoiceNode(branches = listOf(checked, empty)))

        assertEquals(if (picksBox) empty else checked, selected)
    }

    /**
     * Verifies that two icon branches that only differ by tint are told apart by the design icon's
     * tint, e.g. `Correct -> Icon(tint = Blue)` and `Incorrect -> Icon(tint = Red)` in a frame
     * without Auto Layout.
     */
    @ParameterizedTest(name = "design tint {0} -> picks branch {1}")
    @CsvSource("#FF007AFF, 0", "#FFFF3B30, 1")
    fun `picks the icon branch with the design tint`(designTint: String, expectedIndex: Int) {
        val design = listOf(LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal(designTint))))
        val branches = listOf("#FF007AFF", "#FFFF3B30").map { tint ->
            ChoiceBranch(listOf(LeafNode(kind = LeafKind.ICON, name = "Icon", tint = IrValue.Known(ColorValue.Literal(tint)))))
        }

        val selected = selector.selectInUnorderedOrOverlayContainer(ChoiceNode(branches = branches), design)

        assertEquals(branches[expectedIndex], selected)
    }

    /**
     * Verifies that an optional choice keeps an empty box that draws the design's ring, e.g.
     * `if (!selected) Box(Modifier.border(...))` against an ellipse in a frame without Auto Layout.
     * An empty box that draws nothing is not related to the ellipse, so the empty alternative wins.
     */
    @ParameterizedTest(name = "box draws a border={0} -> keeps the box={1}")
    @CsvSource("true, true", "false, false")
    fun `keeps an optional painted box that pairs with a design shape`(painted: Boolean, keepsBox: Boolean) {
        val ring = StyleProperties(border = IrValue.Known(BorderStroke(2f, ColorValue.Literal("#1F000000"))))
        val design = listOf(LeafNode(kind = LeafKind.GENERIC, name = "Ellipse 2", style = ring), text("0 times"))
        val box = ChoiceBranch(listOf(
            ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), name = "EmptyIndicator",
                style = if (painted) ring else StyleProperties())
        ))

        val selected = selector.selectInUnorderedOrOverlayContainer(ChoiceNode(branches = listOf(box), isOptional = true), design)

        assertEquals(keepsBox, selected == box)
    }

    /**
     * Verifies that a loading branch is deprioritized in favor of a populated content branch
     * when the Figma target contains real visual content.
     */
    @Test
    fun `prefers content branch over loading branch when Figma has visual content`() {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Recipes"), text("Pasta"))
        )
        val loadingBranch = ChoiceBranch(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(ContainerNode(direction = IrValue.Known(LayoutDirection.STACK)))
                )
            ),
            isLoading = true
        )
        val contentBranch = ChoiceBranch(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(text("dynamicTitle"))
                )
            )
        )

        val selected = selector.selectForSingleNode(figma, ChoiceNode(branches = listOf(loadingBranch, contentBranch)))

        assertEquals(contentBranch, selected)
    }

    /**
     * Verifies that a contentless skeleton branch without isLoading flag is still deprioritized
     * when competing against a content branch against a populated Figma target.
     */
    @Test
    fun `prefers content branch over contentless skeleton branch against populated Figma`() {
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Title"), text("Body"))
        )
        val skeletonBranch = ChoiceBranch(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(
                        ContainerNode(direction = IrValue.Known(LayoutDirection.STACK)),
                        ContainerNode(direction = IrValue.Known(LayoutDirection.STACK))
                    )
                )
            )
        )
        val contentBranch = ChoiceBranch(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(text("dynamicTitle"))
                )
            )
        )

        val selected = selector.selectForSingleNode(figma, ChoiceNode(branches = listOf(skeletonBranch, contentBranch)))

        assertEquals(contentBranch, selected)
    }

    /**
     * An optional padded divider wrapper must not steal a non-divider content row in Figma.
     */
    @Test
    fun `skips optional padded divider wrapper when leading Figma node is a content row`() {
        val dividerWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(LeafNode(kind = LeafKind.DIVIDER))
        )
        val mealRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("Lunch"), text("12:00"))
        )
        val choice = ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(dividerWrapper)), ChoiceBranch(emptyList())),
            isOptional = true
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = listOf(mealRow),
            remainingFigma = listOf(mealRow)
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * An optional selection-mode bar with static labels that do not match the leading design item
     * yields to the empty branch when followed by a RepeatNode matching the design items.
     */
    @Test
    fun `skips optional static-label bar before a RepeatNode matching Figma rows`() {
        val selectionBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("All"), text("Cancel"))
        )
        val repeatRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("dynamicItem"))
        )
        val figmaRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("Water plants"), LeafNode(kind = LeafKind.IMAGE))
        )
        val choice = ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(selectionBar)), ChoiceBranch(emptyList())),
            isOptional = true
        )

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = listOf(RepeatNode(nodes = listOf(repeatRow))),
            remainingFigma = listOf(figmaRow, figmaRow, figmaRow)
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * Between two non-empty branches in a container, semantic text overlap inside the branch
     * picks the matching branch even when the other branch has more direct nodes.
     */
    @Test
    fun `prefers non-empty branch with matching text over longer competing branch in container`() {
        val emptyDayBranch = ChoiceBranch(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(text("dynamicDay"), text("No meal planned"))
                )
            )
        )
        val plannedDayBranch = ChoiceBranch(
            nodes = listOf(
                text("dynamicDay"),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(RepeatNode(nodes = listOf(text("dynamicMeal"))))
                )
            )
        )
        val figmaChildren = listOf(text("WED 16"), text("No meal planned"))

        val selected = selector.selectInContainer(
            choice = ChoiceNode(branches = listOf(emptyDayBranch, plannedDayBranch)),
            followingCompose = emptyList(),
            remainingFigma = figmaChildren
        )

        assertEquals(emptyDayBranch, selected)
    }

    /**
     * A branch containing only a non-visual `Spacer` leaf (e.g. `if (selectionMode) Bar() else Spacer(16.dp)`)
     * behaves as an empty visual alternative so the following content aligns directly with Figma.
     */
    @Test
    fun `treats spacer-only fallback branch as empty visual alternative`() {
        val selectionBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("All"), text("Cancel"))
        )
        val spacerBranch = ChoiceBranch(listOf(LeafNode(kind = LeafKind.SPACER)))
        val contentCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Morning routine"))
        )
        val lazyList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(nodes = listOf(contentCard)))
        )

        val selected = selector.selectInContainer(
            choice = ChoiceNode(branches = listOf(ChoiceBranch(listOf(selectionBar)), spacerBranch)),
            followingCompose = listOf(lazyList),
            remainingFigma = listOf(contentCard, contentCard)
        )

        assertTrue(selected.nodes.isEmpty())
    }

    /**
     * `if (deals > 0) { Row { Icon(...); Text("$deals deals found") } }` is chosen for a design row with
     * "4 deals found", because the fixed end of the text template fits. A template with other words does not.
     */
    @ParameterizedTest
    @CsvSource("deals found, true", "items left, false")
    fun `keeps an optional container whose text template fits the design`(fixedEnding: String, isKept: Boolean) {
        val expression = "\$count $fixedEnding"
        val icon = LeafNode(kind = LeafKind.ICON, name = "Icon")
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), name = "Row")
        val template = TextNode(expression, IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION)
        val hints = ComposeMatchHintsBuilder().apply { recordTextSuffix(expression, fixedEnding) }.build()

        val selected = selector.selectInContainer(
            choice = ChoiceNode(
                branches = listOf(ChoiceBranch(listOf(row.copy(children = listOf(icon, template)))), ChoiceBranch(emptyList()))
            ),
            followingCompose = emptyList(),
            remainingFigma = listOf(row.copy(name = "Pill", children = listOf(icon, text("4 deals found")))),
            hints = hints
        )

        assertEquals(isKept, selected.nodes.isNotEmpty())
    }

    /**
     * Verifies that nested choices are replaced in source order, and that choices above the limit are kept.
     */
    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 3])
    fun `replaces choices in source order up to the limit`(maxExpansions: Int) {
        val first = text("First")
        val second = text("Second")
        val last = text("Last")
        val inner = ChoiceNode(listOf(ChoiceBranch(listOf(second))))
        val outer = ChoiceNode(listOf(ChoiceBranch(listOf(first, inner))))
        val trailing = ChoiceNode(listOf(ChoiceBranch(listOf(last))))
        val expected = listOf(
            listOf(outer, trailing),
            listOf(first, inner, trailing),
            listOf(first, second, trailing),
            listOf(first, second, last)
        )

        val expanded = selector.expandInUnorderedOrOverlayContainer(
            visualCompose = listOf(outer, trailing),
            figma = listOf(first, second, last),
            maxExpansions = maxExpansions
        )

        assertEquals(expected[maxExpansions], expanded)
    }

    /**
     * Verifies that a line break or repeated space in the design does not hide the branch with the same words,
     * while other words still leave the first branch.
     */
    @ParameterizedTest
    @CsvSource("'Daily deals', Daily deals", "'Daily\ndeals', Daily deals", "'Daily\u2028deals', Daily deals", "'Daily  deals', Daily deals", "'Weekly deals', Fresh fruit")
    fun `finds the branch with the design text whatever its line breaks`(designText: String, expected: String) {
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(text("Fresh fruit"))), ChoiceBranch(listOf(text("Daily deals")))))

        val branch = selector.selectForSingleNode(text(designText), choice)

        assertEquals(listOf(text(expected)), branch.nodes)
    }

    /**
     * Verifies that a theme token is recognised by its light and its dark colour, and that another colour leaves
     * the first branch.
     */
    @ParameterizedTest(name = "design tint {0} -> picks branch {1}")
    @CsvSource("#FFAA0000, 1", "#FFFF8888, 1", "#FF8888FF, 0", "#FF00FF00, 0")
    fun `picks the icon branch whose theme token has the design tint in any theme`(designTint: String, expectedIndex: Int) {
        val design = LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal(designTint)))
        val branches = listOf("primary" to ("#FF0000AA" to "#FF8888FF"), "error" to ("#FFAA0000" to "#FFFF8888")).map { (name, hexes) ->
            val token = ColorValue.TokenRef(name, IrValue.Known(hexes.first), IrValue.Known(hexes.second))
            ChoiceBranch(listOf(LeafNode(kind = LeafKind.ICON, name = "Icon", tint = IrValue.Known(token))))
        }

        assertEquals(branches[expectedIndex], selector.selectForSingleNode(design, ChoiceNode(branches)))
    }

    /**
     * Verifies that competing lazy list branches without unique static text are disambiguated by
     * comparing each branch's repeat item template against the Figma list's children.
     */
    @Test
    fun `breaks tie between competing repeat containers using repeat item template similarity`() {
        val horizontalItem = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(LeafNode(kind = LeafKind.ICON), text(""))
        )
        val verticalItem = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text(""))),
                text("")
            )
        )
        val firstList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(RepeatNode(nodes = listOf(horizontalItem)))
        )
        val secondList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(RepeatNode(nodes = listOf(verticalItem)))
        )
        val figmaList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(verticalItem, verticalItem)
        )
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(firstList)), ChoiceBranch(listOf(secondList))))

        val selected = selector.selectInContainer(
            choice = choice,
            followingCompose = emptyList(),
            remainingFigma = listOf(figmaList)
        )

        assertEquals(listOf(secondList), selected.nodes)
    }

    /**
     * Verifies that an intentionally empty state branch of a custom control wins against an empty
     * Figma container even when later siblings hold text, while the populated branch still wins
     * when the Figma container holds visual content.
     */
    @ParameterizedTest(name = "figmaHasIcon={0} -> expectsPopulatedBranch={1}")
    @CsvSource("false, false", "true, true")
    fun `selects empty or populated control branch based on front target content and background`(
        figmaHasIcon: Boolean,
        expectsPopulatedBranch: Boolean
    ) {
        val checkedBg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF643E69")))
        val uncheckedBg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF3A233D")))
        val populatedBranch = ChoiceBranch(
            listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    style = StyleProperties(background = checkedBg),
                    children = listOf(LeafNode(kind = LeafKind.ICON))
                )
            )
        )
        val emptyBranch = ChoiceBranch(
            listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    style = StyleProperties(background = uncheckedBg)
                )
            )
        )
        val figmaControl = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            style = StyleProperties(background = if (figmaHasIcon) checkedBg else uncheckedBg),
            children = if (figmaHasIcon) listOf(LeafNode(kind = LeafKind.ICON)) else emptyList()
        )
        val trailingLabel = text("Milk")

        val selected = selector.selectInContainer(
            choice = ChoiceNode(listOf(populatedBranch, emptyBranch)),
            followingCompose = listOf(trailingLabel),
            remainingFigma = listOf(figmaControl, trailingLabel)
        )

        val expected = if (expectsPopulatedBranch) populatedBranch else emptyBranch
        assertEquals(expected, selected)
    }

    /**
     * Verifies that a design layer with only an icon picks the icon button when the scores are equal. The icon lies in
     * its own frame, so neither button gets points for its content. With a text in the design, the first branch is kept.
     */
    @ParameterizedTest(name = "design has icon {0}, text {1} -> branch {2}")
    @CsvSource("true, false, 1", "false, true, 0", "true, true, 0", "false, false, 0")
    fun `picks the icon branch on a tie when the design shows only an icon`(
        hasIcon: Boolean,
        hasText: Boolean,
        expectedIndex: Int
    ) {
        fun row(vararg children: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        val label = TextNode("rightText", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val textBranch = ChoiceBranch(listOf(row(label)))
        val iconBranch = ChoiceBranch(listOf(row(LeafNode(kind = LeafKind.ICON))))
        val designContent = listOfNotNull(
            LeafNode(kind = LeafKind.ICON).takeIf { hasIcon },
            text("Save").takeIf { hasText }
        )
        val design = row(ContainerNode(direction = IrValue.Unknown("No Auto Layout"), children = designContent))

        val selected = selector.selectInContainer(
            choice = ChoiceNode(listOf(textBranch, iconBranch)),
            followingCompose = emptyList(),
            remainingFigma = listOf(design)
        )

        assertEquals(listOf(textBranch, iconBranch)[expectedIndex], selected)
    }

    /**
     * Verifies that two branches with the same text are separated by the text style: `if (selected) Text(label,
     * color = accent, fontWeight = FontWeight.Bold) else Text(label)`.
     */
    @ParameterizedTest(name = "design colour {0}, weight {1} -> branch {2}")
    @CsvSource("#FFE6E1E5, 400, 1", "#FF4DB6AC, 700, 0", ", 400, 1", "#FFE6E1E5, , 1", "#FF000000, 500, 0")
    fun `picks the text branch with the style of the design on a tie`(color: String?, weight: Int?, expectedIndex: Int) {
        fun label(text: String, color: String?, weight: Int?) = TextNode(
            text,
            IrValue.Known(12f),
            color = color?.let { IrValue.Known(ColorValue.Literal(it)) } ?: IrValue.Absent,
            fontWeight = weight?.let { IrValue.Known(it) } ?: IrValue.Absent,
            textSourceKind = if (text == "day") TextSourceKind.EXPRESSION else TextSourceKind.LITERAL
        )
        val branches = listOf(label("day", "#FF4DB6AC", 700), label("day", "#FFE6E1E5", 400)).map { ChoiceBranch(listOf(it)) }

        val selected = selector.selectInContainer(
            choice = ChoiceNode(branches),
            followingCompose = emptyList(),
            remainingFigma = listOf(label("Mon", color, weight))
        )

        assertEquals(branches[expectedIndex], selected)
    }

    /** A row with a label and an icon. */
    private fun labelRow(label: LayoutNode) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        children = listOf(label, LeafNode(kind = LeafKind.ICON))
    )

    /**
     * `when (view) { SUMMARY -> { ... }; LIST -> items(rows) { Row(it) } }` picks the list when the design shows
     * several rows like the loop's item, and the summary when the design shows the summary's elements.
     */
    @ParameterizedTest(name = "design shows rows: {0}")
    @ValueSource(booleans = [true, false])
    fun `scores a loop for every design layer it can take`(designShowsRows: Boolean) {
        val runtimeText = TextNode("value", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val column = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(runtimeText))
        val summary = ChoiceBranch(listOf(labelRow(runtimeText), column, labelRow(runtimeText), column))
        val list = ChoiceBranch(listOf(RepeatNode(nodes = listOf(labelRow(runtimeText)), count = IrValue.Unknown("runtime list"))))
        val designRow = labelRow(text("12 Dec"))
        val designColumn = column.copy(children = listOf(text("Total")))
        val design = if (designShowsRows) List(4) { designRow } else listOf(designRow, designColumn, designRow, designColumn)

        val selected = selector.selectInContainer(
            choice = ChoiceNode(listOf(summary, list)),
            followingCompose = emptyList(),
            remainingFigma = design
        )

        assertEquals(if (designShowsRows) list else summary, selected)
    }

    /**
     * A design field with a label above a value is filled, although the placeholder of the empty field has the same
     * words as the label. A field with one text is compared on its texts as usual.
     */
    @ParameterizedTest(name = "value in the design={0}")
    @ValueSource(booleans = [true, false])
    fun `selects the filled text field when the design shows a label and a value`(hasValue: Boolean) {
        fun field(text: TextNode) = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text), role = ContainerRole.TEXT_FIELD
        )
        val filled = ChoiceBranch(listOf(field(TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION))))
        val empty = ChoiceBranch(listOf(field(text("Title"))))
        val design = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL),
            children = listOfNotNull(text("Title"), text("Dinner").takeIf { hasValue })
        )

        val selected = selector.selectInContainer(ChoiceNode(listOf(filled, empty)), emptyList(), listOf(design))

        assertEquals(if (hasValue) filled else empty, selected)
    }
}
