package alanna.diff.shared

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.RepeatNodeMatcher
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.engine.pairing.StructuralContainerPairing
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/**
 * Tests how many design layers Compose children can be drawn as, and the two pairings that depend on it.
 */
class ChildCountRangeTest {

    /** Checks the range of plain children, branches, loops and branches inside branches. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("ranges")
    fun `counts the layers children can be drawn as`(case: String, children: List<LayoutNode>, min: Long, max: Long?) {
        assertEquals(ChildCountRange(min, max), ChildCountRange.of(children), case)
    }

    /**
     * A sibling whose nested branch can be empty reserves no design layer, so the loop before it takes every
     * item. A sibling that is always drawn still keeps the last layer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("followers")
    fun `a loop only leaves layers for siblings that are always drawn`(case: String, follower: LayoutNode, expected: Int) {
        val layers = List(3) { row(icon) }

        val result = RepeatNodeMatcher().match(RepeatNode(nodes = listOf(row(icon))), layers, listOf(follower))

        assertEquals(expected, result.consumedFigmaCount, case)
    }

    /** A row whose nested branch draws two or three icons is built like a layer with three icons, not with four. */
    @ParameterizedTest(name = "{0} icons in the design")
    @CsvSource("3, true", "4, false")
    fun `pairs a container by the sizes of its nested branches`(iconCount: Int, isPaired: Boolean) {
        val compose = row(choice(listOf(choice(List(2) { icon }, List(3) { icon })), listOf(icon)))
        val design = row(*Array(iconCount) { icon })

        val pairs = StructuralContainerPairing()
            .pair(listOf(StructuralContainerPairing.Candidate(composeIndex = 0, figmaIndex = 0, compose, design)))

        assertEquals(isPaired, pairs.isNotEmpty())
    }

    /**
     * Two lists below a paired title pair with two named design lists when their items come from a loop, also when
     * the loop is in a branch. Without a loop, the child counts differ too much for the lists to pair.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("listContents")
    fun `pairs lists whose items come from a loop`(case: String, content: LayoutNode, isPaired: Boolean) {
        val list = ContainerNode(vertical, name = "LazyColumn", role = ContainerRole.LAZY_LIST, children = listOf(content))
        val designs = listOf("Fruit", "Greens").map { name ->
            ContainerNode(vertical, name = name, children = List(5) { row(icon, text) })
        }

        val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(text) + designs,
            composeChildren = listOf(text, list, list),
            figmaDirection = vertical
        ).steps

        val pairedLists = steps.filterIsInstance<ChildAlignmentStep.MatchedPair>().map { it.figma }.filter { it in designs }
        assertEquals(if (isPaired) designs else emptyList(), pairedLists, case)
    }

    /**
     * Verifies that a composite control leaf absorbs multiple leading design layers while preserving
     * pairing of the trailing action row, whereas a non-composite control leaves extra design layers unmatched.
     */
    @ParameterizedTest(name = "isCompositeControl={0} -> unmatchedFigma={1}")
    @CsvSource("true, 0", "false, 2")
    fun `absorbs extra leading design layers only for composite controls`(
        isCompositeControl: Boolean,
        expectedUnmatchedFigma: Int
    ) {
        val actionText = TextNode("OK", IrValue.Known(14f))
        val designActions = row(actionText)
        val figma = listOf(row(icon), row(icon), row(icon), designActions)
        val control = LeafNode(kind = LeafKind.CONTROL, isCompositeControl = isCompositeControl)
        val compose = listOf(control, designActions)

        val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = figma,
            composeChildren = compose,
            figmaDirection = vertical
        ).steps

        assertEquals(expectedUnmatchedFigma, steps.count { it is ChildAlignmentStep.UnmatchedFigma })
    }

    companion object {
        private val vertical = IrValue.Known(LayoutDirection.VERTICAL)
        private val icon = LeafNode(kind = LeafKind.ICON)
        /** A text read from data, e.g. `Text(item.name)`, which gives no evidence for a pair. */
        private val itemText = TextNode("item.name", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION)
        private val text = TextNode(text = "Footer", fontSizeSp = IrValue.Known(14f))

        private fun row(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        private fun choice(vararg branches: List<LayoutNode>) = ChoiceNode(branches.map { ChoiceBranch(it) })

        @JvmStatic
        fun ranges(): List<Arguments> = listOf(
            arguments("no children", emptyList<LayoutNode>(), 0L, 0L),
            arguments("optional child", listOf(icon, text.copy(isOptional = true)), 1L, 2L),
            arguments("branches of different sizes", listOf(choice(listOf(icon), List(3) { icon })), 1L, 3L),
            arguments("empty branch inside a branch", listOf(choice(listOf(choice(listOf(icon), emptyList())), listOf(icon))), 0L, 1L),
            arguments("loop with a known count", listOf(RepeatNode(listOf(icon, text), IrValue.Known(2))), 4L, 4L),
            arguments("loop inside a branch", listOf(icon, choice(listOf(RepeatNode(listOf(icon))), listOf(text))), 1L, null),
            arguments("composite control", listOf(LeafNode(kind = LeafKind.CONTROL, isCompositeControl = true), text), 2L, null)
        )

        @JvmStatic
        fun listContents(): List<Arguments> {
            val loop = RepeatNode(listOf(row(icon, itemText)))
            return listOf(
                arguments("loop directly in the list", loop, true),
                arguments("loop in a branch", choice(listOf(loop), listOf(itemText)), true),
                arguments("loop in a branch inside a branch", choice(listOf(choice(listOf(loop), emptyList())), listOf(itemText)), true),
                arguments("no loop", choice(listOf(row(icon, itemText)), listOf(itemText)), false)
            )
        }

        @JvmStatic
        fun followers(): List<Arguments> = listOf(
            arguments("branch that may be empty", choice(listOf(choice(listOf(text), emptyList())), listOf(text)), 3),
            arguments("branch that always draws", choice(listOf(choice(listOf(text), listOf(text))), listOf(text)), 2)
        )
    }
}
