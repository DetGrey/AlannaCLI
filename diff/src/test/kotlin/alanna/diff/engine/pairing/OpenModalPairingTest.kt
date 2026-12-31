package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.StyleProperties
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Tests a dialog or sheet that the design draws open and that shares no text with the code. */
class OpenModalPairingTest {

    @Test
    fun `pairs the only dialog with the surface under the scrim`() {
        assertEquals(OpenModal(SCRIM, SURFACE, DIALOG), pairOpenModal(listOf(TITLE, SCRIM), listOf(TITLE, MENU, DIALOG)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearDialogs")
    fun `does not guess which dialog the design draws`(case: String, design: List<LayoutNode>, compose: List<LayoutNode>) {
        assertNull(pairOpenModal(design, compose), case)
    }

    /** A menu is also an overlay, but it does not darken the screen. */
    @Test
    fun `aligns the dialog with the surface and leaves the menu`() {
        val steps = SequentialChildAlignmentStrategy().align(listOf(TITLE, SCRIM), listOf(TITLE, MENU, DIALOG))

        assertEquals(listOf(MatchedPair(SURFACE, DIALOG), MatchedPair(TITLE, TITLE)), steps.filterIsInstance<MatchedPair>())
    }

    private companion object {
        private val TITLE = text("Booking")
        private val SURFACE = column(text("July"), text("1"), text("2")).copy(isOverlay = true)
        private val SCRIM = column(SURFACE.copy(isOverlay = false)).copy(isOverlay = true, style = paint("#7A000000"))
        private val DIALOG = column(LeafNode(LeafKind.CONTROL)).copy(isOverlay = true, isOptional = true, isModal = true)
        private val MENU = column(text("Copy"), text("Move")).copy(isOverlay = true, isOptional = true)

        private fun column(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())

        private fun paint(hex: String) =
            StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(hex))))

        @JvmStatic
        fun unclearDialogs(): List<Arguments> = listOf(
            arguments("only a menu in the code", listOf(TITLE, SCRIM), listOf(TITLE, MENU)),
            arguments("two dialogs in the code", listOf(TITLE, SCRIM), listOf(DIALOG, DIALOG.copy(name = "Other"))),
            arguments("two scrims in the design", listOf(SCRIM, SCRIM.copy(name = "Other")), listOf(DIALOG)),
            arguments("an opaque layer in the design", listOf(SCRIM.copy(style = paint("#FF000000"))), listOf(DIALOG))
        )
    }
}
