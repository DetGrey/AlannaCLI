package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests when [HoistedOverlays] moves a floating action button from the content of a screen to the root. The button is
 * written as `Scaffold { Box { List(); Box(Modifier.align(Alignment.BottomEnd)) { AddButton() } } }`.
 */
class HoistedOverlaysTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("buttonLayers")
    fun `moves a button in the content to the root when the design has it there`(case: String, layer: ContainerNode) {
        val content = box(LIST, layer)
        val screen = screen(content)
        val overlays = HoistedOverlays(screen, DESIGN)

        assertEquals(listOf(content, BUTTON.copy(isOverlay = true)), overlays.childrenOf(screen, screen, screen.children), case)
    }

    @Test
    fun `leaves the button out of the content after it is moved`() {
        val content = box(LIST, box(BUTTON))
        val overlays = HoistedOverlays(screen(content), DESIGN)

        assertEquals(listOf<LayoutNode>(LIST), overlays.childrenOf(content, content, content.children))
    }

    /** `if (canEdit) Box { AddButton() }` may be missing in the design without a finding. */
    @Test
    fun `keeps the condition around the button`() {
        val screen = screen(box(LIST, box(BUTTON).copy(isOptional = true)))

        assertTrue(HoistedOverlays(screen, DESIGN).childrenOf(screen, screen, screen.children).last().isOptional)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("screensKeptAsWritten")
    fun `keeps the button where it is written`(case: String, screen: ContainerNode, design: ContainerNode) {
        assertSame(screen.children, HoistedOverlays(screen, design).childrenOf(screen, screen, screen.children), case)
    }

    /** The moved button is only an extra child on the root. */
    @Test
    fun `counts the button only on the root`() {
        val content = box(LIST, box(BUTTON))
        val screen = screen(content)
        val overlays = HoistedOverlays(screen, DESIGN)

        assertEquals(
            listOf(true, false),
            listOf(overlays.addsContentButtonTo(screen, screen), overlays.addsContentButtonTo(content, content))
        )
    }

    private companion object {
        private val ICON = LeafNode(LeafKind.ICON)
        private val LIST = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text("First"), text("Second")))
        private val BUTTON = box(ICON).copy(role = ContainerRole.FLOATING_ACTION_BUTTON)
        private val DESIGN_BUTTON = box(ICON).copy(name = "FAB", isOverlay = true)
        private val DESIGN = screen(LIST, DESIGN_BUTTON)

        private fun box(vararg layers: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.STACK), children = layers.toList())

        private fun screen(vararg children: LayoutNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = children.toList(),
            role = ContainerRole.SCAFFOLD
        )

        @JvmStatic
        fun buttonLayers(): List<Arguments> = listOf(
            arguments("in a box that places it", box(BUTTON)),
            arguments("directly in the content", BUTTON)
        )

        @JvmStatic
        fun screensKeptAsWritten(): List<Arguments> = listOf(
            arguments("no button in the design", screen(box(LIST, box(BUTTON))), screen(LIST)),
            arguments("button in the design's flow", screen(box(LIST, box(BUTTON))), screen(LIST, DESIGN_BUTTON.copy(isOverlay = false))),
            arguments("another overlay in the design", screen(box(LIST, box(BUTTON))), screen(LIST, LIST.copy(name = "Menu", isOverlay = true))),
            arguments("a button on the root too", screen(box(LIST, box(BUTTON)), BUTTON), DESIGN),
            arguments("a box with only the button", screen(box(box(BUTTON))), DESIGN)
        )
    }
}
