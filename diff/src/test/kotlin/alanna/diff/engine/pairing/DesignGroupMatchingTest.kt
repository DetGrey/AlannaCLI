package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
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

/** Tests design frames without Auto Layout that group layers which the code has as siblings or makes in nested loops. */
class DesignGroupMatchingTest {

    /** `Column { Image(); Row { ... } }` where the design has a frame of its own around the picture and the row. */
    @Test
    fun `pairs the layers of a group with the siblings in the code`() {
        val steps = align(listOf(group(PICTURE, LEGEND)), column(PICTURE, CODE_LEGEND))

        assertEquals(listOf<LayoutNode>(PICTURE, LEGEND), steps.filterIsInstance<MatchedPair>().map { it.figma })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptGroups")
    fun `keeps a group that does not fit one place in the code`(case: String, group: ContainerNode, compose: ContainerNode) {
        val steps = align(listOf(group), compose)

        assertEquals(emptyList(), steps.filterIsInstance<MatchedPair>().filter { it.figma === group.children.first() }, case)
    }

    /** `rows.forEach { row -> row.cells.forEach { Cell(Modifier.offset(...)) } }` has no container for a row. */
    @Test
    fun `compares the cells of a nested loop one by one`() {
        val steps = align(listOf(row(CELL, CELL), row(CELL, CELL, CELL)), box(NESTED_LOOP))

        assertEquals(listOf(MatchedRepeat(INNER_LOOP, List(5) { listOf(CELL) })), steps.filterIsInstance<MatchedRepeat>())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherLayers")
    fun `does not read other layers as cells`(case: String, layers: List<LayoutNode>, loop: RepeatNode) {
        assertEquals(null, findNestedLoopCells(loop, layers, StructuralContainerPairing()), case)
    }

    private fun align(design: List<LayoutNode>, compose: ContainerNode): List<ChildAlignmentStep> =
        SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = design,
            composeChildren = compose.children,
            figmaDirection = IrValue.Unknown("No Auto Layout"),
            composeDirection = compose.direction
        ).steps

    private companion object {
        private val PICTURE = LeafNode(LeafKind.IMAGE)
        private val CELL = LeafNode(LeafKind.IMAGE, name = "Cell")
        private val LEGEND = row(text("Free"), text("Taken"))
        private val CODE_LEGEND = row(dataText(), dataText())
        private val INNER_LOOP = RepeatNode(nodes = listOf(LeafNode(LeafKind.IMAGE)))
        private val NESTED_LOOP = RepeatNode(nodes = listOf(INNER_LOOP))
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))

        /** A text whose value is only known when the app runs. */
        private fun dataText() = text("label").copy(textSourceKind = TextSourceKind.EXPRESSION)

        private fun container(direction: LayoutDirection, children: List<LayoutNode>) =
            ContainerNode(IrValue.Known(direction), children = children)

        private fun row(vararg children: LayoutNode) = container(LayoutDirection.HORIZONTAL, children.toList())
        private fun column(vararg children: LayoutNode) = container(LayoutDirection.VERTICAL, children.toList())
        private fun box(vararg children: LayoutNode) = container(LayoutDirection.STACK, children.toList())
        private fun group(vararg children: LayoutNode) = column(*children)

        @JvmStatic
        fun keptGroups(): List<Arguments> = listOf(
            arguments("another order", group(PICTURE, LEGEND), column(CODE_LEGEND, PICTURE)),
            arguments("a painted group", group(PICTURE, LEGEND).copy(style = PAINT), column(PICTURE, CODE_LEGEND)),
            arguments("two places", group(PICTURE, LEGEND), column(PICTURE, CODE_LEGEND, PICTURE, CODE_LEGEND)),
            arguments("an optional sibling", group(PICTURE, LEGEND), column(PICTURE, CODE_LEGEND.copy(isOptional = true)))
        )

        @JvmStatic
        fun otherLayers(): List<Arguments> = listOf(
            arguments("too few cells", listOf(row(CELL, CELL), CELL), NESTED_LOOP),
            arguments("a layer of another kind", listOf(row(CELL, CELL, CELL), LEGEND), NESTED_LOOP),
            arguments("cells of another kind than the item", List(4) { LeafNode(LeafKind.DIVIDER) }, NESTED_LOOP),
            arguments("a loop without an inner loop", listOf(row(CELL, CELL), row(CELL, CELL)), INNER_LOOP)
        )
    }
}
