package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [TooltipHandler], verifying `TooltipBox`, `RichTooltip`, and `PlainTooltip`.
 */
@ExtendWith(PsiTestExtension::class)
class TooltipHandlerTest {

    /**
     * Verifies that `TooltipBox` keeps its anchor in flow order and emits `RichTooltip` as an
     * optional vertical overlay with title, body, action, and 12dp corners.
     */
    @Test
    fun `extracts TooltipBox anchor and RichTooltip optional overlay`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "RichTooltipScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.RichTooltip
            import androidx.compose.material3.Text
            import androidx.compose.material3.TextButton
            import androidx.compose.material3.TooltipBox
            import androidx.compose.runtime.Composable

            @Composable
            fun RichTooltipScreen() {
                Row {
                    TooltipBox(
                        tooltip = {
                            RichTooltip(
                                title = { Text("New edit tools") },
                                action = { TextButton(onClick = {}) { Text("Got it") } }
                            ) {
                                Text("Crop and rotate before sharing.")
                            }
                        }
                    ) {
                        Text("Edit")
                    }
                }
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals(2, row.children.size)
        val anchor = assertIs<TextNode>(row.children[0])
        assertEquals("Edit", anchor.text)
        assertFalse(anchor.isOverlay)

        val tooltip = assertIs<ContainerNode>(row.children[1])
        assertEquals("RichTooltip", tooltip.name)
        assertTrue(tooltip.isOverlay)
        assertTrue(tooltip.isOptional)
        assertEquals(LayoutDirection.VERTICAL, tooltip.direction.knownValue())
        assertEquals(IrValue.Known(CornerRadius.all(12f)), tooltip.style.cornerRadius)
        assertEquals(3, tooltip.children.size)
    }

    /**
     * Verifies that `PlainTooltip` emits an optional overlay container with 4dp corners.
     */
    @Test
    fun `extracts PlainTooltip with 4dp corner radius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PlainTooltipScreen.kt",
            """
            package test
            import androidx.compose.material3.PlainTooltip
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun PlainTooltipScreen() {
                PlainTooltip {
                    Text("Total includes tax")
                }
            }
            """
        )

        val tooltip = assertIs<ContainerNode>(root)
        assertEquals("PlainTooltip", tooltip.name)
        assertTrue(tooltip.isOverlay)
        assertTrue(tooltip.isOptional)
        assertEquals(IrValue.Known(CornerRadius.all(4f)), tooltip.style.cornerRadius)
        assertEquals("Total includes tax", assertIs<TextNode>(tooltip.children.single()).text)
    }

    /**
     * Verifies that Material 3 `Label(label = { ... }) { content }` emits its anchor content
     * followed by the `label` slot marked as an optional overlay.
     */
    @Test
    fun `extracts Material 3 Label anchor and optional label overlay`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LabelScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Label
            import androidx.compose.material3.PlainTooltip
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LabelScreen() {
                Column {
                    Label(label = { PlainTooltip { Text("50%") } }) {
                        Text("Slider")
                    }
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(2, column.children.size)
        assertEquals("Slider", assertIs<TextNode>(column.children[0]).text)
        val labelOverlay = assertIs<ContainerNode>(column.children[1])
        assertTrue(labelOverlay.isOverlay)
        assertTrue(labelOverlay.isOptional)
    }

    /**
     * Verifies that a project-defined `@Composable fun Label(text: String)` is still inlined
     * normally instead of being intercepted by Material 3's `Label` handler.
     */
    @Test
    fun `inlines project-defined Label composable without shadowing it`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CustomLabelScreen.kt",
            """
            package test
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun Label(text: String) {
                Text(text)
            }

            @Composable
            fun CustomLabelScreen() {
                Label(text = "Custom")
            }
            """
        )

        assertEquals("Custom", assertIs<TextNode>(root).text)
    }
}
