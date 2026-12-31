package alanna.diff.shared

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests [isPaintedSingleChildPair] with a card that shows a picture, or an icon when there is no picture. */
class ContainerEquivalenceTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("equalCards")
    fun `ignores the direction of a card that shows one child`(case: String, children: List<LayoutNode>) {
        assertEquals(true, isPaintedSingleChildPair(DESIGN, card(children)), case)
    }

    /** `FilledIconButton { Icon(...) }` is a row in the code, while the design often centres the icon in a column. */
    @Test
    fun `ignores the direction of a painted button around one icon`() {
        assertEquals(true, isPaintedSingleChildPair(DESIGN, iconButton(ICON)))
    }

    @Test
    fun `compares the direction of a painted button around a text`() {
        assertEquals(false, isPaintedSingleChildPair(DESIGN, iconButton(text("Save"))))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("differentCards")
    fun `compares the direction in any other case`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertEquals(false, isPaintedSingleChildPair(design, compose), case)
    }

    private companion object {
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))
        private val ICON = LeafNode(LeafKind.ICON)
        private val OPTIONAL_ICON = ICON.copy(isOptional = true)
        private val IMAGE = LeafNode(LeafKind.IMAGE)
        private val DESIGN = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(ICON), style = PAINT)

        private fun iconButton(content: LayoutNode) = card(listOf(content)).copy(role = null)

        private fun card(children: List<LayoutNode>) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = children,
            style = PAINT,
            role = ContainerRole.SURFACE
        )

        @JvmStatic
        fun equalCards(): List<Arguments> = listOf(
            arguments("one child", listOf(IMAGE)),
            arguments("optional icon and image", listOf(OPTIONAL_ICON, IMAGE)),
            arguments("choice and image", listOf(ChoiceNode(listOf(ChoiceBranch(listOf(ICON)), ChoiceBranch(emptyList()))), IMAGE))
        )

        @JvmStatic
        fun differentCards(): List<Arguments> {
            val compose = card(listOf(OPTIONAL_ICON, IMAGE))
            return listOf(
                arguments("two children in the design", DESIGN.copy(children = listOf(ICON, IMAGE)), compose),
                arguments("two children always shown", DESIGN, card(listOf(ICON, IMAGE))),
                arguments("three children", DESIGN, card(listOf(OPTIONAL_ICON, OPTIONAL_ICON, IMAGE))),
                arguments("loop", DESIGN, card(listOf(RepeatNode(nodes = listOf(ICON))))),
                arguments("empty card", DESIGN, card(emptyList())),
                arguments("unpainted design", DESIGN.copy(style = StyleProperties()), compose),
                arguments("unpainted code", DESIGN, compose.copy(style = StyleProperties())),
                arguments("plain column", DESIGN, compose.copy(role = ContainerRole.LAYOUT))
            )
        }
    }
}
