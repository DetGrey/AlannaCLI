package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests [SoleContentBranchChooser] with `when (mode) { Search -> Column { ... }; Details -> Column { ... } }`, where
 * the design draws one of the two contents.
 */
class SoleContentBranchChooserTest {

    /** The texts are only known when the app runs, so only the order of texts and icons tells the contents apart. */
    @Test
    fun `chooses the content whose children fit the design`() {
        assertEquals(DETAILS, choose(ChoiceNode(listOf(SEARCH, DETAILS, HIDDEN)), DETAILS_DESIGN))
    }

    /** `if (item == null) return` before the content is read as a condition around it. */
    @Test
    fun `looks past an early return around the content`() {
        val guarded = ChoiceBranch(listOf(ChoiceNode(listOf(HIDDEN, DETAILS))))

        assertEquals(guarded, choose(ChoiceNode(listOf(SEARCH, guarded)), DETAILS_DESIGN))
    }

    /** A placeholder has the same structure as the content, but the design shows the loaded screen. */
    @Test
    fun `leaves out a loading branch`() {
        val loading = DETAILS.copy(isLoading = true)

        assertEquals(DETAILS, choose(ChoiceNode(listOf(loading, SEARCH, DETAILS)), DETAILS_DESIGN))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearChoices")
    fun `leaves the choice open`(case: String, branches: List<ChoiceBranch>, design: LayoutNode) {
        assertNull(choose(ChoiceNode(branches), design), case)
    }

    /** The content of the chosen branch is the one that is paired with the design. */
    @Test
    fun `pairs the design with the chosen content when the condition comes last`() {
        val steps = SequentialChildAlignmentStrategy()
            .align(listOf(text("Trip"), DETAILS_DESIGN), listOf(text("Trip"), ChoiceNode(listOf(SEARCH, DETAILS, HIDDEN))))

        assertEquals(MatchedPair(DETAILS_DESIGN, DETAILS.nodes.single()), steps.last())
    }

    private fun choose(choice: ChoiceNode, design: LayoutNode): ChoiceBranch? =
        SoleContentBranchChooser { figma, compose, _ -> SequentialChildAlignmentStrategy().align(figma, compose) }
            .choose(choice, design, SiblingContext(LayoutMatchHints()))

    private companion object {
        private val ICON = LeafNode(LeafKind.ICON)
        private val HIDDEN = ChoiceBranch(emptyList())
        private val SEARCH = branch(ICON, ICON, ICON)
        private val DETAILS = branch(ICON, dataText(), dataText())
        private val DETAILS_DESIGN = column(ICON, text("Aarhus"), text("Denmark"))

        /** A text whose value is only known when the app runs. */
        private fun dataText() = text("place.name").copy(textSourceKind = TextSourceKind.EXPRESSION)

        private fun column(vararg children: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())

        private fun branch(vararg children: LayoutNode) = ChoiceBranch(listOf(column(*children)))

        @JvmStatic
        fun unclearChoices(): List<Arguments> = listOf(
            arguments("both contents fit equally well", listOf(DETAILS, DETAILS.copy()), DETAILS_DESIGN),
            arguments("only one content", listOf(DETAILS, HIDDEN), DETAILS_DESIGN),
            arguments("a branch with loose children", listOf(DETAILS, ChoiceBranch(listOf(ICON, ICON))), DETAILS_DESIGN),
            arguments("a single design layer", listOf(SEARCH, DETAILS), ICON)
        )
    }
}
