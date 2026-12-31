package alanna.diff.engine.preparation

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.Spacing
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertIs
import kotlin.test.assertSame

/** Tests a dialog or sheet with a date picker, which draws the space around its own content. */
class ModalControlInsetsTest {

    @Test
    fun `leaves out the padding when the control is the only content`() {
        assertIs<IrValue.Unknown>(withoutControlInsets(DESIGN, SHEET).padding)
    }

    @Test
    fun `leaves out the spacing when the control is the only content`() {
        assertIs<IrValue.Unknown>(withoutControlInsets(DESIGN, SHEET).spacing)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherContainers")
    fun `keeps the insets of other containers`(case: String, compose: ContainerNode) {
        assertSame(DESIGN, withoutControlInsets(DESIGN, compose), case)
    }

    private companion object {
        private val HANDLE = LeafNode(LeafKind.CONTROL, isOptional = true)
        private val PICKER = LeafNode(LeafKind.CONTROL, isCompositeControl = true)
        private val SHEET = column(HANDLE, PICKER).copy(isOverlay = true, isModal = true)
        private val DESIGN = column(text("July")).copy(
            padding = IrValue.Known(PaddingValues(12f, 12f, 12f, 12f)),
            spacing = IrValue.Known(Spacing.Uniform(12f))
        )

        private fun column(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())

        @JvmStatic
        fun otherContainers(): List<Arguments> = listOf(
            arguments("a column with a control", SHEET.copy(isOverlay = false, isModal = false)),
            arguments("a sheet with a text too", SHEET.copy(children = listOf(text("Pick a day"), PICKER))),
            arguments("a sheet with a simple control", SHEET.copy(children = listOf(LeafNode(LeafKind.CONTROL))))
        )
    }
}
