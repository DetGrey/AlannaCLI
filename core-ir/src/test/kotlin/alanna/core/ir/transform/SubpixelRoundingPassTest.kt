package alanna.core.ir.transform

import alanna.core.ir.knownValue
import alanna.core.ir.IrValue
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource

class SubpixelRoundingPassTest {

    /**
     * Checks that `roundToDp` uses deterministic half-up rounding for ONE_DP and HALF_DP.
     */
    @ParameterizedTest(name = "{0} dp at {1} -> {2} dp")
    @CsvSource(
        "15.49, ONE_DP, 15.0",
        "15.5, ONE_DP, 16.0",
        "14.5, ONE_DP, 15.0",
        "7.007331, ONE_DP, 7.0",
        "-0.001, ONE_DP, 0.0",
        "15.26, HALF_DP, 15.5",
        "15.24, HALF_DP, 15.0",
        "15.75, HALF_DP, 16.0"
    )
    fun `roundToDp uses deterministic half-up rounding for ONE_DP and HALF_DP`(
        rawDp: Float,
        granularity: RoundingGranularity,
        expectedDp: Float
    ) {
        assertEquals(expectedDp, rawDp.roundToDp(granularity.stepDp))
    }

    /**
     * Checks that `roundSubpixels` rounds container spacing, padding, fixed bounds, and cornerRadius immutably.
     */
    @Test
    fun `roundSubpixels rounds container spacing, padding, fixed bounds, and cornerRadius immutably`() {
        val rawTree = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(11.6f)),
            padding = IrValue.Known(PaddingValues(topDp = 15.9f, startDp = 19.4f, bottomDp = 16.2f, endDp = 19.5f)),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(374.823f)),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            style = StyleProperties(
                cornerRadius = IrValue.Known(CornerRadius(
                    topStartDp = IrValue.Known(9.7f),
                    topEndDp = IrValue.Known(3.4f),
                    bottomEndDp = IrValue.Known(0f),
                    bottomStartDp = IrValue.Known(12.6f)
                )),
                elevationDp = IrValue.Known(3.6f)
            ),
            children = listOf(
                LeafNode(
                    kind = LeafKind.ICON,
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(1.328038f)),
                        vertical = IrValue.Known(SizingRule.FIXED(7.007331f))
                    )
                ),
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(15.5f), // fontSizeSp is preserved as typography
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))),
                        vertical = IrValue.Known(SizingRule.HUG)
                    )
                )
            )
        )

        val normalized = rawTree.roundSubpixels(RoundingGranularity.ONE_DP)

        assertNotSame(rawTree, normalized)
        val container = assertIs<ContainerNode>(normalized)
        assertEquals(Spacing.Uniform(12f), container.spacing.knownValue())
        assertEquals(PaddingValues(topDp = 16f, startDp = 19f, bottomDp = 16f, endDp = 20f), container.padding.knownValue())
        assertEquals(SizingRule.FIXED(375f), container.constraints.horizontal.knownValue())
        assertEquals(SizingRule.HUG, container.constraints.vertical.knownValue())
        assertEquals(
            CornerRadius(topStartDp = IrValue.Known(10f), topEndDp = IrValue.Known(3f), bottomEndDp = IrValue.Known(0f), bottomStartDp = IrValue.Known(13f)),
            container.style.cornerRadius.knownValue()
        )
        assertEquals(4f, container.style.elevationDp.knownValue())

        val icon = assertIs<LeafNode>(container.children[0])
        assertEquals(SizingRule.FIXED(1f), icon.constraints.horizontal.knownValue())
        assertEquals(SizingRule.FIXED(7f), icon.constraints.vertical.knownValue())

        val text = assertIs<TextNode>(container.children[1])
        assertEquals(IrValue.Known(15.5f), text.fontSizeSp)

        // Verify original tree remained unchanged
        assertEquals(Spacing.Uniform(11.6f), rawTree.spacing.knownValue())
    }

    /**
     * Checks that `roundToDp` throws IllegalArgumentException for non-finite values or non-positive step increments.
     */
    @ParameterizedTest(name = "value={0}, step={1} throws IllegalArgumentException")
    @MethodSource("invalidRoundToDpInputs")
    fun `roundToDp throws IllegalArgumentException for non-finite values or non-positive step increments`(
        valueDp: Float,
        stepDp: Float
    ) {
        assertFailsWith<IllegalArgumentException> { valueDp.roundToDp(stepDp) }
    }

    /**
     * Checks that `roundSubpixels` preserves half-dp hairline precision on thin borders under 2 dp.
     */
    @ParameterizedTest(name = "border width {0} dp under ONE_DP -> {1} dp")
    @CsvSource(
        "0.4, 0.5",
        "1.48, 1.5",
        "2.0, 2.0",
        "2.4, 2.0"
    )
    fun `roundSubpixels preserves half-dp hairline precision on thin borders under 2 dp`(
        widthDp: Float,
        expectedWidthDp: Float
    ) {
        val leaf = LeafNode(
            style = StyleProperties(
                border = IrValue.Known(BorderStroke(widthDp = widthDp, color = ColorValue.Literal("#FF000000")))
            )
        )

        val rounded = assertIs<LeafNode>(leaf.roundSubpixels(RoundingGranularity.ONE_DP))
        val border = checkNotNull(rounded.style.border.knownValue()) { "Expected border stroke after rounding" }
        assertEquals(expectedWidthDp, border.widthDp.knownValue())
    }

    /**
     * Checks that `roundSubpixels` handles Variable spacing and ChoiceNode branches recursively.
     */
    @Test
    fun `roundSubpixels handles Variable spacing and ChoiceNode branches recursively`() {
        val container = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Variable(listOf(7.8f, 15.6f, 23.4f)))
        )
        val choice = ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(container)))
        )

        val rounded = assertIs<ChoiceNode>(choice.roundSubpixels(RoundingGranularity.ONE_DP))
        val branchContainer = assertIs<ContainerNode>(rounded.branches[0].nodes.single())
        assertEquals(Spacing.Variable(listOf(8f, 16f, 23f)), branchContainer.spacing.knownValue())
    }

    /**
     * Checks that `roundSubpixels` preserves half-dp steps across containers, fixed bounds, and thick borders in HALF_DP mode.
     */
    @Test
    fun `roundSubpixels preserves half-dp steps across containers, fixed bounds, and thick borders in HALF_DP mode`() {
        val container = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(12.4f)),
            padding = IrValue.Known(PaddingValues.all(15.7f)),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(48.3f)),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            style = StyleProperties(
                cornerRadius = IrValue.Known(CornerRadius.all(5.6f)),
                border = IrValue.Known(BorderStroke(widthDp = 2.4f, color = ColorValue.Literal("#FF000000")))
            )
        )

        val rounded = assertIs<ContainerNode>(container.roundSubpixels(RoundingGranularity.HALF_DP))
        assertEquals(Spacing.Uniform(12.5f), rounded.spacing.knownValue())
        assertEquals(PaddingValues.all(15.5f), rounded.padding.knownValue())
        assertEquals(SizingRule.FIXED(48.5f), rounded.constraints.horizontal.knownValue())
        assertEquals(CornerRadius.all(5.5f), rounded.style.cornerRadius.knownValue())
        assertEquals(2.5f, checkNotNull(rounded.style.border.knownValue()).widthDp.knownValue())
    }

    /**
     * Checks that `roundSubpixels` rounds LayoutOffset coordinates immutably, including negative offsets.
     */
    @Test
    fun `roundSubpixels rounds LayoutOffset coordinates immutably`() {
        val leaf = LeafNode(
            kind = LeafKind.ICON,
            constraints = SizingConstraints(
                offset = IrValue.Known(
                    LayoutOffset(
                        x = IrValue.Known(DimensionValue.Literal(11.6f)),
                        y = IrValue.Known(DimensionValue.Literal(-3.7f))
                    )
                )
            )
        )

        val rounded = assertIs<LeafNode>(leaf.roundSubpixels(RoundingGranularity.ONE_DP))
        assertEquals(
            LayoutOffset(
                x = IrValue.Known(DimensionValue.Literal(12f)),
                y = IrValue.Known(DimensionValue.Literal(-4f))
            ),
            rounded.constraints.offset.knownValue()
        )
    }

    companion object {
        /**
         * Provides invalid rounding inputs and step sizes.
         */
        @JvmStatic
        fun invalidRoundToDpInputs(): List<Arguments> = listOf(
            Arguments.of(Float.NaN, 1.0f),
            Arguments.of(Float.POSITIVE_INFINITY, 1.0f),
            Arguments.of(Float.NEGATIVE_INFINITY, 1.0f),
            Arguments.of(12.34f, 0f),
            Arguments.of(12.34f, -0.5f),
            Arguments.of(12.34f, Float.NaN)
        )
    }
}
