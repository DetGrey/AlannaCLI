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
        "Alignment.Start, START",
        "Alignment.CenterVertically, CENTER",
        "Alignment.Top, START",
        "Alignment.Bottom, END",
        "Alignment.Center, CENTER",
        "UnknownAlignment, START"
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

    @ParameterizedTest(name = "extracts Box {0} into Primary {1} and Counter {2}")
    @CsvSource(
        "Alignment.TopStart, START, START",
        "Alignment.TopCenter, START, CENTER",
        "Alignment.TopEnd, START, END",
        "Alignment.CenterStart, CENTER, START",
        "Alignment.Center, CENTER, CENTER",
        "Alignment.CenterEnd, CENTER, END",
        "Alignment.BottomStart, END, START",
        "Alignment.BottomCenter, END, CENTER",
        "Alignment.BottomEnd, END, END",
        "Alignment.Unrecognized, START, START"
    )
    fun `extracts Box contentAlignment into Primary and Counter alignments`(
        alignmentConstant: String,
        expectedPrimary: PrimaryAlignment,
        expectedCounter: CounterAlignment,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Box(contentAlignment = $alignmentConstant) {}"
        )

        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)

        assertEquals(expectedPrimary, alignment.primary)
        assertEquals(expectedCounter, alignment.counter)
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
