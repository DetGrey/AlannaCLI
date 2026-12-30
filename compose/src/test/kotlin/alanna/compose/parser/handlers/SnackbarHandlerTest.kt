package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [SnackbarHandler], verifying the padding, style and unknown gap that a
 * `Snackbar` with a content lambda gets from Material 3 1.4.0, and the optional content of a `SnackbarHost`.
 */
@ExtendWith(PsiTestExtension::class)
class SnackbarHandlerTest {

    /** Transforms a screen whose root is [call] and returns the root container. */
    private fun transform(psi: PsiTestEnvironment, tempDir: Path, call: String): ContainerNode =
        assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "SnackbarScreen.kt", """
                @Composable
                fun SnackbarScreen() {
                    $call
                }
            """)
        )

    /** The end padding is 8dp, or 0dp when the snackbar has a dismiss button. The start is 16dp. */
    @ParameterizedTest(name = "{0} -> start {1}, end {2}")
    @CsvSource(
        delimiter = ';',
        value = [
            "Snackbar { Text(\"Saved\") }; 16; 8",
            "Snackbar(dismissAction = { Text(\"X\") }) { Text(\"Saved\") }; 16; 0"
        ]
    )
    fun `sets the snackbar padding from its dismiss button`(call: String, startDp: Float, endDp: Float, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val snackbar = transform(psi, tempDir, call)

        assertEquals(startDp to endDp, snackbar.padding.knownValue()?.let { it.startDp to it.endDp })
    }

    /** A snackbar has 4dp corners and an `inverseSurface` background by default. */
    @Test
    fun `gives the snackbar the Material shape and background`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val snackbar = transform(psi, tempDir, "Snackbar { Text(\"Saved\") }")

        assertEquals(
            CornerRadius.all(4f) to BackgroundStyle.Solid(ColorValue.TokenRef("inverseSurface")),
            snackbar.style.cornerRadius.knownValue() to snackbar.style.background.knownValue()
        )
    }

    /** The gap between the text and the buttons comes from Material's own paddings, so it is unknown. */
    @Test
    fun `keeps the gap before the snackbar buttons unknown`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val snackbar = transform(psi, tempDir, "Snackbar(action = { Text(\"Undo\") }) { Text(\"Saved\") }")

        assertIs<IrValue.Unknown>(snackbar.spacing)
    }

    /** A host shows its snackbar only while there is a message, so the snackbar is an optional overlay. */
    @Test
    fun `reads the content of a SnackbarHost as an optional overlay`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val screen = transform(psi, tempDir, "Box { SnackbarHost(state) { Snackbar { Text(\"Saved\") } } }")

        val snackbar = assertIs<ContainerNode>(screen.children.single())

        assertEquals(Triple("Snackbar", true, true), Triple(snackbar.name, snackbar.isOptional, snackbar.isOverlay))
    }

    /** A host without a lambda shows Material's own snackbar, whose text is not in the code. */
    @Test
    fun `gives nothing for a SnackbarHost without a lambda`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val screen = transform(psi, tempDir, "Box { SnackbarHost(state) }")

        assertEquals(emptyList(), screen.children)
    }
}
