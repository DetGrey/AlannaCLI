package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** Tests when a design frame without Auto Layout is opened, e.g. a map area whose layers the code has in one box. */
class FreeLayerFoldingTest {

    @Test
    fun `opens the frame when the code puts its layers in one box`() {
        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(DESIGN, box(MARKER, PANEL)))

        assertEquals(listOf<LayoutNode>(MARKER, PANEL), folded.children)
    }

    /** A column does not put its children on top of each other, and a box with one child has no layers. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("otherContainers")
    fun `keeps the frame for a container without layers`(case: String, compose: ContainerNode) {
        assertSame<LayoutNode>(DESIGN, foldSingleChildFigmaContainer(DESIGN, compose), case)
    }

    private companion object {
        private val MARKER = text("Marker")
        private val PANEL = text("Panel")

        /** `Content > Map > [marker, panel]`, where only `Content` uses Auto Layout. */
        private val DESIGN = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(ContainerNode(IrValue.Unknown("No Auto Layout"), children = listOf(MARKER, PANEL)))
        )

        private fun box(vararg layers: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.STACK), children = layers.toList())

        @JvmStatic
        fun otherContainers(): List<Arguments> = listOf(
            arguments("column", box(MARKER, PANEL).copy(direction = IrValue.Known(LayoutDirection.VERTICAL))),
            arguments("box with one child", box(PANEL))
        )
    }
}
