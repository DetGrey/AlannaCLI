package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/** Tests containers with a fixed size against layers in a frame without Auto Layout. */
class SameSizePairingTest {

    @Test
    fun `pairs containers with the layers of the same size in drawing order`() {
        assertEquals(listOf(0 to 0, 2 to 2, 1 to 1), pair(listOf(box(44f), box(60f), box(44f)), listOf("44a", "60", "44b")))
    }

    /** `Box { Box(Modifier.size(44.dp)); if (hasNews) Badge() }` is 44dp wide and high. */
    @Test
    fun `reads the size through a box that draws nothing`() {
        val wrapper = box(null, box(44f), LeafNode(LeafKind.ICON, isOptional = true))

        assertEquals(listOf(0 to 1), pair(listOf(wrapper), listOf("60", "44a")))
    }

    /** Three boxes of 50dp against three frames of 44dp are the same boxes, drawn in another size. */
    @Test
    fun `pairs what is left when each side has one size`() {
        assertEquals(listOf(0 to 0, 1 to 1), pair(listOf(box(50f), box(50f)), listOf("44a", "44b")))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearSizes")
    fun `does not pair when the size does not tell which layer it is`(case: String, compose: List<LayoutNode>, layers: List<String>) {
        assertEquals(emptyList(), pair(compose, layers), case)
    }

    private fun pair(compose: List<LayoutNode>, layers: List<String>): List<Pair<Int, Int>> =
        pairSameSize(compose, layers.map { box(null).copy(id = it) }, HINTS)

    private companion object {
        private val HINTS = LayoutMatchHints(
            designBounds = mapOf("44a" to square(44f), "44b" to square(44.4f), "60" to square(60f))
        )

        private fun square(sizeDp: Float) = DesignBounds(0f, 0f, sizeDp, sizeDp)

        /** A box of [sizeDp] on both sides, or without a size. */
        private fun box(sizeDp: Float?, vararg children: LayoutNode): ContainerNode {
            val size = sizeDp?.let { IrValue.Known(SizingRule.FIXED(DimensionValue.Literal(it).let { value -> IrValue.Known(value) })) }
            return ContainerNode(
                direction = IrValue.Known(LayoutDirection.STACK),
                children = children.toList(),
                constraints = if (size == null) SizingConstraints() else SizingConstraints(horizontal = size, vertical = size)
            )
        }

        @JvmStatic
        fun unclearSizes(): List<Arguments> = listOf(
            arguments("one container for two layers", listOf(box(44f)), listOf("44a", "44b")),
            arguments("one container of another size", listOf(box(50f)), listOf("44a")),
            arguments("layers of different sizes", listOf(box(50f), box(50f)), listOf("44a", "60")),
            arguments("containers without a size", listOf(box(null), box(null)), listOf("44a", "44b"))
        )
    }
}
