package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** Tests that a layer on top of the content does not take the container that holds the content in the code. */
class SoleContentPairingTest {

    /** The tooltip shares a text with the code's content, but the content is the only layer in the flow. */
    @Test
    fun `pairs the only content on each side with each other`() {
        assertEquals(CONTENT, partnerOf(CODE_CONTENT, design = listOf(CONTENT, TOOLTIP), compose = listOf(CODE_CONTENT)))
    }

    /** With another container in the flow, the layer on top can belong to the one that shares its text. */
    @Test
    fun `lets a layer on top take a container when the code has several`() {
        val other = column(text("Photos"))

        assertEquals(TOOLTIP, partnerOf(CODE_CONTENT, design = listOf(CONTENT, TOOLTIP), compose = listOf(other, CODE_CONTENT)))
    }

    private fun partnerOf(node: LayoutNode, design: List<LayoutNode>, compose: List<LayoutNode>): LayoutNode? =
        SequentialChildAlignmentStrategy().align(design, compose)
            .filterIsInstance<MatchedPair>().singleOrNull { it.compose == node }?.figma

    private companion object {
        private val CONTENT = column(text("Photos"), text("Albums"))
        private val TOOLTIP = column(text("Edit"), text("Crop before you share")).copy(isOverlay = true)
        private val CODE_CONTENT = column(text("Edit"), text("Crop before you share"))

        private fun column(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = children.toList())
    }
}
