package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutWeight
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.knownOrUnknown
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaCounterAxisAlign
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaLayoutAlign
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutSizing
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPrimaryAxisAlign
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaVectorNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

/**
 * Isolated unit tests for [FigmaConstraintNormalizer].
 */
class FigmaConstraintNormalizerTest {

    /**
     * Checks that `normalizeConstraints` resolves explicit layoutSizing rules.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("explicitSizingCases")
    fun `normalizeConstraints resolves explicit layoutSizing rules`(
        @Suppress("UNUSED_PARAMETER") scenario: String,
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        expected: SizingConstraints
    ) {
        assertEquals(expected, FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode))
    }

    /**
     * Checks that `normalizeConstraints` maps legacy layoutGrow and STRETCH according to parent layoutMode.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("legacySizingCases")
    fun `normalizeConstraints maps legacy layoutGrow and STRETCH according to parent layoutMode`(
        @Suppress("UNUSED_PARAMETER") scenario: String,
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        expected: SizingConstraints
    ) {
        assertEquals(expected, FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode))
    }

    /**
     * Checks that `normalizeConstraints` falls back by node type when explicit sizing is omitted.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("omittedSizingFallbackCases")
    fun `normalizeConstraints leaves sizing unknown when only bounds are available`(
        @Suppress("UNUSED_PARAMETER") scenario: String,
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        expected: SizingConstraints
    ) {
        assertEquals(expected, FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode))
    }

    /**
     * Checks that `normalizeAlignment` maps Figma primary and counter axis alignment tokens, and reads a
     * missing axis on an Auto Layout frame as Figma's default `MIN`.
     */
    @ParameterizedTest(name = "primary={0}, counter={1} -> {2}/{3}")
    @CsvSource(
        "NULL, NULL, START, START",
        "NULL, CENTER, START, CENTER",
        "MIN, CENTER, START, CENTER",
        "CENTER, MAX, CENTER, END",
        "MAX, MIN, END, START",
        "SPACE_BETWEEN, CENTER, SPACE_BETWEEN, CENTER",
        nullValues = ["NULL"]
    )
    fun `normalizeAlignment maps Figma primary and counter axis alignment tokens`(
        primaryToken: FigmaPrimaryAxisAlign?,
        counterToken: FigmaCounterAxisAlign?,
        expectedPrimary: PrimaryAlignment?,
        expectedCounter: CounterAlignment?
    ) {
        assertEquals(
            Alignment(primary = expectedPrimary.knownOrUnknown(), counter = expectedCounter.knownOrUnknown()),
            FigmaConstraintNormalizer.normalizeAlignment(primaryToken, counterToken)
        )
    }

