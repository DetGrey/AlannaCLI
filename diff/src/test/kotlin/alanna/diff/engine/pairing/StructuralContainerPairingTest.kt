package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.pairing.StructuralContainerPairing.Candidate
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals

/**
 * Tests for pairing containers by their direction, child count and kinds of children.
 */
class StructuralContainerPairingTest {

    private val pairing = StructuralContainerPairing()

    /** A tab as a box around an image, e.g. `Box { Image(...) }`. */
    private fun imageTab() = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", children = listOf(LeafNode(LeafKind.IMAGE)))

    /** A design frame around one icon. */
    private fun iconFrame() = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), name = "Frame", children = listOf(LeafNode(LeafKind.ICON)))

    private fun row(children: List<LayoutNode>) = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), name = "Row", children = children)

    private fun design(children: List<LayoutNode>, direction: IrValue<LayoutDirection> = IrValue.Unknown("No Auto Layout")) =
        ContainerNode(direction, name = "Layer", children = children)

    /** Pairs [compose] with the [designs] and returns the indices of the paired designs. */
    private fun pairedDesigns(compose: ContainerNode, vararg designs: ContainerNode): List<Int> =
        pairing.pair(designs.mapIndexed { index, figma -> Candidate(composeIndex = 0, figmaIndex = index, compose, figma) })
            .map { it.figmaIndex }

    /** A row of four tabs takes the only design layer with four icon frames. */
    @Test
    fun `pairs a container with the only layer built alike`() {
        val icons = design(List(4) { iconFrame() })
        val button = design(List(2) { iconFrame() })

        assertEquals(listOf(1), pairedDesigns(row(List(4) { imageTab() }), button, icons))
    }

    @Test
    fun `pairs nothing when two layers fit the same container`() {
        val icons = design(List(4) { iconFrame() })

        assertEquals(emptyList(), pairedDesigns(row(List(4) { imageTab() }), icons, icons))
    }

    @Test
    fun `pairs nothing when two containers fit the same layer`() {
        val icons = design(List(4) { iconFrame() })
        val tabs = row(List(4) { imageTab() })

        assertEquals(emptyList(), pairing.pair(listOf(Candidate(0, 0, tabs, icons), Candidate(1, 0, tabs, icons))))
    }

    /** The direction is only compared when the design frame has Auto Layout. */
    @ParameterizedTest(name = "design direction {0}")
    @EnumSource(LayoutDirection::class)
    fun `compares a known design direction`(direction: LayoutDirection) {
        val icons = design(List(4) { iconFrame() }, IrValue.Known(direction))

        val expected = if (direction == LayoutDirection.HORIZONTAL) listOf(0) else emptyList()
        assertEquals(expected, pairedDesigns(row(List(4) { imageTab() }), icons))
    }

    /** `Row { Text(); if (showHint) Text() }` is drawn with one or two texts, never with three. */
    @ParameterizedTest(name = "{0} design texts -> paired {1}")
    @CsvSource("0, false", "1, true", "2, true", "3, false")
    fun `counts an optional child as zero or one layer`(layers: Int, expectPaired: Boolean) {
        val text = TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val compose = row(listOf(text, text.copy(isOptional = true)))
        val figma = design(List(layers) { TextNode("Label", IrValue.Absent) })

        assertEquals(if (expectPaired) listOf(0) else emptyList(), pairedDesigns(compose, figma))
    }

    /** A loop can be drawn with any number of items, but one item does not show that it is a loop. */
    @ParameterizedTest(name = "{0} design items -> paired {1}")
    @CsvSource("1, false", "2, true", "6, true")
    fun `pairs a loop with two or more items`(items: Int, expectPaired: Boolean) {
        val compose = row(listOf(RepeatNode(listOf(imageTab()))))

        assertEquals(if (expectPaired) listOf(0) else emptyList(), pairedDesigns(compose, design(List(items) { iconFrame() })))
    }

    /** `Row { Image(); Text() }` needs both an image and a text in the design. */
    @ParameterizedTest(name = "design children: {0}")
    @ValueSource(strings = ["icon and text", "text and icon", "two texts", "two icons"])
    fun `gives each child its own layer of the same kind`(case: String) {
        val icon = LeafNode(LeafKind.ICON)
        val text = TextNode("Label", IrValue.Absent)
        val layers = when (case) {
            "icon and text" -> listOf(icon, text)
            "text and icon" -> listOf(text, icon)
            "two texts" -> listOf(text, text)
            else -> listOf(icon, icon)
        }
        val compose = row(listOf(LeafNode(LeafKind.IMAGE), TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)))

        val expected = if (case.startsWith("two")) emptyList() else listOf(0)
        assertEquals(expected, pairedDesigns(compose, design(layers)))
    }

    @Test
    fun `does not pair empty containers`() {
        assertEquals(emptyList(), pairedDesigns(row(emptyList()), design(emptyList())))
    }

    /** `Row { people.forEach { Avatar(it) } }` next to a text is the design's group of avatars. */
    @ParameterizedTest(name = "group of {0}")
    @ValueSource(ints = [2, 3])
    fun `matches a container that only holds a loop with a group of its items`(items: Int) {
        val text = TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val compose = row(listOf(text, row(listOf(RepeatNode(listOf(row(listOf(text))))))))
        val label = TextNode("Label", IrValue.Absent)
        val group = design(List(items) { design(listOf(label)) })

        assertEquals(listOf(0), pairedDesigns(compose, design(listOf(label, group))))
    }

    /** Every layer in the group must be like the loop's items, otherwise the group is something else. */
    @Test
    fun `does not match a loop with a group of other layers`() {
        val text = TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val label = TextNode("Label", IrValue.Absent)
        val compose = row(listOf(text, row(listOf(RepeatNode(listOf(imageTab()))))))

        assertEquals(emptyList(), pairedDesigns(compose, design(listOf(label, design(listOf(iconFrame(), label))))))
    }
}
