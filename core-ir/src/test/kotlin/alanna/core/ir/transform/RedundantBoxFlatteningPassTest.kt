package alanna.core.ir.transform

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class RedundantBoxFlatteningPassTest {

    /**
     * Preserves the bottom-bar role through copies and onto the child of a removed Box.
     */
    @Test
    fun `transfers the bottom bar role onto the replacement for a redundant box`() {
        val panel = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), id = "panel")
        val box = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), children = listOf(panel))
        val hints = ComposeMatchHintsBuilder()
        hints.markBottomBar(box)

        val flattened = box.desugarSpacers(hints::replaceNode).flattenRedundantBoxes(hints::replaceNode).node

        assertEquals("panel", flattened.id?.takeIf { hints.build().isBottomBar(flattened) })
    }

    /**
     * Checks that the flattening pass keeps a box that carries weight for its parent.
     */
    @Test
    fun `keeps a box that carries weight for its parent`() {
        val box = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(TextNode("Weighted", IrValue.Known(14f))),
            constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
        )

        val result = box.flattenRedundantBoxes()
        assertEquals(box, result.node)
        assertTrue(result.warnings.isEmpty())
    }

    // =========================================================================
    // 1. Single Redundant Box Flattening (Parameterized across child types)
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` flattens redundant Box wrapping single child and reports warning.
     */
    @ParameterizedTest(name = "flattens redundant Box wrapping single {0}")
    @MethodSource("singleChildNodes")
    fun `flattenRedundantBoxes flattens redundant Box wrapping single child and reports location`(
        childTypeName: String,
        childNode: LayoutNode
    ) {
        // Arrange
        val boxLocation = SourceLocation("Screen.kt", 42, 5)
        val redundantBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            sourceLocation = boxLocation,
            children = listOf(childNode)
        )

        // Act
        val result = redundantBox.flattenRedundantBoxes()

        // Assert
        assertEquals(childNode, result.node)
        assertEquals(listOf(PreDiffWarning.RedundantBoxWrapper(boxLocation)), result.warnings)
    }

    // =========================================================================
    // 2. Chained / Cascading Redundant Boxes (Transitive Reduction)
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` flattens multiple nested chained redundant Boxes transitively.
     */
    @Test
    fun `flattenRedundantBoxes flattens multiple nested chained redundant Boxes transitively`() {
        // Arrange: Box1 { Box2 { Box3 { Text } } }
        val loc1 = SourceLocation("NestedScreen.kt", 10, 5)
        val loc2 = SourceLocation("NestedScreen.kt", 11, 9)
        val loc3 = SourceLocation("NestedScreen.kt", 12, 13)
        val leafText = TextNode(text = "Deep Content", fontSizeSp = IrValue.Known(14f))

        val box3 = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), sourceLocation = loc3, children = listOf(leafText))
        val box2 = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), sourceLocation = loc2, children = listOf(box3))
        val box1 = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), sourceLocation = loc1, children = listOf(box2))

        // Act
        val result = box1.flattenRedundantBoxes()

        // Assert: All 3 redundant wrappers are pruned, returning the inner leaf TextNode
        assertEquals(leafText, result.node)
        // Warnings reported post-order (bottom-up: loc3, loc2, loc1)
        assertEquals(
            listOf(
                PreDiffWarning.RedundantBoxWrapper(loc3),
                PreDiffWarning.RedundantBoxWrapper(loc2),
                PreDiffWarning.RedundantBoxWrapper(loc1)
            ),
            result.warnings
        )
    }

    // =========================================================================
    // 3. Redundant Box as Child inside a Container
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` flattens redundant Box child inside container without affecting siblings.
     */
    @Test
    fun `flattenRedundantBoxes flattens redundant Box child inside container without affecting siblings`() {
        // Arrange: Column { Text("A"), Box { Text("B") }, Text("C") }
        val boxLocation = SourceLocation("ListScreen.kt", 25, 9)
        val textA = TextNode(text = "A", fontSizeSp = IrValue.Known(14f))
        val textB = TextNode(text = "B", fontSizeSp = IrValue.Known(14f))
        val textC = TextNode(text = "C", fontSizeSp = IrValue.Known(14f))

        val childBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            sourceLocation = boxLocation,
            children = listOf(textB)
        )

        val column = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(textA, childBox, textC)
        )

        // Act
        val passResult = column.flattenRedundantBoxes()
        val result = assertIs<ContainerNode>(passResult.node)

        // Assert: Column now directly has [Text("A"), Text("B"), Text("C")]
        assertEquals(3, result.children.size)
        assertEquals(listOf(textA, textB, textC), result.children)
        assertEquals(listOf(PreDiffWarning.RedundantBoxWrapper(boxLocation)), passResult.warnings)
    }

    // =========================================================================
    // 4. Safety Invariants: Non-Redundant Boxes that MUST NEVER be flattened
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` preserves non-redundant Boxes with styling, constraints, or alignments.
     */
    @ParameterizedTest(name = "preserves Box with {0}")
    @MethodSource("nonRedundantBoxes")
    fun `flattenRedundantBoxes preserves non-redundant Boxes with styling, constraints, or alignments`(
        scenarioName: String,
        nonRedundantBox: ContainerNode
    ) {
        // Act
        val result = nonRedundantBox.flattenRedundantBoxes()

        // Assert: Box must be preserved intact and no warnings emitted
        assertEquals(nonRedundantBox, result.node)
        assertTrue(result.warnings.isEmpty())
    }

    // =========================================================================
    // 5. Direction Invariance: Column and Row with 1 child are NEVER flattened
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` preserves single-child Column and Row containers.
     */
    @ParameterizedTest(name = "preserves single-child container with direction={0}")
    @CsvSource(
        "VERTICAL",
        "HORIZONTAL"
    )
    fun `flattenRedundantBoxes preserves single-child Column and Row containers`(
        direction: LayoutDirection
    ) {
        // Arrange: Column { Text } or Row { Text }
        val container = ContainerNode(
            direction = IrValue.Known(direction),
            children = listOf(TextNode(text = "Item", fontSizeSp = IrValue.Known(14f)))
        )

        // Act
        val result = container.flattenRedundantBoxes()

        // Assert: Linear containers define an axis and are not redundant wrappers
        assertEquals(container, result.node)
        assertTrue(result.warnings.isEmpty())
    }

    // =========================================================================
    // 6. ChoiceNode Recursion & Tree Immutability
    // =========================================================================

    /**
     * Checks that `flattenRedundantBoxes` recursively flattens redundant Boxes inside ChoiceNode branches immutably.
     */
    @Test
    fun `flattenRedundantBoxes recursively flattens redundant Boxes inside ChoiceNode branches immutably`() {
        // Arrange
        val boxLocation = SourceLocation("ChoiceScreen.kt", 15, 9)
        val branchChild = TextNode(text = "Branch Item", fontSizeSp = IrValue.Known(14f))
        val redundantBranchBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            sourceLocation = boxLocation,
            children = listOf(branchChild)
        )

        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(redundantBranchBox)),
                ChoiceBranch(listOf(TextNode(text = "Alternative", fontSizeSp = IrValue.Known(14f))))
            )
        )

        // Act
        val passResult = choice.flattenRedundantBoxes()
        val result = assertIs<ChoiceNode>(passResult.node)

        // Assert
        assertNotSame(choice, result)
        assertEquals(branchChild, result.branches[0].nodes.single())
        assertEquals(listOf(PreDiffWarning.RedundantBoxWrapper(boxLocation)), passResult.warnings)
        // Original choice remains unchanged
        assertIs<ContainerNode>(choice.branches[0].nodes.single())
    }

    /**
     * Checks that `flattenRedundantBoxes` recursively flattens redundant Boxes inside RepeatNode templates without removing RepeatNode.
     */
    @Test
    fun `flattenRedundantBoxes recursively flattens redundant Boxes inside RepeatNode templates`() {
        // Arrange
        val boxLocation = SourceLocation("TestFile.kt", 15, 8)
        val textInside = TextNode(text = "Repeated Item", fontSizeSp = IrValue.Known(14f))
        val redundantBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            sourceLocation = boxLocation,
            children = listOf(textInside)
        )
        val repeatNode = RepeatNode(
            nodes = listOf(redundantBox),
            count = IrValue.Known(5)
        )

        // Act
        val passResult = repeatNode.flattenRedundantBoxes()
        val result = assertIs<RepeatNode>(passResult.node)

        // Assert
        assertEquals(textInside, result.nodes.single())
        assertEquals(IrValue.Known(5), result.count)
        assertEquals(listOf(PreDiffWarning.RedundantBoxWrapper(boxLocation)), passResult.warnings)
    }

    // =========================================================================
    // Test Data Sources
    // =========================================================================

    companion object {
        /**
         * Provides single-child container cases for the flattening tests.
         */
        @JvmStatic
        fun singleChildNodes(): List<Arguments> = listOf(
            Arguments.of(
                "ContainerNode (Column)",
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(TextNode(text = "Inside Column", fontSizeSp = IrValue.Known(14f)))
                )
            ),
            Arguments.of(
                "TextNode",
                TextNode(text = "Standalone Text", fontSizeSp = IrValue.Known(16f))
            ),
            Arguments.of(
                "LeafNode (Icon)",
                LeafNode(kind = LeafKind.ICON, name = "SearchIcon")
            )
        )

        /**
         * Provides box variants whose styling, sizing, or placement must survive flattening.
         */
        @JvmStatic
        fun nonRedundantBoxes(): List<Arguments> {
            val child = TextNode(text = "Child", fontSizeSp = IrValue.Known(14f))
            return listOf(
                Arguments.of(
                    "Margin",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        margin = IrValue.Known(PaddingValues.all(8f)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Background color",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000")))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Border stroke",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        style = StyleProperties(border = IrValue.Known(BorderStroke(1f, ColorValue.Literal("#FF000000")))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Corner radius",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(8f))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Elevation",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        style = StyleProperties(elevationDp = IrValue.Known(4f)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Padding insets",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        padding = IrValue.Known(PaddingValues.all(16f)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Fixed horizontal constraint",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(200f))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Fixed vertical constraint",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(100f))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Fill constraint (fillMaxSize / fillMaxWidth)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f)))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Centered alignment (contentAlignment = Alignment.Center)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Zero children (empty Box)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        children = emptyList()
                    )
                ),
                Arguments.of(
                    "Multiple children (layered Box)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        children = listOf(child, TextNode(text = "Overlay", fontSizeSp = IrValue.Known(12f)))
                    )
                ),
                Arguments.of(
                    "Optional flag (isOptional = true)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        isOptional = true,
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Synthetic padding locations",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        paddingLocations = mapOf(PaddingEdge.TOP to listOf(SourceLocation("S.kt", 1, 1))),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Synthetic spacing locations",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        spacingLocations = listOf(SourceLocation("S.kt", 1, 1)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Self-alignment modifier (Modifier.align)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(hasSelfAlignment = true),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Minimum touch size (Modifier.minimumInteractiveComponentSize)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(minimumInteractiveSizeDp = IrValue.Known(48f)),
                        children = listOf(child)
                    )
                ),
                Arguments.of(
                    "Coordinate offset (Modifier.offset)",
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        constraints = SizingConstraints(
                            offset = IrValue.Known(
                                LayoutOffset(
                                    x = IrValue.Known(DimensionValue.Literal(8f)),
                                    y = IrValue.Known(DimensionValue.Literal(0f))
                                )
                            )
                        ),
                        children = listOf(child)
                    )
                )
            )
        }
    }
}
