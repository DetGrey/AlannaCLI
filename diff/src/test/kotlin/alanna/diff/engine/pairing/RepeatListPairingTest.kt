package alanna.diff.engine.pairing

import alanna.core.ir.IrValue
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals

/** Tests where [RepeatListPairing.matchLooseItems] finds the items of a loop, e.g. the markers on a map. */
class RepeatListPairingTest {

    @ParameterizedTest(name = "{0} other layers first")
    @ValueSource(ints = [0, 1, 2])
    fun `starts at the first layer that fits the loop`(otherLayers: Int) {
        val layers = List(otherLayers) { text("Label $it") } + listOf(marker("1"), marker("2"))

        val items = pairing.matchLooseItems(LOOP, layers, LayoutMatchHints())

        assertEquals(RepeatListPairing.LooseItems(otherLayers, RepeatMatchResult(listOf(listOf(marker("1")), listOf(marker("2"))), 2)), items)
    }

    /** One layer that looks like an item can belong to something else. */
    @Test
    fun `does not start at a later layer for one item`() {
        val items = pairing.matchLooseItems(LOOP, listOf(text("Label"), marker("1"), text("Hint")), LayoutMatchHints())

        assertEquals(0, items.match.consumedFigmaCount)
    }

    /** The label stays free, so it is reported as missing and not taken by the loop. */
    @Test
    fun `leaves the layers before the items unpaired`() {
        val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(text("Label"), marker("1"), marker("2")),
            composeChildren = listOf(LOOP),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        ).steps

        assertEquals(
            listOf(ChildAlignmentStep.UnmatchedFigma(text("Label"))),
            steps.filterIsInstance<ChildAlignmentStep.UnmatchedFigma>()
        )
    }

    private companion object {
        private val pairing = RepeatListPairing(RepeatNodeMatcher())

        /** `places.forEach { Icon(marker, Modifier.size(36.dp)) }`. */
        private val LOOP = RepeatNode(nodes = listOf(marker(null)))

        private fun marker(id: String?): LayoutNode {
            val size = IrValue.Known(SizingRule.FIXED(36f))
            return LeafNode(LeafKind.ICON, id = id, constraints = SizingConstraints(size, size))
        }
    }
}
