package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals

/**
 * Tests sibling-level alignment independently of traversal and diagnostic formatting.
 */
class ChildAlignmentStrategyTest {
    private val strategy = SequentialChildAlignmentStrategy()

    /**
     * Verifies that one extra sibling does not shift subsequent same-type pairs.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("semanticCases")
    fun `realigns same type siblings using their direct signals`(
        signal: String,
        figma: LayoutNode,
        extra: LayoutNode,
        matched: LayoutNode
    ) {
        val tail = TextNode("Footer", IrValue.Known(14f))

        val steps = strategy.align(listOf(figma, tail), listOf(extra, matched, tail))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(extra),
                ChildAlignmentStep.MatchedPair(figma, matched),
                ChildAlignmentStep.MatchedPair(tail, tail)
            ),
            steps,
            signal
        )
    }

    /**
     * Verifies that a stronger Figma neighbor identifies a missing Compose sibling.
     */
    @Test
    fun `realigns after a missing middle text node`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val subtitle = title.copy(text = "Subtitle")
        val save = title.copy(text = "Save")

        val steps = strategy.align(listOf(title, subtitle, save), listOf(title, save))

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(title, title),
                ChildAlignmentStep.UnmatchedFigma(subtitle),
                ChildAlignmentStep.MatchedPair(save, save)
            ),
            steps
        )
    }

    /**
     * Verifies that equal-strength neighbors preserve compatible positions.
     */
    @Test
    fun `keeps position when both lookahead matches are equally strong`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val save = title.copy(text = "Save")

        val steps = strategy.align(listOf(title, save), listOf(save, title))

        assertEquals(
            listOf(ChildAlignmentStep.MatchedPair(title, save), ChildAlignmentStep.MatchedPair(save, title)),
            steps
        )
    }

    /**
     * Verifies that an incompatible pair without positional support produces two unmatched steps.
     */
    @Test
    fun `reports unmatched nodes when incompatible positions have no supporting neighbor`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val image = LeafNode(LeafKind.IMAGE)
        val icon = LeafNode(LeafKind.ICON)
        val card = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL))

        val steps = strategy.align(listOf(title, image), listOf(icon, card))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedFigma(title),
                ChildAlignmentStep.UnmatchedCompose(icon),
                ChildAlignmentStep.TypeMismatch(image, card)
            ),
            steps
        )
    }

    /**
     * Verifies that an optional node with contradictory text does not consume the Figma position.
     */
    @Test
    fun `skips an optional text node that names a different element`() {
        val save = TextNode("Save", IrValue.Known(14f), name = "Label")
        val help = save.copy(text = "Help", isOptional = true)

        val steps = strategy.align(listOf(save), listOf(help))

        assertEquals(
            listOf(ChildAlignmentStep.SkippedOptionalCompose(help), ChildAlignmentStep.UnmatchedFigma(save)),
            steps
        )
    }

    /**
     * Verifies that matching optional text and text with unavailable content can both be paired.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `matches an optional sibling with matching or unresolved text`(literal: Boolean) {
        val title = TextNode("Screen Title", IrValue.Known(14f))
        val compose = if (literal) {
            title.copy(text = " screen title ", isOptional = true)
        } else {
            title.copy(text = "screenTitle", textSourceKind = TextSourceKind.EXPRESSION, isOptional = true)
        }

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(title, compose)), strategy.align(listOf(title), listOf(compose)))
    }

    /**
     * Verifies that a pending control node cannot supply a lookahead candidate before it is resolved.
     */
    @Test
    fun `does not use an unexpanded choice as a lookahead sibling`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val help = title.copy(text = "Help")
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(title)), ChoiceBranch(emptyList())))

        val steps = strategy.align(listOf(title), listOf(help, choice))

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(title, help)), steps)
    }

    /**
     * Verifies that a wide list of choices and repeats reserves the remaining required slots.
     */
    @Test
    fun `aligns wide lists of choices and repeats without losing later siblings`() {
        val icon = LeafNode(LeafKind.ICON)
        val label = TextNode("Item", IrValue.Known(14f))
        val repeat = RepeatNode(listOf(icon), count = IrValue.Known(1))
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(label))))
        val repetitions = 10_000
        val figma = List(repetitions * 2) { if (it % 2 == 0) icon else label }
        val compose = List(repetitions * 2) { if (it % 2 == 0) repeat else choice }

        val steps = strategy.align(figma, compose)

        val expected = List(repetitions * 2) {
            if (it % 2 == 0) ChildAlignmentStep.MatchedRepeat(repeat, listOf(listOf(icon)))
            else ChildAlignmentStep.MatchedPair(label, label)
        }
        assertEquals(expected, steps)
    }

    companion object {
        /**
         * Supplies direct signals for each concrete node category.
         */
        @JvmStatic
        fun semanticCases(): List<Arguments> {
            val title = TextNode("Save", IrValue.Known(14f), name = "Primary Action")
            val card = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Card")
            val icon = LeafNode(LeafKind.ICON)

            return listOf(
                Arguments.of("text over layer name", title, title.copy(text = "Cancel"), title.copy(text = " save ", name = "Button Label")),
                Arguments.of("container name over direction", card, card.copy(name = "Banner"), card.copy(name = " card ", direction = IrValue.Known(LayoutDirection.HORIZONTAL))),
                Arguments.of("specific leaf kind over generic", icon, icon.copy(kind = LeafKind.GENERIC), icon),
                Arguments.of("leaf names within the same kind", icon.copy(name = "Save"), icon.copy(name = "Cancel"), icon.copy(name = " save "))
            )
        }
    }
}
