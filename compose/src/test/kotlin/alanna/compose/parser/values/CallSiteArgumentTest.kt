package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvFileSource
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * Tests that a value is read the same way when it is written in a component and when the component gets it as a
 * parameter, e.g. `Box(Modifier.clip(shape))` in `Cell(shape = RoundedCornerShape(8.dp))`.
 *
 * Each row in `call-site-arguments.csv` holds a parameter type, a value and a component body, where `value` is the
 * parameter.
 */
@ExtendWith(PsiTestExtension::class)
class CallSiteArgumentTest {

    /**
     * The argument from the call gives the same node as the value written in the component.
     */
    @ParameterizedTest(name = "{2} with {1}")
    @CsvFileSource(resources = ["/call-site-arguments.csv"], delimiter = '|', quoteCharacter = '\'', numLinesToSkip = 1)
    fun `reads an argument from the call like a value in the component`(
        type: String,
        argument: String,
        body: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val written = readCell(psi, tempDir, type, argument, body.replace(PARAMETER, argument))
        val passed = readCell(psi, tempDir, type, argument, body)

        assertEquals(written, passed)
    }

    /**
     * An argument that is only known when the app runs does not get the value it is compared with.
     */
    @ParameterizedTest(name = "{2} with {1}")
    @CsvFileSource(resources = ["/call-site-arguments.csv"], delimiter = '|', quoteCharacter = '\'', numLinesToSkip = 1)
    fun `keeps an argument from a runtime value unknown`(
        type: String,
        argument: String,
        body: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val written = readCell(psi, tempDir, type, argument, body.replace(PARAMETER, argument))
        val runtime = readCell(psi, tempDir, type, "state.current()", body)

        assertNotEquals(written, runtime)
    }

    /**
     * The caller's own `val size` is used in its argument, also when the component has a `size` parameter.
     */
    @Test
    fun `does not mix up a value of the caller with a parameter of the same name`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SameName.kt",
            """
            @Composable
            fun SameName() {
                val size = 8.dp
                Column { Cell(shape = RoundedCornerShape(size), size = 40.dp) }
            }

            @Composable
            private fun Cell(shape: Shape, size: Dp) {
                Box(Modifier.size(size).clip(shape)) { Text("Title") }
            }
            """
        )

        val cell = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(CornerRadius.all(8f), cell.style.cornerRadius.knownValue())
    }

    /**
     * A size calculated from a number that the component gets as a parameter is read, e.g. `height(8.dp * factor)`.
     */
    @Test
    fun `reads a parameter inside a calculated dimension`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val written = readCell(psi, tempDir, "Float", "2f", """Column(Modifier.height(8.dp * 2f)) { Text("Title") }""")
        val passed = readCell(psi, tempDir, "Float", "2f", """Column(Modifier.height(8.dp * $PARAMETER)) { Text("Title") }""")

        assertEquals(written, passed)
    }

    /**
     * A size or colour parameter with the default `Unspecified` keeps the value of the text style.
     */
    @ParameterizedTest
    @CsvSource("fontSize, TextUnit, TextUnit.Unspecified", "color, Color, Color.Unspecified")
    fun `keeps the text style for a parameter that is unspecified by default`(
        argument: String,
        type: String,
        default: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val style = "style = TextStyle(fontSize = 18.sp, color = Color.Red)"
        val plain = readCell(psi, tempDir, type, default, """Text("Title", $style)""")
        val passed = readCell(psi, tempDir, type, default, """Text("Title", $style, $argument = $PARAMETER)""")

        assertEquals(plain, passed)
    }

    /** Returns the tree of a row that calls `Cell(argument)` as text, without the source positions. */
    private fun readCell(psi: PsiTestEnvironment, tempDir: Path, type: String, argument: String, body: String): String {
        val root = psi.createAndTransform(
            tempDir,
            "Screen.kt",
            """
            @Composable
            fun Screen(state: State) { Row { Cell($argument) } }

            @Composable
            private fun RowScope.Cell($PARAMETER: $type) { $body }
            """
        )
        return root.toString().replace(SOURCE_LOCATION, "")
    }

    private companion object {
        const val PARAMETER = "value"
        val SOURCE_LOCATION = Regex("SourceLocation\\([^)]*\\)")
    }
}
