package alanna.diff.engine.pairing

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.shared.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests that the space between two neighbours is compared as one distance, no matter if it is written as a gap or
 * as empty space inside a neighbour.
 */
class VisibleGapAlignmentTest {

    /** A column with an image and a plain container, in the design with a 16dp gap. */
    private val design = column(GAP_DP, listOf(image("image"), column(id = "content")))

    @ParameterizedTest
    @MethodSource("equalDistances")
    fun `reports nothing when the visible distance is the same`(second: ContainerNode) {
        assertEquals(emptyList(), findings(design, column(0f, listOf(image(), second))))
    }

    /** `Row(Modifier.padding(bottom = 16.dp))` before the next element. */
    @Test
    fun `counts the space after the first neighbour`() {
        val design = column(GAP_DP, listOf(column(id = "content"), image("image")))
        val compose = column(0f, listOf(column(padding = PaddingValues(bottomDp = GAP_DP)), image()))

        assertEquals(emptyList(), findings(design, compose))
    }

    /** The design keeps the space in its child, and the code has it as a gap. */
    @Test
    fun `counts empty space in the design`() {
        val design = column(0f, listOf(image("image"), column(id = "content", padding = PaddingValues(topDp = GAP_DP))))

        assertEquals(emptyList(), findings(design, column(GAP_DP, listOf(image(), column()))))
    }

    /** Start and end padding work the same between the children of a row. */
    @Test
    fun `counts the space between the children of a row`() {
        val row = IrValue.Known(LayoutDirection.HORIZONTAL)
        val compose = column(0f, listOf(image(), column(padding = PaddingValues(startDp = GAP_DP))))

        assertEquals(emptyList(), findings(design.copy(direction = row), compose.copy(direction = row)))
    }

    /** Only the gap that differs is reported, with the values from the code. */
    @Test
    fun `reports only the gap that differs`() {
        val design = design.copy(children = design.children + image("last"))
        val compose = column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP)), image()))

        assertEquals(listOf("SPACING_MISMATCH 16dp 0dp"), findings(design, compose))
    }

    @ParameterizedTest
    @ValueSource(floats = [8f, 24f])
    fun `keeps both nodes when the visible distance differs`(dp: Float) {
        assertUnchanged(column(0f, listOf(image(), column(padding = PaddingValues(topDp = dp)))))
    }

    /** The background starts right after the image, so the padding inside it is not seen as a distance. */
    @Test
    fun `does not count padding inside a painted neighbour`() {
        val painted = column(id = "content").copy(style = background)
        val compose = column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP)).copy(style = background)))

        assertNull(align(design.copy(children = listOf(image("image"), painted)), compose))
    }

    @Test
    fun `does not count the space when only the code paints the neighbour`() {
        assertUnchanged(column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP)).copy(style = background))))
    }

    @Test
    fun `does not count padding that could not be read`() {
        assertUnchanged(column(0f, listOf(image(), column().copy(padding = IrValue.Unknown("Padding is a variable")))))
    }

    /** `contentPadding` below the last item is only seen when the list is scrolled to its end. */
    @Test
    fun `does not count content padding after the last item of a list`() {
        val design = column(GAP_DP, listOf(column(id = "content"), image("image")))

        assertNull(align(design, column(0f, listOf(list(PaddingValues(bottomDp = GAP_DP)), image()))))
    }

    /** `Arrangement.SpaceBetween` decides the gap at runtime. */
    @Test
    fun `does not compare a container that spreads its children`() {
        val compose = column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP))))

        assertUnchanged(compose.copy(alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN))))
    }

    @Test
    fun `does not compare the slots of a scaffold`() {
        val compose = column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP))))

        assertUnchanged(compose.copy(role = ContainerRole.SCAFFOLD))
    }

    /** With an extra element in the code, the gaps do not belong to the same neighbours. */
    @Test
    fun `does not compare when the number of children differs`() {
        assertUnchanged(column(0f, listOf(image(), column(padding = PaddingValues(topDp = GAP_DP)), image())))
    }

    private fun assertUnchanged(compose: ContainerNode) = assertNull(align(design, compose))

    /** Pairs the children by their place and splits the distances. */
    private fun align(design: ContainerNode, compose: ContainerNode): VisibleGapAlignment.Result? =
        VisibleGapAlignment.align(design, compose, design.children.zip(compose.children) { a, b -> ChildAlignmentStep.MatchedPair(a, b) })

    /** Runs only the spacing rule and returns rule, expected and actual value of each finding. */
    private fun findings(design: ContainerNode, compose: ContainerNode): List<String> {
        val rule = SpacingToleranceRule()
        return ConformanceDiffEngine(nodePairEvaluator = rule::evaluate)
            .diff(design, compose, ValidationContext())
            .map { "${it.ruleId} ${it.expected} ${it.actual}" }
    }

    private companion object {
        private const val GAP_DP = 16f

        private val background = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))

        private fun image(id: String? = null): LayoutNode = LeafNode(LeafKind.IMAGE, id = id)

        private fun column(
            gapDp: Float = 0f,
            children: List<LayoutNode> = listOf(LeafNode(LeafKind.ICON, id = "first icon"), LeafNode(LeafKind.ICON, id = "second icon")),
            id: String? = null,
            padding: PaddingValues = PaddingValues()
        ) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(gapDp)),
            padding = IrValue.Known(padding),
            children = children,
            id = id
        )

        /** `LazyColumn(contentPadding = insets) { ... }`. */
        private fun list(insets: PaddingValues) =
            column().copy(scroll = ScrollBehavior(IrValue.Known(insets)), role = ContainerRole.LAZY_LIST)

        /** Ways to write 16dp above the second element without a gap in the parent. */
        @JvmStatic
        fun equalDistances(): List<Arguments> {
            val token = DimensionValue.TokenRef("medium", IrValue.Known(GAP_DP))
            val named = PaddingValues(contributions = mapOf(PaddingEdge.TOP to listOf(IrValue.Known(token))))
            return listOf(
                Arguments.of(column(padding = PaddingValues(topDp = GAP_DP))),
                Arguments.of(column(padding = named)),
                Arguments.of(column().copy(margin = IrValue.Known(PaddingValues(topDp = GAP_DP)))),
                Arguments.of(list(PaddingValues(topDp = GAP_DP))),
                Arguments.of(list(named)),
                Arguments.of(list(PaddingValues(topDp = GAP_DP / 2)).copy(padding = IrValue.Known(PaddingValues(topDp = GAP_DP / 2))))
            )
        }
    }
}
