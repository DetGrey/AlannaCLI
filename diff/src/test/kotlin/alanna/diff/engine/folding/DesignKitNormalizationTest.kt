package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.rules.StyleTokenRule
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for kit-independent Design Kit wrapper normalization in `:diff`:
 * 1. Folding undecorated padded inner wrappers (such as `State-layer` or `Content`) into their
 *    styled outer component when paired against a flat Compose component.
 * 2. Preserving genuine 2-layer Figma-vs-Compose pairs (such as `Card { Column { ... } }`).
 * 3. Opening a single neutral flow wrapper alongside root `ABSOLUTE` overlays when Compose emits
 *    multiple flat flow children.
 */
class DesignKitNormalizationTest {

    /** `Icon(); Text("Free")` against a chip whose design state shows only the label. */
    @ParameterizedTest(name = "{0} -> folds={1}")
    @CsvSource("Free, true", "Taken, false")
    fun `folds the state layer around a label that the code has beside an icon`(codeLabel: String, folds: Boolean) {
        val label = TextNode("Free", IrValue.Known(14f))
        val stateLayer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(topDp = 6f, startDp = 16f, bottomDp = 6f, endDp = 16f)),
            children = listOf(label)
        )
        val chip = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(stateLayer))
        val compose = chip.copy(children = listOf(LeafNode(LeafKind.ICON, isOptional = true), label.copy(text = codeLabel)))

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(chip, compose))

        assertEquals(if (folds) label else stateLayer, folded.children.single())
    }

    /**
     * Verifies that an outer styled Figma component wrapping one undecorated padded inner layer
     * (e.g. a chip or button `State-layer`) folds its padding, direction, spacing, and children
     * into the outer component when paired with a flat Compose component.
     */
    @Test
    fun `folds undecorated padded inner wrapper into styled outer component for multi-child and single-leaf Compose`() {
        val stateLayer = ContainerNode(
            id = "1:11",
            name = "State-layer",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            padding = IrValue.Known(PaddingValues(topDp = 6f, startDp = 8f, bottomDp = 6f, endDp = 16f)),
            children = listOf(
                LeafNode(LeafKind.ICON, id = "1:12", name = "Icon"),
                TextNode(id = "1:13", text = "Pick dates", fontSizeSp = IrValue.Known(14f))
            )
        )
        val figmaChip = ContainerNode(
            id = "1:10",
            name = "Chip",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues()),
            style = StyleProperties(
                background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF3A233D"))),
                cornerRadius = IrValue.Known(CornerRadius.all(8f))
            ),
            children = listOf(stateLayer)
        )
        val composeChip = ContainerNode(
            name = "ElevatedAssistChip",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            padding = IrValue.Known(PaddingValues(topDp = 6f, startDp = 8f, bottomDp = 6f, endDp = 16f)),
            children = listOf(
                LeafNode(LeafKind.ICON, name = "Icon"),
                TextNode(text = "Pick dates", fontSizeSp = IrValue.Known(14f))
            )
        )

        val foldedChip = assertIs<ContainerNode>(foldSingleChildFigmaContainer(figmaChip, composeChip))
        assertEquals(LayoutDirection.HORIZONTAL, foldedChip.direction.knownValue())
        assertEquals(2, foldedChip.children.size)
        assertEquals(8f, foldedChip.padding.knownValue()?.effectiveDp(PaddingEdge.START)?.knownValue())
        assertEquals(16f, foldedChip.padding.knownValue()?.effectiveDp(PaddingEdge.END)?.knownValue())
        assertEquals(figmaChip.style, foldedChip.style)

        // Single-leaf case: styled Button -> undecorated padded State-layer -> Text
        val buttonStateLayer = ContainerNode(
            id = "1:21",
            name = "State-layer",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 24f, bottomDp = 10f, endDp = 24f)),
            children = listOf(TextNode(id = "1:22", text = "Share", fontSizeSp = IrValue.Known(14f)))
        )
        val figmaButton = figmaChip.copy(id = "1:20", name = "Button", children = listOf(buttonStateLayer))
        val composeButton = ContainerNode(
            name = "OutlinedButton",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 24f, bottomDp = 10f, endDp = 24f)),
            children = listOf(TextNode(text = "Share", fontSizeSp = IrValue.Known(14f)))
        )

        val foldedButton = assertIs<ContainerNode>(foldSingleChildFigmaContainer(figmaButton, composeButton))
        assertEquals(1, foldedButton.children.size)
        assertIs<TextNode>(foldedButton.children.single())
        assertEquals(24f, foldedButton.padding.knownValue()?.effectiveDp(PaddingEdge.START)?.knownValue())
    }

    /**
     * Verifies that a genuine 2-layer Figma container (`Card -> Column`) is NOT folded when
     * Compose itself also uses 2 distinct nested containers.
     */
    @Test
    fun `preserves two-layer Figma container when Compose also has two nested containers`() {
        val figmaCard = ContainerNode(
            id = "1:30",
            name = "Card",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF222222")))),
            children = listOf(
                ContainerNode(
                    id = "1:31",
                    name = "Body",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    padding = IrValue.Known(PaddingValues(16f, 16f, 16f, 16f)),
                    children = listOf(
                        TextNode(id = "1:32", text = "Title", fontSizeSp = IrValue.Known(16f)),
                        TextNode(id = "1:33", text = "Subtitle", fontSizeSp = IrValue.Known(14f))
                    )
                )
            )
        )
        val composeCard = ContainerNode(
            name = "Card",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF222222")))),
            children = listOf(
                ContainerNode(
                    name = "Column",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    padding = IrValue.Known(PaddingValues(16f, 16f, 16f, 16f)),
                    style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF333333")))),
                    children = listOf(
                        TextNode(text = "Title", fontSizeSp = IrValue.Known(16f)),
                        TextNode(text = "Subtitle", fontSizeSp = IrValue.Known(14f))
                    )
                )
            )
        )

        val result = assertIs<ContainerNode>(foldSingleChildFigmaContainer(figmaCard, composeCard))
        assertEquals(1, result.children.size)
        assertIs<ContainerNode>(result.children.single())
    }

    /**
     * Verifies that a single neutral flow wrapper (`Content`) sitting next to an `ABSOLUTE` root
     * overlay is unwrapped when Compose emits flat flow siblings (e.g. `Scaffold`'s `TopAppBar` + `Column`).
     */
    @Test
    fun `unwraps single neutral flow wrapper alongside root overlay when Compose has multiple flow siblings`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SpacingToleranceRule(), StyleTokenRule())))
        val figmaRoot = ContainerNode(
            id = "1:1",
            name = "Screen",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(
                    id = "1:2",
                    name = "Content",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(
                        TextNode(id = "1:3", text = "Recipes", fontSizeSp = IrValue.Known(20f)),
                        TextNode(id = "1:4", text = "Pasta", fontSizeSp = IrValue.Known(14f))
                    )
                ),
                ContainerNode(
                    id = "1:5",
                    name = "DropdownMenu",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(TextNode(id = "1:6", text = "Newest", fontSizeSp = IrValue.Known(14f))),
                    isOverlay = true
                )
            )
        )
        val composeRoot = ContainerNode(
            name = "Scaffold",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(text = "Recipes", fontSizeSp = IrValue.Known(20f)),
                TextNode(text = "Pasta", fontSizeSp = IrValue.Known(14f)),
                ContainerNode(
                    name = "DropdownMenu",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(TextNode(text = "Newest", fontSizeSp = IrValue.Known(14f))),
                    isOverlay = true,
                    isOptional = true
                )
            )
        )

        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertTrue(diagnostics.isEmpty(), "Expected Content wrapper to unwrap cleanly, got: $diagnostics")
    }
}
