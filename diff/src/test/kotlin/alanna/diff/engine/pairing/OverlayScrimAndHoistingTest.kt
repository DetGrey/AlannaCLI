package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingValues
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.StyleTokenRule
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * Unit tests for overlay scrim unwrapping and nested Compose overlay hoisting during diffing.
 */
class OverlayScrimAndHoistingTest {

    private val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(StyleTokenRule())))

    /**
     * Verifies that a translucent Figma scrim overlay wrapping a single dialog card is unwrapped
     * so the Compose dialog pairs directly against the dialog card rather than the scrim backdrop.
     */
    @Test
    fun `unwraps translucent Figma scrim overlay around dialog card`() {
        val dialogCard = ContainerNode(
            id = "1:20",
            name = "AlertDialog (Clear?)",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(24f, 24f, 24f, 24f)),
            style = StyleProperties(
                background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF3A233D"))),
                cornerRadius = IrValue.Known(CornerRadius.all(28f))
            ),
            children = listOf(
                TextNode(id = "1:21", text = "Clear?", fontSizeSp = IrValue.Known(24f)),
                TextNode(id = "1:22", text = "Remove all items.", fontSizeSp = IrValue.Known(14f))
            )
        )
        val scrimOverlay = ContainerNode(
            id = "1:19",
            name = "AlertDialog Overlay",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(
                background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#80000000")))
            ),
            children = listOf(dialogCard),
            isOverlay = true
        )
        val figmaRoot = ContainerNode(
            id = "1:1",
            name = "Screen",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(id = "1:2", text = "Shopping", fontSizeSp = IrValue.Known(20f)),
                scrimOverlay
            )
        )
        val composeDialog = dialogCard.copy(
            id = null,
            name = "AlertDialog",
            isOverlay = true,
            isOptional = true,
            style = StyleProperties(
                background = IrValue.Unknown("Theme surfaceContainerHigh"),
                cornerRadius = IrValue.Known(CornerRadius.all(28f))
            )
        )
        val composeRoot = ContainerNode(
            name = "Scaffold",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(text = "Shopping", fontSizeSp = IrValue.Known(20f)),
                composeDialog
            )
        )

        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertTrue(diagnostics.isEmpty(), "Expected scrim to unwrap cleanly, got: $diagnostics")
    }

    /**
     * Verifies that a nested Compose optional overlay (such as a `DropdownMenu` inside an anchor
     * container) is hoisted to pair against a root-level Figma `ABSOLUTE` overlay, and skipped
     * cleanly when Figma does not render that overlay.
     */
    @Test
    fun `hoists nested Compose overlay to root and skips cleanly when absent in Figma`() {
        val figmaMenu = ContainerNode(
            id = "1:50",
            name = "DropdownMenu (Sort)",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(id = "1:51", text = "Newest", fontSizeSp = IrValue.Known(14f)),
                TextNode(id = "1:52", text = "Rating", fontSizeSp = IrValue.Known(14f))
            ),
            isOverlay = true
        )
        val figmaRow = ContainerNode(
            id = "1:10",
            name = "SortRow",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(TextNode(id = "1:11", text = "Sort by", fontSizeSp = IrValue.Known(14f)))
        )
        val composeMenu = ContainerNode(
            name = "DropdownMenu",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(text = "Newest", fontSizeSp = IrValue.Known(14f)),
                TextNode(text = "Rating", fontSizeSp = IrValue.Known(14f))
            ),
            isOverlay = true,
            isOptional = true
        )
        val composeRoot = ContainerNode(
            name = "Scaffold",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(
                    name = "Row",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(
                        TextNode(text = "Sort by", fontSizeSp = IrValue.Known(14f)),
                        composeMenu
                    )
                )
            )
        )

        val figmaWithMenu = ContainerNode(
            id = "1:1",
            name = "Screen",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(figmaRow, figmaMenu)
        )
        val withMenuDiagnostics = engine.diff(figmaWithMenu, composeRoot)
        assertTrue(withMenuDiagnostics.isEmpty(), "Expected hoisted menu to pair cleanly, got: $withMenuDiagnostics")

        val figmaWithoutMenu = ContainerNode(
            id = "1:1",
            name = "Screen",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(figmaRow)
        )
        val withoutMenuDiagnostics = engine.diff(figmaWithoutMenu, composeRoot)
        assertTrue(withoutMenuDiagnostics.isEmpty(), "Expected absent optional menu to skip cleanly, got: $withoutMenuDiagnostics")
    }
}
