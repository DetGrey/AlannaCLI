package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedRepeat
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests frames without Auto Layout where the code and the design group the same layers differently. */
class FreeLayerPairingTest {

    /** `Box(Modifier.padding(16.dp)) { Row { ... }; Column { ... } }` against a row and a column in the screen. */
    @Test
    fun `opens a padded box when every child finds a layer`() {
        assertEquals(listOf<LayoutNode>(DAYS, TIMES), pairs(listOf(DAYS, TIMES), listOf(PADDED_BOX)).map { it.figma })
    }

    @Test
    fun `moves the padding of an opened box to the children that fill the width`() {
        val paddings = pairs(listOf(DAYS, TIMES), listOf(PADDED_BOX)).map { (it.compose as ContainerNode).padding }

        assertEquals(listOf(SIDE_PADDING, IrValue.Known(PaddingValues())), paddings)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("closedBoxes")
    fun `keeps a padded box whole`(case: String, box: ContainerNode) {
        assertEquals(emptyList(), pairs(listOf(DAYS, TIMES), listOf(box)), case)
    }

    /** `Box { days.forEach { Day(it) } }` against a frame that only holds days. */
    @Test
    fun `reads every layer as an item of the only loop`() {
        val steps = align(listOf(day("1"), day("2"), day("3")), listOf(DAY_LOOP))

        assertEquals(listOf(3), steps.filterIsInstance<MatchedRepeat>().map { it.figmaGroups.size })
    }

    @Test
    fun `leaves out a layer of another kind than the item`() {
        val steps = align(listOf(day("1"), day("2"), LeafNode(LeafKind.DIVIDER)), listOf(DAY_LOOP))

        assertEquals(listOf(2), steps.filterIsInstance<MatchedRepeat>().map { it.figmaGroups.size })
    }

    /** `Box { Image(); Text(name) }` against a vector icon and a text. */
    @Test
    fun `pairs an icon with an image when they are the only graphics`() {
        assertEquals(listOf(IMAGE), pairs(listOf(ICON, text("Bus")), listOf(IMAGE, dataText())).filter { it.figma === ICON }.map { it.compose })
    }

    @Test
    fun `does not choose between two images for an icon`() {
        val steps = pairs(listOf(ICON, text("Bus")), listOf(IMAGE, IMAGE.copy(name = "Other"), dataText()))

        assertEquals(emptyList(), steps.filter { it.figma === ICON })
    }

    /** `Box { Image(); Text(name); Text(date) }` against `Group 1 > [Picture, Name, Date]`. */
    @Test
    fun `opens a group that draws nothing`() {
        assertEquals(GROUPED, openFreeGroups(listOf(GROUP), CODE_IN_PARENT, HINTS))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptGroups")
    fun `keeps a group that is a layer of its own`(case: String, group: ContainerNode, compose: List<LayoutNode>) {
        assertEquals(null, openFreeGroups(listOf(group), compose, HINTS), case)
    }

    @Test
    fun `pairs the layers of an opened group`() {
        assertEquals(GROUPED, pairs(listOf(GROUP), CODE_IN_PARENT).map { it.figma })
    }

    private fun pairs(design: List<LayoutNode>, compose: List<LayoutNode>): List<MatchedPair> =
        align(design, compose).filterIsInstance<MatchedPair>()

    private fun align(design: List<LayoutNode>, compose: List<LayoutNode>): List<ChildAlignmentStep> =
        SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = design,
            composeChildren = compose,
            figmaDirection = NO_AUTO_LAYOUT,
            matchHints = HINTS,
            composeDirection = IrValue.Known(LayoutDirection.STACK)
        ).steps

    private companion object {
        private val NO_AUTO_LAYOUT = IrValue.Unknown("No Auto Layout")
        private val SIDE_PADDING = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f))
        private val FILL = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))
        private val ICON = LeafNode(LeafKind.ICON, name = "Vector")
        private val IMAGE = LeafNode(LeafKind.IMAGE, name = "Photo")

        private val DAYS = container(LayoutDirection.HORIZONTAL, text("Mon"), text("Tue"), ICON)
        private val TIMES = container(LayoutDirection.VERTICAL, text("10:00"), text("12:00"))
        private val PADDED_BOX = container(
            LayoutDirection.STACK,
            container(LayoutDirection.HORIZONTAL, dataText(), dataText(), ICON).copy(constraints = FILL),
            container(LayoutDirection.VERTICAL, dataText(), dataText())
        ).copy(padding = SIDE_PADDING)

        private val DAY_LOOP = RepeatNode(nodes = listOf(container(LayoutDirection.VERTICAL, dataText(), dataText())))

        private val GROUPED = listOf(IMAGE.copy(id = "picture"), text("Bus"), text("Monday"))
        private val GROUP = ContainerNode(NO_AUTO_LAYOUT, children = GROUPED, name = "Group 1")
        private val CODE_IN_PARENT = listOf(IMAGE, text("Bus"), text("Monday"))
        private val HINTS = LayoutMatchHints(designBounds = mapOf("picture" to DesignBounds(0f, 0f, 40f, 40f)))

        private fun day(number: String) = container(LayoutDirection.VERTICAL, text("Mon"), text(number))

        /** A text whose value is only known when the app runs. */
        private fun dataText() = text("label").copy(textSourceKind = TextSourceKind.EXPRESSION)

        private fun container(direction: LayoutDirection, vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(direction), children = children.toList())

        @JvmStatic
        fun closedBoxes(): List<Arguments> = listOf(
            arguments("a child without a layer", PADDED_BOX.copy(children = PADDED_BOX.children + DAY_LOOP)),
            arguments("a painted box", PADDED_BOX.copy(style = PAINT)),
            arguments("a padded column", PADDED_BOX.copy(direction = IrValue.Known(LayoutDirection.VERTICAL)))
        )

        @JvmStatic
        fun keptGroups(): List<Arguments> = listOf(
            arguments("a painted group", GROUP.copy(style = PAINT), CODE_IN_PARENT),
            arguments("a group with Auto Layout", GROUP.copy(direction = IrValue.Known(LayoutDirection.VERTICAL)), CODE_IN_PARENT),
            arguments("one container in the code", GROUP, listOf(container(LayoutDirection.STACK, IMAGE, text("Bus")))),
            arguments("a loop in the code", GROUP, CODE_IN_PARENT + DAY_LOOP),
            arguments("a navigation bar", GROUP.copy(name = "Tab Bar"), CODE_IN_PARENT)
        )
    }
}
