package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [DialogHandler], verifying overlay extraction and Material 3 defaults
 * for `AlertDialog`, `Dialog`, `BasicAlertDialog`, `DatePickerDialog`, and `TimePickerDialog`.
 */
@ExtendWith(PsiTestExtension::class)
class DialogHandlerTest {

    /**
     * Verifies that `AlertDialog` emits a vertical overlay container with its `icon`, `title`,
     * `text`, horizontal action row, 24dp padding, and 28dp corner radius.
     */
    @Test
    fun `extracts AlertDialog with icon slot, actions row, and Material defaults`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ClearDialogScreen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Delete
            import androidx.compose.material3.AlertDialog
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.material3.TextButton
            import androidx.compose.runtime.Composable

            @Composable
            fun ClearDialogScreen() {
                AlertDialog(
                    onDismissRequest = {},
                    icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                    title = { Text("Clear the list?") },
                    text = { Text("All items will be removed.") },
                    dismissButton = { TextButton(onClick = {}) { Text("Cancel") } },
                    confirmButton = { TextButton(onClick = {}) { Text("Clear") } }
                )
            }
            """
        )

        val dialog = assertIs<ContainerNode>(root)
        assertEquals("AlertDialog", dialog.name)
        assertTrue(dialog.isOverlay)
        assertTrue(dialog.isModal)
        assertEquals(LayoutDirection.VERTICAL, dialog.direction.knownValue())
        assertEquals(24f, dialog.padding.knownValue()?.effectiveDp(PaddingEdge.START)?.knownValue())
        assertEquals(IrValue.Known(CornerRadius.all(28f)), dialog.style.cornerRadius)
        assertEquals(4, dialog.children.size)
        assertIs<LeafNode>(dialog.children[0])
        assertEquals("Clear the list?", assertIs<TextNode>(dialog.children[1]).text)
        assertEquals("All items will be removed.", assertIs<TextNode>(dialog.children[2]).text)
        val actions = assertIs<ContainerNode>(dialog.children[3])
        assertEquals(LayoutDirection.HORIZONTAL, actions.direction.knownValue())
        assertEquals(2, actions.children.size)
    }

    /**
     * Verifies that `Dialog` and `BasicAlertDialog` emit vertical overlay containers holding their content.
     */
    @ParameterizedTest(name = "{0} emits overlay container")
    @ValueSource(strings = ["Dialog", "BasicAlertDialog"])
    fun `extracts Dialog and BasicAlertDialog as overlay containers`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.BasicAlertDialog
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.window.Dialog

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(onDismissRequest = {}) {
                    Text("Share album")
                }
            }
            """
        )

        val dialog = assertIs<ContainerNode>(root)
        assertEquals(calleeName, dialog.name)
        assertTrue(dialog.isOverlay)
        assertTrue(dialog.isModal)
        assertEquals("Share album", assertIs<TextNode>(dialog.children.single()).text)
    }

    /**
     * Verifies that `DatePickerDialog` and `TimePickerDialog` emit vertical overlay containers
     * with their content, optional title, horizontal actions row, and 28dp corner radius.
     */
    @Test
    fun `extracts DatePickerDialog and TimePickerDialog with actions and 28dp corners`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dateDialog = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "DateDialogScreen.kt",
                """
                package test
                import androidx.compose.material3.DatePickerDialog
                import androidx.compose.material3.Text
                import androidx.compose.material3.TextButton
                import androidx.compose.runtime.Composable

                @Composable
                fun DateDialogScreen() {
                    DatePickerDialog(
                        onDismissRequest = {},
                        confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                        dismissButton = { TextButton(onClick = {}) { Text("Cancel") } }
                    ) {
                        Text("Calendar")
                    }
                }
                """
            )
        )
        assertTrue(dateDialog.isOverlay)
        assertTrue(dateDialog.isModal)
        assertEquals(IrValue.Known(CornerRadius.all(28f)), dateDialog.style.cornerRadius)
        assertEquals(2, dateDialog.children.size)

        val timeDialog = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "TimeDialogScreen.kt",
                """
                package test
                import androidx.compose.material3.Text
                import androidx.compose.material3.TextButton
                import androidx.compose.material3.TimePickerDialog
                import androidx.compose.runtime.Composable

                @Composable
                fun TimeDialogScreen() {
                    TimePickerDialog(
                        onDismissRequest = {},
                        title = { Text("Select time") },
                        confirmButton = { TextButton(onClick = {}) { Text("OK") } }
                    ) {
                        Text("Clock")
                    }
                }
                """
            )
        )
        assertTrue(timeDialog.isOverlay)
        assertEquals(3, timeDialog.children.size)
        assertEquals("Select time", assertIs<TextNode>(timeDialog.children[0]).text)
    }

    /**
     * Verifies that dialog action rows are end-aligned, full-width, and mark padding as dialog-managed.
     */
    @Test
    fun `sets end alignment, full width, and unknown padding on dialog action rows`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dialog = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "ActionRowDialog.kt",
                """
                package test
                import androidx.compose.material3.AlertDialog
                import androidx.compose.material3.Text
                import androidx.compose.material3.TextButton
                import androidx.compose.runtime.Composable

                @Composable
                fun ActionRowDialog() {
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                        dismissButton = { TextButton(onClick = {}) { Text("Cancel") } }
                    )
                }
                """
            )
        )
        val actions = assertIs<ContainerNode>(dialog.children.last())

        assertEquals(alanna.core.ir.PrimaryAlignment.END, actions.alignment.primary.knownValue())
        assertEquals(alanna.core.ir.SizingRule.FILL(), actions.constraints.horizontal.knownValue())
        assertIs<IrValue.Unknown>(actions.padding)
    }
}
