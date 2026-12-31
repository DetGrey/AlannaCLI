package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.folding.CandidatePair
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests content behind a condition such as `val items = state.items ?: return`, when the design has a bar on top of
 * the content. The texts of the content are only known when the app runs.
 */
class HiddenContentPairingTest {

    @Test
    fun `pairs the only design content with the content behind the condition`() {
        assertEquals(CandidatePair(LIST_DESIGN, LIST), find(listOf(LIST_DESIGN, BAR), listOf(hidden(LIST))))
    }

    /** Two early returns after each other are read as a condition inside a condition. */
    @Test
    fun `finds the content behind two conditions`() {
        assertEquals(LIST, find(listOf(LIST_DESIGN, BAR), listOf(hidden(hidden(LIST))))?.compose)
    }

    /** `when (mode) { null -> return; Edit -> Editor(); Show -> List() }`. */
    @Test
    fun `chooses the content whose children fit the design`() {
        assertEquals(LIST, find(listOf(LIST_DESIGN, BAR), listOf(hidden(EDITOR, LIST)))?.compose)
    }

    /** The distance to the edges of the screen may be set on another frame than the one that holds the content. */
    @Test
    fun `adds the padding and background of the opened frames`() {
        val padded = LIST_DESIGN.copy(padding = IrValue.Known(PaddingValues(bottomDp = 80f)))
        val screen = column(padded).copy(padding = IrValue.Known(PaddingValues(topDp = 96f)), style = PAINT)

        val expected = padded.copy(padding = IrValue.Known(PaddingValues(topDp = 96f, bottomDp = 80f)), style = PAINT)
        assertEquals(expected, find(listOf(screen, BAR), listOf(hidden(LIST)))?.figma)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearContents")
    fun `leaves the content unpaired when it is not clear what the design draws`(
        case: String,
        design: List<LayoutNode>,
        compose: List<LayoutNode>
    ) {
        assertNull(find(design, compose), case)
    }

    /** The aligner uses the pair that the rule found. */
    @Test
    fun `aligns the design content with the content behind the condition`() {
        val steps = SequentialChildAlignmentStrategy().align(listOf(LIST_DESIGN, BAR), listOf(hidden(LIST)))

        assertEquals(listOf(MatchedPair(LIST_DESIGN, LIST)), steps.filterIsInstance<MatchedPair>())
    }

    private fun find(design: List<LayoutNode>, compose: List<LayoutNode>): CandidatePair? {
        val chooser = SoleContentBranchChooser { figma, nodes, _ -> SequentialChildAlignmentStrategy().align(figma, nodes) }
        return HiddenContentPairing(ChoiceBranchSelector(), chooser)
            .find(design, freeCompose = compose.filterNot { it is ChoiceNode }, visualCompose = compose, context = SiblingContext(LayoutMatchHints()))
    }

    private companion object {
        private val ICON = LeafNode(LeafKind.ICON)
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))
        private val LIST = column(dataText(), dataText(), RepeatNode(nodes = listOf(row(dataText()))))
        private val OTHER_LIST = column(dataText("group.name"), dataText("group.size"), RepeatNode(nodes = listOf(row(dataText()))))
        private val EDITOR = column(ICON, ICON, ICON)
        private val LIST_DESIGN = column(text("Fruit"), text("3 items"), row(text("Apple")), row(text("Pear")))
        private val BAR = row(text("Finish")).copy(isOverlay = true)

        /** A text whose value is only known when the app runs. */
        private fun dataText(expression: String = "item.name") = text(expression).copy(textSourceKind = TextSourceKind.EXPRESSION)

        private fun column(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())

        private fun row(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        /** One of [contents] after an early return, which is read as a condition with an empty branch. */
        private fun hidden(vararg contents: LayoutNode) =
            ChoiceNode(listOf(ChoiceBranch(emptyList())) + contents.map { ChoiceBranch(listOf(it)) })

        @JvmStatic
        fun unclearContents(): List<Arguments> = listOf(
            arguments("two content layers in the design", listOf(LIST_DESIGN, LIST_DESIGN, BAR), listOf(hidden(LIST))),
            arguments("another container that is always shown", listOf(LIST_DESIGN, BAR), listOf(row(ICON), hidden(LIST))),
            arguments("two conditions", listOf(LIST_DESIGN, BAR), listOf(hidden(LIST), hidden(EDITOR))),
            arguments("two contents that fit equally well", listOf(LIST_DESIGN, BAR), listOf(hidden(LIST, OTHER_LIST))),
            arguments("a loading placeholder", listOf(LIST_DESIGN, BAR), listOf(ChoiceNode(listOf(ChoiceBranch(emptyList()), ChoiceBranch(listOf(LIST), isLoading = true)))))
        )
    }
}
