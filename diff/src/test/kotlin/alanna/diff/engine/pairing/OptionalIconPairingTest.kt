package alanna.diff.engine.pairing

import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests when an icon behind a condition pairs with a design icon that has another name. */
class OptionalIconPairingTest {

    /** `if (image == null) Icon(...)` before the image, where the design draws the placeholder icon. */
    @Test
    fun `pairs an optional icon with the only icon in the design`() {
        assertEquals(listOf(MatchedPair(DESIGN_ICON, ICON)), pairs(listOf(DESIGN_ICON), listOf(ICON, IMAGE)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearIcons")
    fun `does not pair when another element may be meant`(case: String, design: List<LayoutNode>, compose: List<LayoutNode>) {
        assertEquals(emptyList(), pairs(design, compose).filter { it.compose === ICON }, case)
    }

    private fun pairs(design: List<LayoutNode>, compose: List<LayoutNode>): List<MatchedPair> =
        SequentialChildAlignmentStrategy().align(design, compose).filterIsInstance<MatchedPair>()

    private companion object {
        private val DESIGN_ICON = LeafNode(LeafKind.ICON, name = "Picture")
        private val ICON = LeafNode(LeafKind.ICON, name = "Placeholder", isOptional = true)
        private val IMAGE = LeafNode(LeafKind.IMAGE, name = "Photo", isOptional = true)

        @JvmStatic
        fun unclearIcons(): List<Arguments> = listOf(
            arguments("two optional icons", listOf(DESIGN_ICON), listOf(ICON, ICON.copy(name = "Error"))),
            arguments("a text beside the design icon", listOf(DESIGN_ICON, text("Title")), listOf(ICON, text("Title"))),
            arguments("a text in the design", listOf(text("Title")), listOf(ICON, text("Title")))
        )
    }
}
