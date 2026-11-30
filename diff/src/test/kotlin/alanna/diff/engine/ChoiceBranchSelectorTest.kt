package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [ChoiceBranchSelector], verifying deterministic selection across 0-node,
 * 1-node, and multi-node [ChoiceBranch] alternatives at root and container levels (A.21 Rule 5, NFR-06).
 */
class ChoiceBranchSelectorTest {

    private val selector = ChoiceBranchSelector()

    private fun text(value: String): TextNode =
        TextNode(text = value, fontSizeSp = IrValue.Known(14f))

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
            isLazyContainer = true,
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
     * overlay siblings such as Fixed Bottom Bar (RC-22).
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
     * branch matching a non-leading Figma sibling instead of pairing an indicator leaf with `figma[0]` (RC-22).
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
     * exhaust the text collection budget before deeper leaf texts at depths 4-5 are visited (RC-23).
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
            name = "LazyColumn",
            children = listOf(RepeatNode(listOf(text("PlanningCategory")), count = IrValue.Unknown()))
        )
        val shoppingList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn",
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
}
