package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests which of two neighbours gets a design layer, when one of them is only shown under a condition. */
class OptionalNeighbourPairingTest {

    /** `if (photo != null) Row { Photo() }; Row { Title(); CloseButton() }`, where the design has no photo. */
    @Test
    fun `gives the design row to the row that is always shown`() {
        assertEquals(listOf(HEADER), partnersOf(DESIGN_HEADER, listOf(PHOTO_ROW, HEADER)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("firstRowStays")
    fun `keeps the design row with the first row`(case: String, first: ContainerNode, second: ContainerNode) {
        assertEquals(listOf<LayoutNode>(first), partnersOf(DESIGN_HEADER, listOf(first, second)), case)
    }

    /**
     * `if (others.isNotEmpty()) Column { ... }; if (done.isNotEmpty()) Card { ... }`, where the design only draws the
     * card. The texts come from data, so the background tells which of the two it is.
     */
    @Test
    fun `gives a painted section to the optional sibling with a background`() {
        val optionalRow = HEADER.copy(isOptional = true)

        assertEquals(listOf(painted(optionalRow)), partnersOf(painted(DESIGN_HEADER), listOf(optionalRow, painted(optionalRow))))
    }

    /** Without a background in the design, the first of two equal optional siblings keeps the layer. */
    @Test
    fun `keeps a plain section with the first optional sibling`() {
        val optionalRow = HEADER.copy(isOptional = true)

        assertEquals(listOf<LayoutNode>(optionalRow), partnersOf(DESIGN_HEADER, listOf(optionalRow, painted(optionalRow))))
    }

    /** `Row { Switch() }; if (hasEnd) { Text("To"); Field() }`, where the design has no row with a switch. */
    @Test
    fun `sees the first text of a condition after an extra row`() {
        val steps = align(listOf(text("To"), DESIGN_HEADER), listOf(PHOTO_ROW.copy(isOptional = false), condition("To")))

        assertEquals(listOf(text("To"), HEADER), steps.filterIsInstance<MatchedPair>().map { it.compose })
    }

    /** `if (isPlanned) { Text("Planned"); ... } else { Text("To"); ... }`, where the design shows the second branch. */
    @Test
    fun `sees the first text of a later branch after an extra row`() {
        val branches = ChoiceNode(listOf("Planned", "To").map { ChoiceBranch(listOf(text(it), HEADER)) })

        val steps = align(listOf(text("To"), DESIGN_HEADER), listOf(PHOTO_ROW.copy(isOptional = false), branches))

        assertEquals(listOf(text("To"), HEADER), steps.filterIsInstance<MatchedPair>().map { it.compose })
    }

    /** The condition shows another text, so nothing tells that the design text belongs to it. */
    @Test
    fun `leaves the design text without a partner when the condition has another text`() {
        val steps = align(listOf(text("To"), DESIGN_HEADER), listOf(PHOTO_ROW.copy(isOptional = false), condition("From")))

        assertEquals(emptyList(), steps.filterIsInstance<MatchedPair>().filter { it.figma == text("To") })
    }

    private fun align(design: List<LayoutNode>, compose: List<LayoutNode>): List<ChildAlignmentStep> =
        SequentialChildAlignmentStrategy().align(design, compose)

    private fun partnersOf(design: LayoutNode, compose: List<LayoutNode>): List<LayoutNode> =
        align(listOf(design), compose).filterIsInstance<MatchedPair>().map { it.compose }

    private companion object {
        private val ICON = LeafNode(LeafKind.ICON)
        private val DESIGN_HEADER = row(text("Aarhus"), ICON)
        private val HEADER = row(text("place.name").copy(textSourceKind = TextSourceKind.EXPRESSION), ICON)
        private val PHOTO_ROW = row(LeafNode(LeafKind.IMAGE)).copy(isOptional = true)

        private fun painted(node: ContainerNode): ContainerNode =
            node.copy(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818")))))

        private fun row(vararg children: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        private fun condition(label: String) =
            ChoiceNode(listOf(ChoiceBranch(listOf(text(label), HEADER)), ChoiceBranch(emptyList())))

        @JvmStatic
        fun firstRowStays(): List<Arguments> = listOf(
            arguments("the first row fits better", HEADER.copy(isOptional = true), PHOTO_ROW.copy(isOptional = false)),
            arguments("both fit equally well", HEADER.copy(isOptional = true), HEADER)
        )
    }
}
