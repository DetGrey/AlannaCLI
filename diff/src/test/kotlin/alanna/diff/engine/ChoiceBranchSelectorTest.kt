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
}
