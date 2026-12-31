package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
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
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** Tests when a symbol that is typed as text in the design is read as an icon. */
class SymbolIconTest {

    /** The last two take more than one `Char`: a sign with an emoji selector, and an emoji outside the first plane. */
    @ParameterizedTest
    @ValueSource(strings = ["\u263A", "\u270E", "\u00D7", "\u2699\uFE0F", "\uD83D\uDE00"])
    fun `reads one symbol as an icon`(symbol: String) {
        assertEquals(LeafKind.ICON, assertIs<LeafNode>(readSymbolAsIcon(text(symbol), ICON)).kind)
    }

    /** A text layer has the height of a text line, which says nothing about the size of the icon. */
    @Test
    fun `leaves the size of the icon unknown`() {
        val icon = readSymbolAsIcon(text(SMILE), ICON)

        assertIs<IrValue.Unknown>(icon.constraints.horizontal)
    }

    @Test
    fun `keeps the frame around the symbol`() {
        val frame = frame(text(SMILE))

        val read = assertIs<ContainerNode>(readSymbolAsIcon(frame, frame(ICON)))

        assertEquals(LeafKind.ICON, assertIs<LeafNode>(read.children.single()).kind)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("textsKept")
    fun `keeps other texts`(case: String, design: LayoutNode, compose: LayoutNode) {
        assertSame(design, readSymbolAsIcon(design, compose), case)
    }

    private companion object {
        private const val SMILE = "\u263A"
        private val ICON = LeafNode(LeafKind.ICON)

        private fun frame(child: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(child))

        @JvmStatic
        fun textsKept(): List<Arguments> = listOf(
            arguments("a letter", text("A"), ICON),
            arguments("several symbols", text(SMILE + SMILE), ICON),
            arguments("a symbol with a word", text("$SMILE Happy"), ICON),
            arguments("a text in the code", text(SMILE), text(SMILE)),
            arguments("an image in the code", text(SMILE), LeafNode(LeafKind.IMAGE))
        )
    }
}
