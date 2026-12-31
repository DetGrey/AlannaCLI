package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.shared.isSingleChildStackEquivalent
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals

/**
 * Tests which containers count as the same although their layout directions differ, and how navigation bars pair.
 */
class SiblingComparisonTest {

    /**
     * Checks that a `Box` equals a design row only when both hold at most one concrete child, and that two
     * empty containers also need the same fixed size.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("stackCases")
    fun `a box equals a row around at most one child`(
        case: String,
        designChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        composeSizeDp: Float,
        expected: Boolean
    ) {
        val design = container(LayoutDirection.HORIZONTAL, designChildren, sizeDp = 30f)
        val compose = container(LayoutDirection.STACK, composeChildren, composeSizeDp)

        assertEquals(expected, isSingleChildStackEquivalent(design, compose), case)
    }

    /**
     * Checks that a `Canvas` with a fixed height stands for a frame of shapes, such as the bars of a chart. It does
     * not stand for a frame with text, and a `Canvas` without a fixed size often lies behind other content.
     */
    @ParameterizedTest(name = "fixed={0}, draws itself={1}, text in design={2} -> {3}")
    @CsvSource("true, true, false, true", "false, true, false, false", "true, false, false, false", "true, true, true, false")
    fun `a drawing with a fixed size equals a frame of shapes`(
        isFixed: Boolean,
        drawsItself: Boolean,
        hasText: Boolean,
        expected: Boolean
    ) {
        val bar = LeafNode(LeafKind.GENERIC)
        val design = container(LayoutDirection.HORIZONTAL, listOf(bar, if (hasText) TextNode("Mon", IrValue.Absent) else bar), sizeDp = 30f)
        val height = if (isFixed) SizingRule.FIXED(140f) else SizingRule.FILL()
        val canvas = LeafNode(
            LeafKind.GENERIC,
            isFreeDrawing = drawsItself,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(height))
        )

        assertEquals(expected, isStructurallyCompatible(design, canvas))
    }

    /**
     * Checks that a marked top bar pairs with a design layer named as a top bar, and never with a bottom bar.
     */
    @ParameterizedTest
    @CsvSource("Top Navigation, true", "Tab Bar, false")
    fun `a navigation bar only pairs with a bar of the same region`(designName: String, isPaired: Boolean) {
        val design = container(LayoutDirection.HORIZONTAL, listOf(icon, icon), sizeDp = 30f).copy(name = designName)
        val bar = container(LayoutDirection.HORIZONTAL, listOf(icon, icon), sizeDp = 30f).copy(name = "AppTopBar")

        val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(design, LeafNode(kind = LeafKind.IMAGE)),
            composeChildren = listOf(bar),
            figmaDirection = IrValue.Unknown("No Auto Layout"),
            matchHints = LayoutMatchHints(compose = ComposeMatchHintsBuilder().build())
        ).steps

        assertEquals(isPaired, steps.any { it is ChildAlignmentStep.MatchedPair && it.compose.name == "AppTopBar" })
    }

    /** Kits name the button by its size and add a label, e.g. `LargeFloatingActionButton (Add)`. */
    @ParameterizedTest
    @CsvSource(
        "LargeFloatingActionButton (Add), true",
        "Floating action button, true",
        "Action button, false",
        "FloatingActionButtonMenu, false"
    )
    fun `recognises a floating action button on the end of its name`(designName: String, expected: Boolean) {
        val design = container(LayoutDirection.HORIZONTAL, listOf(icon), sizeDp = 96f).copy(name = designName)
        val button = container(LayoutDirection.STACK, listOf(icon), sizeDp = 56f).copy(role = ContainerRole.FLOATING_ACTION_BUTTON)

        assertEquals(expected, isFloatingActionButtonPair(design, button))
    }

    /** The bar in a design is named after its shape, so only the drag handle may match it under another name. */
    @ParameterizedTest(name = "drag handle={0} -> matches {0}")
    @ValueSource(booleans = [true, false])
    fun `a drag handle matches a shape with another name`(isDragHandle: Boolean) {
        val bar = LeafNode(LeafKind.GENERIC, name = "Rectangle")
        val control = LeafNode(LeafKind.CONTROL, name = "DragHandle", isDragHandle = isDragHandle)

        assertEquals(isDragHandle, compareSiblings(bar, control).hasSemanticMatch)
    }

    companion object {
        private val icon = LeafNode(kind = LeafKind.ICON)
        private val loop = RepeatNode(nodes = listOf(icon))

        private fun container(direction: LayoutDirection, children: List<LayoutNode>, sizeDp: Float): ContainerNode {
            val size = IrValue.Known(SizingRule.FIXED(sizeDp))
            return ContainerNode(IrValue.Known(direction), children = children, constraints = SizingConstraints(size, size))
        }

        private fun choice(vararg branches: List<LayoutNode>) = ChoiceNode(branches.map { ChoiceBranch(it) })

        @JvmStatic
        fun stackCases(): List<Arguments> = listOf(
            arguments("one child on both sides", listOf(icon), listOf(icon), 50f, true),
            arguments("two design children", listOf(icon, icon), listOf(icon), 30f, false),
            arguments("two Compose children", listOf(icon), listOf(icon, icon), 30f, false),
            arguments("a loop can draw any number", listOf(icon), listOf(loop), 30f, false),
            arguments("both empty with the same size", emptyList<LayoutNode>(), emptyList<LayoutNode>(), 30f, true),
            arguments("both empty with different sizes", emptyList<LayoutNode>(), emptyList<LayoutNode>(), 50f, false),
            arguments("only the design holds a child", listOf(icon), emptyList<LayoutNode>(), 30f, false),
            arguments("one child per branch", listOf(icon), listOf(choice(listOf(icon), listOf(icon))), 50f, true),
            arguments("a branch with two children", listOf(icon), listOf(choice(listOf(icon), listOf(icon, icon))), 50f, false),
            arguments("a branch may be empty like the design", emptyList<LayoutNode>(), listOf(choice(listOf(icon), emptyList())), 50f, true),
            arguments("every branch draws, but the design does not", emptyList<LayoutNode>(), listOf(choice(listOf(icon), listOf(icon))), 30f, false)
        )
    }
}
