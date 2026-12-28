package alanna.core.ir.transform

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [PreDiffWarning] and [collectSuggestedTokenWarnings], verifying pure IR-tree
 * warning collection across spacing, padding, sizing constraints, offsets, and nested control flow.
 */
class PreDiffWarningTest {

    /**
     * Checks that suggested dimension tokens are collected from every dimension-bearing IR field.
     */
    @ParameterizedTest(name = "collects suggested token from {0}")
    @MethodSource("suggestedTokenLocations")
    fun `collectSuggestedTokenWarnings finds suggested tokens across IR properties`(
        scenario: String,
        node: LayoutNode,
        expected: PreDiffWarning.SuggestedDimensionToken
    ) {
        val warnings = node.collectSuggestedTokenWarnings()

        assertEquals(listOf(expected), warnings)
    }

    /**
     * Checks that uniform padding referencing the same suggested token across all four edges
     * emits only a single deduplicated warning for that node.
     */
    @Test
    fun `collectSuggestedTokenWarnings deduplicates identical tokens across padding edges on one node`() {
        val location = SourceLocation("Screen.kt", 12, 5)
        val mediumToken = IrValue.Known(DimensionValue.TokenRef(name = "medium", suggestedDp = 16f))
        val uniformPadding = PaddingEdge.entries.fold(PaddingValues()) { acc, edge ->
            acc.withContribution(edge, mediumToken)
        }
        val container = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(uniformPadding),
            sourceLocation = location
        )

        val warnings = container.collectSuggestedTokenWarnings()

        assertEquals(
            listOf(PreDiffWarning.SuggestedDimensionToken("medium", 16f, location)),
            warnings
        )
    }

    /**
     * Checks that resolved tokens and tokens without a suggestedDp approximation do not emit warnings.
     */
    @Test
    fun `collectSuggestedTokenWarnings ignores resolved tokens and tokens without suggestions`() {
        val resolvedToken = DimensionValue.TokenRef(
            name = "medium",
            resolvedDp = IrValue.Known(16f),
            suggestedDp = 16f
        )
        val unknownToken = DimensionValue.TokenRef(
            name = "customGap",
            resolvedDp = IrValue.Unknown(),
            suggestedDp = null
        )
        val container = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Token(resolvedToken)),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(IrValue.Known(unknownToken)))
            )
        )

        assertTrue(container.collectSuggestedTokenWarnings().isEmpty())
    }

    /**
     * Checks that suggested tokens nested inside ContainerNode children, ChoiceNode branches,
     * and RepeatNode templates are all collected in document order.
     */
    @Test
    fun `collectSuggestedTokenWarnings traverses nested children, choice branches, and repeat templates`() {
        val choiceLoc = SourceLocation("Screen.kt", 20, 9)
        val repeatLoc = SourceLocation("Screen.kt", 30, 9)
        val choiceChild = LeafNode(
            kind = LeafKind.ICON,
            sourceLocation = choiceLoc,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(IrValue.Known(DimensionValue.TokenRef("small", suggestedDp = 8f))))
            )
        )
        val repeatChild = TextNode(
            text = "Item",
            fontSizeSp = IrValue.Known(14f),
            sourceLocation = repeatLoc,
            constraints = SizingConstraints(
                offset = IrValue.Known(
                    LayoutOffset(
                        x = IrValue.Known(DimensionValue.TokenRef("large", suggestedDp = 24f)),
                        y = IrValue.Known(DimensionValue.Literal(0f))
                    )
                )
            )
        )
        val root = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ChoiceNode(branches = listOf(ChoiceBranch(listOf(choiceChild)))),
                RepeatNode(nodes = listOf(repeatChild), count = IrValue.Known(3))
            )
        )

        val warnings = root.collectSuggestedTokenWarnings()

        assertEquals(
            listOf(
                PreDiffWarning.SuggestedDimensionToken("small", 8f, choiceLoc),
                PreDiffWarning.SuggestedDimensionToken("large", 24f, repeatLoc)
            ),
            warnings
        )
    }

    companion object {
        /**
         * Provides IR nodes hosting a suggested dimension token in each supported property position.
         */
        @JvmStatic
        fun suggestedTokenLocations(): List<Arguments> {
            val loc = SourceLocation("Screen.kt", 10, 5)
            val token = DimensionValue.TokenRef(name = "medium", suggestedDp = 16f)
            val expected = PreDiffWarning.SuggestedDimensionToken("medium", 16f, loc)

            return listOf(
                Arguments.of(
                    "Spacing.Token",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.VERTICAL),
                        spacing = IrValue.Known(Spacing.Token(token)),
                        sourceLocation = loc
                    ),
                    expected
                ),
                Arguments.of(
                    "Spacing.WithSpacers base token",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.VERTICAL),
                        spacing = IrValue.Known(Spacing.WithSpacers(IrValue.Known(Spacing.Token(token)), emptyList())),
                        sourceLocation = loc
                    ),
                    expected
                ),
                Arguments.of(
                    "scrollContentInsets padding",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.VERTICAL),
                        scroll = ScrollBehavior(IrValue.Known(PaddingValues().withContribution(PaddingEdge.TOP, IrValue.Known(token)))),
                        sourceLocation = loc
                    ),
                    expected
                ),
                Arguments.of(
                    "FlowLayout lineSpacing",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                        flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Token(token))),
                        sourceLocation = loc
                    ),
                    expected
                ),
                Arguments.of(
                    "SizingRule.FIXED horizontal",
                    LeafNode(
                        kind = LeafKind.GENERIC,
                        constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(IrValue.Known(token)))),
                        sourceLocation = loc
                    ),
                    expected
                ),
                Arguments.of(
                    "LayoutOffset y axis",
                    LeafNode(
                        kind = LeafKind.GENERIC,
                        constraints = SizingConstraints(
                            offset = IrValue.Known(LayoutOffset(x = IrValue.Known(DimensionValue.Literal(0f)), y = IrValue.Known(token)))
                        ),
                        sourceLocation = loc
                    ),
                    expected
                )
            )
        }
    }
}
