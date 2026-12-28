package alanna.core.ir.transform

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.SpacerContribution
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class SpacerDesugaringPassTest {

    /**
     * Checks that removing a known spacer preserves its measure and location when the base gap is unknown.
     */
    @Test
    fun `keeps a known spacer contribution alongside an unknown gap`() {
        val location = SourceLocation("Screen.kt", 10, 4)
        val gap = IrValue.Unknown("Runtime arrangement")
        val raw = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = gap,
            children = listOf(createText("A"), createFixedSpacer(LayoutDirection.VERTICAL, 8f, location), createText("B"))
        )

        val normalized = assertIs<ContainerNode>(raw.desugarSpacers())
        assertEquals(IrValue.Known(Spacing.WithSpacers(gap, listOf(listOf(SpacerContribution(8f, location))))),
            normalized.spacing)
    }

    /**
     * Checks that a spacer stays in the tree when its fixed measure is unknown.
     */
    @Test
    fun `retains an unreadable fixed spacer`() {
        val spacer = LeafNode(
            kind = LeafKind.SPACER,
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(IrValue.Unknown())))
        )
        val raw = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(createText("A"), spacer, createText("B")))

        assertEquals(raw, raw.desugarSpacers())
    }

    /**
     * Checks that the spacer pass keeps fixed spacers as children of lazy containers.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL", "VERTICAL")
    fun `keeps fixed spacers as children of lazy containers`(direction: LayoutDirection) {
        val spacer = LeafNode(
            kind = LeafKind.SPACER,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(8f)), vertical = IrValue.Known(SizingRule.FIXED(8f)))
        )
        val lazyList = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(spacer),
            scroll = ScrollBehavior(),
            role = ContainerRole.LAZY_LIST
        )

        assertEquals(lazyList, lazyList.desugarSpacers())
    }

    /**
     * Checks that the spacer pass desugars fixed spacers inside non-lazy scrollable containers.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL", "VERTICAL")
    fun `desugars fixed spacers inside non-lazy scrollable containers`(direction: LayoutDirection) {
        val loc = SourceLocation("ScrollScreen.kt", 14, 9)
        val scrollable = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createText("Top"),
                createFixedSpacer(direction, 16f, loc),
                createText("Bottom")
            ),
            scroll = ScrollBehavior(),
            role = ContainerRole.LAYOUT
        )

        val desugared = assertIs<ContainerNode>(scrollable.desugarSpacers())
        assertEquals(2, desugared.children.size)
        assertEquals(IrValue.Known(16f), desugared.spacing.knownValue()!!.gapDp(0))
        assertEquals(listOf(loc), desugared.spacingLocations)
    }

    /**
     * Checks that the spacer pass keeps fixed spacers as children of wrapping containers.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL", "VERTICAL")
    fun `keeps fixed spacers as children of wrapping containers`(direction: LayoutDirection) {
        val spacer = LeafNode(
            kind = LeafKind.SPACER,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(8f)), vertical = IrValue.Known(SizingRule.FIXED(8f)))
        )
        val flow = ContainerNode(direction = IrValue.Known(direction), children = listOf(spacer), flow = FlowLayout())

        assertEquals(flow, flow.desugarSpacers())
    }

    /**
     * Checks that the spacer pass keeps a weighted spacer even when its width is fixed.
     */
    @Test
    fun `keeps a weighted spacer even when its width is fixed`() {
        val spacer = LeafNode(
            kind = LeafKind.SPACER,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(8f)), weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
        )
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(spacer))

        assertEquals(row, row.desugarSpacers())
    }

    // =========================================================================
    // 1. Intermediate Spacers (Uniform Spacing & Document Order)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` converts uniform intermediate spacers to container spacing and removes them from children.
     */
    @ParameterizedTest(name = "direction={0}, axisDp={1} -> Uniform({1})")
    @CsvSource(
        "VERTICAL, 16.0",
        "HORIZONTAL, 12.0",
        "VERTICAL, 8.0"
    )
    fun `desugarSpacers converts uniform intermediate spacers to container spacing and removes them from children`(
        direction: LayoutDirection,
        axisDp: Float
    ) {
        // Arrange
        val loc1 = SourceLocation("Screen.kt", 10, 5)
        val loc2 = SourceLocation("Screen.kt", 12, 5)

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createText("Header"),
                createFixedSpacer(direction, axisDp, loc1),
                createText("Body"),
                createFixedSpacer(direction, axisDp, loc2),
                createText("Footer")
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        assertEquals(List(2) { IrValue.Known(axisDp) }, (0..1).map { desugared.spacing.knownValue()!!.gapDp(it) })
        assertEquals(listOf(loc1, loc2), desugared.spacingLocations)
        assertEquals(3, desugared.children.size)
        assertEquals(listOf("Header", "Body", "Footer"), desugared.children.map { (it as TextNode).text })
    }

    // =========================================================================
    // 2. Single Edge Spacers (Padding conversion across all 4 edges)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` converts edge spacers to synthetic edge padding and preserves source locations.
     */
    @ParameterizedTest(name = "direction={0}, isLeading={1}, expectedEdge={2}")
    @CsvSource(
        "VERTICAL, true, TOP",
        "VERTICAL, false, BOTTOM",
        "HORIZONTAL, true, START",
        "HORIZONTAL, false, END"
    )
    fun `desugarSpacers converts edge spacers to synthetic edge padding and preserves source locations`(
        direction: LayoutDirection,
        isLeading: Boolean,
        expectedEdge: PaddingEdge
    ) {
        // Arrange
        val spacerLocation = SourceLocation("EdgeScreen.kt", 25, 9)
        val spacerDp = 24.0f
        val spacer = createFixedSpacer(direction, spacerDp, spacerLocation)
        val content = createText("Content")

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = if (isLeading) listOf(spacer, content) else listOf(content, spacer)
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        assertEquals(1, desugared.children.size)
        assertEquals("Content", (desugared.children.first() as TextNode).text)

        val expectedPadding = when (expectedEdge) {
            PaddingEdge.TOP -> PaddingValues(topDp = spacerDp)
            PaddingEdge.BOTTOM -> PaddingValues(bottomDp = spacerDp)
            PaddingEdge.START -> PaddingValues(startDp = spacerDp)
            PaddingEdge.END -> PaddingValues(endDp = spacerDp)
        }
        assertEquals(expectedPadding, desugared.padding.knownValue())

        val edgeLocations = desugared.paddingLocations[expectedEdge]
        assertEquals(listOf(spacerLocation), edgeLocations)
    }

    // =========================================================================
    // 3. Multiple Consecutive Edge Spacers (Document Order & Accumulation)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` accumulates multiple consecutive edge spacers and preserves document order.
     */
    @ParameterizedTest(name = "direction={0}, isLeading={1}, expectedEdge={2}")
    @CsvSource(
        "VERTICAL, true, TOP",
        "VERTICAL, false, BOTTOM",
        "HORIZONTAL, true, START",
        "HORIZONTAL, false, END"
    )
    fun `desugarSpacers accumulates multiple consecutive edge spacers and preserves document order`(
        direction: LayoutDirection,
        isLeading: Boolean,
        expectedEdge: PaddingEdge
    ) {
        // Arrange
        val loc1 = SourceLocation("Screen.kt", 40, 5)
        val loc2 = SourceLocation("Screen.kt", 41, 5)
        val spacer1 = createFixedSpacer(direction, 16f, loc1)
        val spacer2 = createFixedSpacer(direction, 8f, loc2)
        val content = createText("Title")

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = if (isLeading) listOf(spacer1, spacer2, content) else listOf(content, spacer1, spacer2)
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        val expectedPadding = when (expectedEdge) {
            PaddingEdge.TOP -> PaddingValues(topDp = 24f)
            PaddingEdge.BOTTOM -> PaddingValues(bottomDp = 24f)
            PaddingEdge.START -> PaddingValues(startDp = 24f)
            PaddingEdge.END -> PaddingValues(endDp = 24f)
        }
        assertEquals(expectedPadding, desugared.padding.knownValue())
        // Verify document order is preserved (loc1 then loc2) even for trailing edge
        assertEquals(listOf(loc1, loc2), desugared.paddingLocations[expectedEdge])
        assertEquals(1, desugared.children.size)
    }

    // =========================================================================
    // 4. Accumulation with Existing Container Padding (All 4 edges)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` accumulates edge spacers on top of existing container padding.
     */
    @ParameterizedTest(name = "direction={0}, isLeading={1}, expectedEdge={2}")
    @CsvSource(
        "VERTICAL, true, TOP",
        "VERTICAL, false, BOTTOM",
        "HORIZONTAL, true, START",
        "HORIZONTAL, false, END"
    )
    fun `desugarSpacers accumulates edge spacers on top of existing container padding`(
        direction: LayoutDirection,
        isLeading: Boolean,
        expectedEdge: PaddingEdge
    ) {
        // Arrange: Base container padding: 10, 12, 14, 16
        val loc = SourceLocation("Screen.kt", 30, 5)
        val spacer = createFixedSpacer(direction, 20f, loc)
        val content = createText("Main")

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 12f, bottomDp = 14f, endDp = 16f)),
            children = if (isLeading) listOf(spacer, content) else listOf(content, spacer)
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert: 20dp added to the specific edge
        val expectedPadding = when (expectedEdge) {
            PaddingEdge.TOP -> PaddingValues(topDp = 30f, startDp = 12f, bottomDp = 14f, endDp = 16f)
            PaddingEdge.BOTTOM -> PaddingValues(topDp = 10f, startDp = 12f, bottomDp = 34f, endDp = 16f)
            PaddingEdge.START -> PaddingValues(topDp = 10f, startDp = 32f, bottomDp = 14f, endDp = 16f)
            PaddingEdge.END -> PaddingValues(topDp = 10f, startDp = 12f, bottomDp = 14f, endDp = 36f)
        }
        assertEquals(expectedPadding, desugared.padding.knownValue())
        assertEquals(listOf(loc), desugared.paddingLocations[expectedEdge])
    }

    // =========================================================================
    // 5. Simultaneous Leading AND Trailing Edge Spacers
    // =========================================================================

    /**
     * Checks that `desugarSpacers` converts both leading and trailing spacers simultaneously.
     */
    @ParameterizedTest(name = "direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL"
    )
    fun `desugarSpacers converts both leading and trailing spacers simultaneously`(
        direction: LayoutDirection
    ) {
        // Arrange
        val leadLoc = SourceLocation("Screen.kt", 1, 5)
        val trailLoc = SourceLocation("Screen.kt", 5, 5)
        val leadSpacer = createFixedSpacer(direction, 16f, leadLoc)
        val trailSpacer = createFixedSpacer(direction, 24f, trailLoc)

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(leadSpacer, createText("Center"), trailSpacer)
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        val (leadingEdge, trailingEdge) = when (direction) {
            LayoutDirection.VERTICAL -> PaddingEdge.TOP to PaddingEdge.BOTTOM
            LayoutDirection.HORIZONTAL -> PaddingEdge.START to PaddingEdge.END
            LayoutDirection.STACK -> null to null
        }
        val expectedPadding = when (direction) {
            LayoutDirection.VERTICAL -> PaddingValues(topDp = 16f, bottomDp = 24f)
            LayoutDirection.HORIZONTAL -> PaddingValues(startDp = 16f, endDp = 24f)
            LayoutDirection.STACK -> PaddingValues()
        }

        assertEquals(expectedPadding, desugared.padding.knownValue())
        assertEquals(listOf(leadLoc), desugared.paddingLocations[leadingEdge])
        assertEquals(listOf(trailLoc), desugared.paddingLocations[trailingEdge])
        assertEquals(1, desugared.children.size)
    }

    // =========================================================================
    // 6. Additive Spacing with Existing Arrangement (spacedBy + Spacer)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` adds spacer dimensions to existing container spacing.
     */
    @ParameterizedTest(name = "direction={0}, baseDp={1}, spacerDp={2}, isAllGaps={3}")
    @CsvSource(
        "VERTICAL, 8.0, 16.0, true",
        "VERTICAL, 8.0, 16.0, false",
        "HORIZONTAL, 12.0, 6.0, true",
        "HORIZONTAL, 12.0, 6.0, false"
    )
    fun `desugarSpacers adds spacer dimensions to existing container spacing`(
        direction: LayoutDirection,
        baseDp: Float,
        spacerDp: Float,
        isAllGaps: Boolean
    ) {
        // Arrange: Container already has an explicit Arrangement.spacedBy(baseDp)
        val loc1 = SourceLocation("Screen.kt", 11, 5)
        val loc2 = SourceLocation("Screen.kt", 13, 5)

        val children = if (isAllGaps) {
            listOf(
                createText("A"),
                createFixedSpacer(direction, spacerDp, loc1),
                createText("B"),
                createFixedSpacer(direction, spacerDp, loc2),
                createText("C")
            )
        } else {
            listOf(
                createText("A"),
                createFixedSpacer(direction, spacerDp, loc1),
                createText("B"),
                createText("C") // Gap without spacer -> retains baseDp
            )
        }

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            spacing = IrValue.Known(Spacing.Uniform(baseDp)),
            children = children
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        val withSpacer = IrValue.Known(2 * baseDp + spacerDp)
        val expected = listOf(withSpacer, if (isAllGaps) withSpacer else IrValue.Known(baseDp))
        val spacing = assertIs<Spacing.WithSpacers>(desugared.spacing.knownValue())
        assertEquals(expected, (0..1).map(spacing::gapDp))
        assertEquals(3, desugared.children.size)
    }

    // =========================================================================
    // 7. Varying Intermediate Spacers (Variable Spacing)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` converts varying intermediate spacers into Spacing Variable.
     */
    @ParameterizedTest(name = "direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL"
    )
    fun `desugarSpacers converts varying intermediate spacers into Spacing Variable`(
        direction: LayoutDirection
    ) {
        // Arrange
        val loc1 = SourceLocation("Screen.kt", 50, 5)
        val loc2 = SourceLocation("Screen.kt", 52, 5)

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createText("Section 1"),
                createFixedSpacer(direction, 8f, loc1),
                createText("Section 2"),
                createFixedSpacer(direction, 24f, loc2),
                createText("Section 3")
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        val variableSpacing = assertIs<Spacing.WithSpacers>(desugared.spacing.knownValue())
        assertEquals(listOf(IrValue.Known(8f), IrValue.Known(24f)), (0..1).map(variableSpacing::gapDp))
        assertEquals(listOf(loc1, loc2), desugared.spacingLocations)
        assertEquals(3, desugared.children.size)
    }

    // =========================================================================
    // 8. Consecutive Spacers in Same Intermediate Gap
    // =========================================================================

    /**
     * Checks that `desugarSpacers` sums multiple consecutive spacers in the same intermediate gap.
     */
    @ParameterizedTest(name = "direction={0}, s1={1}, s2={2} -> Uniform({3})")
    @CsvSource(
        "VERTICAL, 8.0, 8.0, 16.0",
        "HORIZONTAL, 6.0, 10.0, 16.0",
        "VERTICAL, 4.0, 12.0, 16.0"
    )
    fun `desugarSpacers sums multiple consecutive spacers in the same intermediate gap`(
        direction: LayoutDirection,
        s1: Float,
        s2: Float,
        expectedTotal: Float
    ) {
        // Arrange
        val loc1 = SourceLocation("Screen.kt", 60, 5)
        val loc2 = SourceLocation("Screen.kt", 61, 5)

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createText("Alpha"),
                createFixedSpacer(direction, s1, loc1),
                createFixedSpacer(direction, s2, loc2),
                createText("Beta")
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        assertEquals(IrValue.Known(expectedTotal), desugared.spacing.knownValue()!!.gapDp(0))
        assertEquals(listOf(loc1, loc2), desugared.spacingLocations)
        assertEquals(2, desugared.children.size)
    }

    // =========================================================================
    // 9. Flexible Weight Spacers (Preservation)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` preserves flexible weight spacers as LeafNodes in children.
     */
    @ParameterizedTest(name = "direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL"
    )
    fun `desugarSpacers preserves flexible weight spacers as LeafNodes in children`(
        direction: LayoutDirection
    ) {
        // Arrange
        val flexSpacer = LeafNode(
            kind = LeafKind.SPACER,
            name = "Spacer",
            sourceLocation = SourceLocation("FlexScreen.kt", 15, 9),
            constraints = when (direction) {
                LayoutDirection.VERTICAL -> SizingConstraints(vertical = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))))
                LayoutDirection.HORIZONTAL -> SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))))
                LayoutDirection.STACK -> SizingConstraints()
            }
        )

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createText("Top Bar"),
                flexSpacer,
                createText("Bottom Button")
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        assertEquals(Spacing.Uniform(0f), desugared.spacing.knownValue())
        assertEquals(3, desugared.children.size)
        val preservedSpacer = assertIs<LeafNode>(desugared.children[1])
        assertEquals(LeafKind.SPACER, preservedSpacer.kind)
        when (direction) {
            LayoutDirection.VERTICAL -> assertEquals(SizingRule.FILL(fraction = IrValue.Known(1f)), preservedSpacer.constraints.vertical.knownValue())
            LayoutDirection.HORIZONTAL -> assertEquals(SizingRule.FILL(fraction = IrValue.Known(1f)), preservedSpacer.constraints.horizontal.knownValue())
            LayoutDirection.STACK -> Unit
        }
    }

    // =========================================================================
    // 10. Cross-Axis Fixed Spacers (Isolation)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` ignores fixed spacer dimensions on the cross axis and preserves them.
     */
    @ParameterizedTest(name = "direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL"
    )
    fun `desugarSpacers ignores fixed spacer dimensions on the cross axis and preserves them`(
        direction: LayoutDirection
    ) {
        // Arrange: In Column, spacer with fixed width but HUG height is on the cross-axis
        val crossSpacer = LeafNode(
            kind = LeafKind.SPACER,
            name = "Spacer",
            constraints = when (direction) {
                LayoutDirection.VERTICAL -> SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FIXED(100f)),
                    vertical = IrValue.Known(SizingRule.HUG)
                )
                LayoutDirection.HORIZONTAL -> SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.HUG),
                    vertical = IrValue.Known(SizingRule.FIXED(100f))
                )
                LayoutDirection.STACK -> SizingConstraints()
            }
        )

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(createText("A"), crossSpacer, createText("B"))
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert: Cross-axis spacer is not desugared into primary spacing
        assertEquals(Spacing.Uniform(0f), desugared.spacing.knownValue())
        assertEquals(3, desugared.children.size)
        assertTrue(desugared.spacingLocations.isEmpty())
    }

    // =========================================================================
    // 11. Box (STACK) & Container with Only Spacers
    // =========================================================================

    /**
     * Checks that `desugarSpacers` preserves spacers inside Box with STACK direction.
     */
    @Test
    fun `desugarSpacers preserves spacers inside Box with STACK direction`() {
        // Arrange
        val boxSpacer = createFixedSpacer(LayoutDirection.VERTICAL, 24f, SourceLocation("Box.kt", 5, 5))
        val rawBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(boxSpacer, createText("Overlay"))
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawBox.desugarSpacers())

        // Assert
        assertEquals(2, desugared.children.size)
        val preserved = assertIs<LeafNode>(desugared.children[0])
        assertEquals(LeafKind.SPACER, preserved.kind)
        assertEquals(Spacing.Uniform(0f), desugared.spacing.knownValue())
    }

    /**
     * Checks that `desugarSpacers` converts container with only spacers entirely into leading padding.
     */
    @ParameterizedTest(name = "direction={0}, expectedEdge={1}")
    @CsvSource(
        "VERTICAL, TOP",
        "HORIZONTAL, START"
    )
    fun `desugarSpacers converts container with only spacers entirely into leading padding`(
        direction: LayoutDirection,
        expectedEdge: PaddingEdge
    ) {
        // Arrange
        val loc1 = SourceLocation("EmptyScreen.kt", 2, 5)
        val loc2 = SourceLocation("EmptyScreen.kt", 3, 5)

        val rawContainer = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(
                createFixedSpacer(direction, 10f, loc1),
                createFixedSpacer(direction, 15f, loc2)
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(rawContainer.desugarSpacers())

        // Assert
        val expectedPadding = when (expectedEdge) {
            PaddingEdge.TOP -> PaddingValues(topDp = 25f)
            PaddingEdge.START -> PaddingValues(startDp = 25f)
            else -> PaddingValues()
        }
        assertEquals(expectedPadding, desugared.padding.knownValue())
        assertEquals(listOf(loc1, loc2), desugared.paddingLocations[expectedEdge])
        assertTrue(desugared.children.isEmpty())
    }

    // =========================================================================
    // 12. No-Op / Identity Invariant (Trees without Spacers)
    // =========================================================================

    /**
     * Checks that `desugarSpacers` preserves containers without spacers as identity invariant.
     */
    @ParameterizedTest(name = "direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL",
        "STACK"
    )
    fun `desugarSpacers preserves containers without spacers as identity invariant`(
        direction: LayoutDirection
    ) {
        // Arrange
        val cleanContainer = ContainerNode(
            direction = IrValue.Known(direction),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            padding = IrValue.Known(PaddingValues.all(16f)),
            children = listOf(createText("First"), createText("Second"))
        )

        // Act
        val desugared = assertIs<ContainerNode>(cleanContainer.desugarSpacers())

        // Assert
        assertEquals(cleanContainer.spacing.knownValue(), desugared.spacing.knownValue())
        assertEquals(cleanContainer.padding.knownValue(), desugared.padding.knownValue())
        assertEquals(2, desugared.children.size)
        assertTrue(desugared.spacingLocations.isEmpty())
        assertTrue(desugared.paddingLocations.isEmpty())
    }

    /**
     * Checks that `desugarSpacers` returns non-container leaf and text nodes as identity.
     */
    @Test
    fun `desugarSpacers returns non-container leaf and text nodes as identity`() {
        // Arrange
        val textNode = createText("Standalone Text")
        val iconNode = LeafNode(kind = LeafKind.ICON, name = "Icon")

        // Act & Assert
        assertEquals(textNode, textNode.desugarSpacers())
        assertEquals(iconNode, iconNode.desugarSpacers())
    }

    // =========================================================================
    // 13. Recursive Nested Containers & Immutability
    // =========================================================================

    /**
     * Checks that `desugarSpacers` recursively transforms nested containers and choice branches immutably.
     */
    @Test
    fun `desugarSpacers recursively transforms nested containers and choice branches immutably`() {
        // Arrange
        val nestedSpacerLoc = SourceLocation("Nested.kt", 8, 9)
        val innerRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(
                createText("Left"),
                createFixedSpacer(LayoutDirection.HORIZONTAL, 14f, nestedSpacerLoc),
                createText("Right")
            )
        )

        val choiceBranch = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                createFixedSpacer(LayoutDirection.VERTICAL, 18f, SourceLocation("Nested.kt", 20, 9)),
                createText("Branch Item")
            )
        )

        val outerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                innerRow,
                ChoiceNode(branches = listOf(ChoiceBranch(listOf(choiceBranch))))
            )
        )

        // Act
        val desugared = assertIs<ContainerNode>(outerColumn.desugarSpacers())

        // Assert
        assertNotSame(outerColumn, desugared)

        val desugaredRow = assertIs<ContainerNode>(desugared.children[0])
        assertEquals(IrValue.Known(14f), desugaredRow.spacing.knownValue()!!.gapDp(0))
        assertEquals(listOf(nestedSpacerLoc), desugaredRow.spacingLocations)
        assertEquals(2, desugaredRow.children.size)

        val desugaredChoice = assertIs<ChoiceNode>(desugared.children[1])
        val desugaredBranch = assertIs<ContainerNode>(desugaredChoice.branches[0].nodes.single())
        assertEquals(18f, desugaredBranch.padding.knownValue()!!.topDp)
        assertEquals(1, desugaredBranch.children.size)

        // Verify original tree was untouched
        assertEquals(3, (outerColumn.children[0] as ContainerNode).children.size)
    }

    /**
     * Checks that `desugarSpacers` preserves the repetition boundary and does not leak template spacers to parent containers.
     */
    @Test
    fun `desugarSpacers preserves RepeatNode boundary without leaking spacers to parent container`() {
        val spacerInsideLoop = createFixedSpacer(LayoutDirection.VERTICAL, 16f)
        val textInsideLoop = createText("Repeated Item")
        val repeatNode = RepeatNode(
            nodes = listOf(spacerInsideLoop, textInsideLoop),
            count = IrValue.Known(3)
        )
        val outerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(repeatNode, createText("Footer"))
        )

        val desugared = assertIs<ContainerNode>(outerColumn.desugarSpacers())
        assertEquals(IrValue.Known(Spacing.Uniform(0f)), desugared.spacing)
        val desugaredRepeat = assertIs<RepeatNode>(desugared.children[0])
        assertEquals(2, desugaredRepeat.nodes.size)
    }

    /**
     * An empty, unpainted weighted box in a row, such as an empty top-bar slot, becomes a weighted spacer.
     */
    @Test
    fun `turns an empty unpainted weighted box into a spacer`() {
        val location = SourceLocation("TopBar.kt", 12, 9)
        val weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
        val emptySlot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            sourceLocation = location,
            constraints = SizingConstraints(weight = weight)
        )
        val raw = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(emptySlot, createText("Done"))
        )

        val spacer = assertIs<LeafNode>(assertIs<ContainerNode>(raw.desugarSpacers()).children.first())

        assertEquals(LeafNode(kind = LeafKind.SPACER, name = "Spacer", sourceLocation = location,
            constraints = SizingConstraints(weight = weight)), spacer)
    }

    /**
     * Boxes that draw something, have content or carry padding remain containers.
     */
    @ParameterizedTest(name = "keeps box with {0}")
    @CsvSource("background", "child", "padding")
    fun `keeps boxes that draw or hold content`(feature: String) {
        val box = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            style = if (feature == "background") StyleProperties(
                background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF0000")))
            ) else StyleProperties(),
            children = if (feature == "child") listOf(createText("Label")) else emptyList(),
            padding = IrValue.Known(PaddingValues(startDp = if (feature == "padding") 8f else 0f))
        )
        val raw = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(box, createText("Done"))
        )

        val first = assertIs<ContainerNode>(raw.desugarSpacers()).children.first()

        assertIs<ContainerNode>(first)
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun createText(text: String): TextNode = TextNode(
        text = text,
        fontSizeSp = IrValue.Known(14f)
    )

    /**
     * Builds a spacer with a fixed size along [direction]. A `STACK` spacer is fixed on both axes.
     */
    private fun createFixedSpacer(
        direction: LayoutDirection,
        valueDp: Float,
        location: SourceLocation? = null
    ): LeafNode = LeafNode(
        kind = LeafKind.SPACER,
        name = "Spacer",
        sourceLocation = location,
        constraints = when (direction) {
            LayoutDirection.VERTICAL -> SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(valueDp)))
            LayoutDirection.HORIZONTAL -> SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(valueDp)))
            LayoutDirection.STACK -> SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(valueDp)),
                vertical = IrValue.Known(SizingRule.FIXED(valueDp))
            )
        }
    )
}
