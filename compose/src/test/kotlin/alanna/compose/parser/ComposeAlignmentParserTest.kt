package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.CounterAlignment
import alanna.core.ir.PrimaryAlignment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [ComposeAlignmentParser], verifying counter and box alignment extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeAlignmentParserTest {

    @ParameterizedTest(name = "extracts {0} into CounterAlignment {1}")
    @CsvSource(
        "Alignment.CenterHorizontally, CENTER",
        "Alignment.End, END",
        "Alignment.Start, START"
    )
    fun `extracts counter alignment from alignment expression`(
        alignmentConstant: String,
        expectedAlignment: CounterAlignment,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(horizontalAlignment = $alignmentConstant) {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(expectedAlignment, result)
    }

    @Test
    fun `extracts Box contentAlignment Center into Primary and Counter CENTER`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Box(contentAlignment = Alignment.Center) {}"
        )

        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)

        assertEquals(PrimaryAlignment.CENTER, alignment.primary)
        assertEquals(CounterAlignment.CENTER, alignment.counter)
    }

    @Test
    fun `returns CounterAlignment START as fallback when parameter is omitted`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(CounterAlignment.START, result)
    }
}