    companion object {
        /**
         * Provides explicit Figma axis sizing cases.
         */
        @JvmStatic
        fun explicitSizingCases(): List<Arguments> = listOf(
            Arguments.of(
                "FILL and HUG in VERTICAL parent",
                FigmaFrameNode(
                    id = "1:10",
                    name = "Card",
                    layoutMode = FigmaLayoutMode.VERTICAL,
                    layoutSizingHorizontal = FigmaLayoutSizing.FILL,
                    layoutSizingVertical = FigmaLayoutSizing.HUG,
                    absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 320f, height = 140f)
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.HUG))
            ),
            Arguments.of(
                "FIXED dimensions from boundingBox",
                FigmaFrameNode(
                    id = "1:11",
                    name = "FixedCard",
                    layoutMode = FigmaLayoutMode.VERTICAL,
                    layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
                    layoutSizingVertical = FigmaLayoutSizing.FIXED,
                    absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 320f, height = 140f)
                ),
                null,
                SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(320f)), vertical = IrValue.Known(SizingRule.FIXED(140f)))
            ),
            Arguments.of(
                "FIXED without bounds retains an unknown measure",
                FigmaFrameNode(
                    id = "1:50",
                    name = "MissingBoundsFixed",
                    layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
                    layoutSizingVertical = FigmaLayoutSizing.FIXED,
                    absoluteBoundingBox = null
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FIXED(IrValue.Unknown("Figma fixed dimension is missing"))),
                    vertical = IrValue.Known(SizingRule.FIXED(IrValue.Unknown("Figma fixed dimension is missing")))
                )
            ),
            Arguments.of(
                "FILL preserves layoutGrow weight on primary axis",
                FigmaFrameNode(
                    id = "1:40",
                    name = "WeightedModern",
                    layoutSizingHorizontal = FigmaLayoutSizing.FILL,
                    layoutSizingVertical = FigmaLayoutSizing.HUG,
                    layoutGrow = 2.0f
                ),
                FigmaLayoutMode.HORIZONTAL,
                SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.HUG),
                    weight = IrValue.Known(LayoutWeight(IrValue.Known(2.0f), IrValue.Known(true)))
                )
            ),
            Arguments.of(
                "INSTANCE supports explicit HUG and FIXED rules",
                FigmaInstanceNode(
                    id = "1:60",
                    name = "ChipInstance",
                    layoutSizingHorizontal = FigmaLayoutSizing.HUG,
                    layoutSizingVertical = FigmaLayoutSizing.FIXED,
                    absoluteBoundingBox = FigmaBoundingBox(width = 90f, height = 32f)
                ),
                FigmaLayoutMode.HORIZONTAL,
                SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(SizingRule.FIXED(32f)))
            )
        )

        /**
         * Provides legacy Figma sizing cases for both parent axes.
         */
        @JvmStatic
        fun legacySizingCases(): List<Arguments> = listOf(
            Arguments.of(
                "HORIZONTAL parent maps layoutGrow and STRETCH to FILL",
                FigmaFrameNode(
                    id = "1:11",
                    name = "LegacyRowChild",
                    layoutGrow = 1f,
                    layoutAlign = FigmaLayoutAlign.STRETCH,
                    absoluteBoundingBox = FigmaBoundingBox(width = 100f, height = 48f)
                ),
                FigmaLayoutMode.HORIZONTAL,
                SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FILL()),
                    vertical = IrValue.Known(SizingRule.FILL()),
                    weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
                )
            ),
            Arguments.of(
                "VERTICAL parent maps layoutGrow to FILL height and keeps width unknown",
                FigmaFrameNode(
                    id = "1:12",
                    name = "LegacyColumnChild",
                    layoutGrow = 1f,
                    layoutAlign = FigmaLayoutAlign.INHERIT,
                    absoluteBoundingBox = FigmaBoundingBox(width = 200f, height = 80f)
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(
                    horizontal = IrValue.Unknown("Figma sizing rule could not be established"),
                    vertical = IrValue.Known(SizingRule.FILL()),
                    weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
                )
            ),
            Arguments.of(
                "VERTICAL parent maps STRETCH to FILL width and FIXED height",
                FigmaFrameNode(
                    id = "1:13",
                    name = "LegacyStretchedColumnChild",
                    layoutGrow = 0f,
                    layoutAlign = FigmaLayoutAlign.STRETCH,
                    absoluteBoundingBox = FigmaBoundingBox(width = 200f, height = 80f)
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.FIXED(80f)))
            ),
            Arguments.of(
                "VERTICAL parent preserves weighted layoutGrow",
                FigmaFrameNode(
                    id = "1:41",
                    name = "WeightedLegacy",
                    layoutGrow = 2.5f,
                    absoluteBoundingBox = FigmaBoundingBox(width = 120f, height = 40f)
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(
                    horizontal = IrValue.Unknown("Figma sizing rule could not be established"),
                    vertical = IrValue.Known(SizingRule.FILL()),
                    weight = IrValue.Known(LayoutWeight(IrValue.Known(2.5f), IrValue.Known(true)))
                )
            ),
            Arguments.of(
                "STACK parent ignores legacy layoutGrow and STRETCH",
                FigmaFrameNode(
                    id = "1:51",
                    name = "StackChild",
                    layoutGrow = 1f,
                    layoutAlign = FigmaLayoutAlign.STRETCH,
                    absoluteBoundingBox = FigmaBoundingBox(width = 180f, height = 64f)
                ),
                null,
                SizingConstraints(horizontal = IrValue.Unknown("Figma sizing rule could not be established"), vertical = IrValue.Unknown("Figma sizing rule could not be established"))
            )
        )

        /**
         * Provides sizing fallback cases for Figma nodes with no explicit rule.
         */
        @JvmStatic
        fun omittedSizingFallbackCases(): List<Arguments> = listOf(
            Arguments.of(
                "non-AutoLayout FRAME bounds do not establish sizing",
                FigmaFrameNode(
                    id = "1:21",
                    name = "AbsoluteBox",
                    layoutMode = null,
                    absoluteBoundingBox = FigmaBoundingBox(width = 375f, height = 812f)
                ),
                null,
                SizingConstraints(horizontal = IrValue.Unknown("Figma sizing rule could not be established"), vertical = IrValue.Unknown("Figma sizing rule could not be established"))
            ),
            Arguments.of(
                "INSTANCE bounds without sizing leave both axes unknown",
                FigmaInstanceNode(
                    id = "1:22",
                    name = "UnconstrainedInstance",
                    absoluteBoundingBox = FigmaBoundingBox(width = 90f, height = 32f)
                ),
                FigmaLayoutMode.HORIZONTAL,
                SizingConstraints(horizontal = IrValue.Unknown("Figma sizing rule could not be established"), vertical = IrValue.Unknown("Figma sizing rule could not be established"))
            ),
            Arguments.of(
                "VECTOR bounds do not establish a sizing policy",
                FigmaVectorNode(
                    id = "1:20",
                    name = "BatteryCap",
                    type = "VECTOR",
                    absoluteBoundingBox = FigmaBoundingBox(width = 1.328038f, height = 4f)
                ),
                null,
                SizingConstraints(horizontal = IrValue.Unknown("Figma sizing rule could not be established"), vertical = IrValue.Unknown("Figma sizing rule could not be established"))
            ),
            Arguments.of(
                "TEXT bounds do not establish HUG",
                FigmaTextNode(
                    id = "1:30",
                    name = "Subtitle",
                    characters = "Hello",
                    absoluteBoundingBox = FigmaBoundingBox(width = 64f, height = 20f)
                ),
                FigmaLayoutMode.VERTICAL,
                SizingConstraints(horizontal = IrValue.Unknown("Figma sizing rule could not be established"), vertical = IrValue.Unknown("Figma sizing rule could not be established"))
            )
        )
    }

    /**
     * Checks that a node without Auto Layout and without alignment fields has no alignment.
     */
    @Test
    fun `normalizeAlignment leaves missing axes absent without Auto Layout`() {
        assertEquals(
            Alignment(IrValue.Absent, IrValue.Absent),
            FigmaConstraintNormalizer.normalizeAlignment(null, null, hasLayout = false)
        )
    }
}
