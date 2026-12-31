package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutDirection.HORIZONTAL
import alanna.core.ir.LayoutDirection.VERTICAL
import alanna.core.ir.LayoutNode
import alanna.core.ir.StyleProperties
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Tests when the code's root is compared with the design's content instead of the screen around it. */
class RootPreparationTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("screensWithOneContent")
    fun `puts a root in another direction inside the screen`(case: String, design: ContainerNode) {
        assertEquals(container(VERTICAL, CODE_ROOT), wrapRootOfSoleContent(design, CODE_ROOT), case)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherScreens")
    fun `keeps the root`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(compose, wrapRootOfSoleContent(design, compose), case)
    }

    /** `Box { Scaffold { ... }; if (isOpen) Dialog { ... } }` where the design draws the dialog open. */
    @Test
    fun `keeps the root when the design draws its dialog`() {
        val root = container(VERTICAL, CONTENT, DIALOG)

        assertSame(root, unwrapSingleChildRootShell(container(VERTICAL, MENU, SCRIM), root))
    }

    /** A menu does not darken the screen, so the scrim belongs to something else. */
    @Test
    fun `opens the root when the code only has a menu`() {
        val root = container(VERTICAL, CONTENT, DIALOG.copy(isModal = false))

        assertSame(CONTENT, unwrapSingleChildRootShell(container(VERTICAL, MENU, SCRIM), root))
    }

    private companion object {
        private val MENU = text("Menu")
        private val LIST = text("List")
        private val CODE_ROOT = container(HORIZONTAL, MENU, LIST)
        private val CONTENT = container(HORIZONTAL, MENU, LIST)
        private val DIALOG = container(VERTICAL, text("Sure?")).copy(isOptional = true, isOverlay = true, isModal = true)
        private val SCRIM = container(VERTICAL, container(VERTICAL, text("July"))).copy(
            isOverlay = true,
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#7A000000"))))
        )
        private val TOOLTIP = container(VERTICAL, text("Tip")).copy(isOverlay = true)

        private fun container(direction: LayoutDirection, vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(direction), children = children.toList())

        @JvmStatic
        fun screensWithOneContent(): List<Arguments> = listOf(
            arguments("content directly in the screen", container(VERTICAL, CONTENT, TOOLTIP)),
            arguments("content inside a frame", container(VERTICAL, container(VERTICAL, CONTENT), TOOLTIP))
        )

        @JvmStatic
        fun otherScreens(): List<Arguments> = listOf(
            arguments("no layer on top", container(VERTICAL, CONTENT), CODE_ROOT),
            arguments("two children in the flow", container(VERTICAL, MENU, CONTENT, TOOLTIP), CODE_ROOT),
            arguments("same direction", container(VERTICAL, CONTENT, TOOLTIP), container(VERTICAL, MENU, LIST)),
            arguments("content in another direction", container(VERTICAL, container(VERTICAL, MENU, LIST), TOOLTIP), CODE_ROOT)
        )
    }
}
