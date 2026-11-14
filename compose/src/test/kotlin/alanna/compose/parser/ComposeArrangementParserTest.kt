package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [ComposeArrangementParser], verifying spacing and primary alignment extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeArrangementParserTest {

    @Test
    fun `extracts spacedBy dp value into Uniform Spacing`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing)
        assertEquals(PrimaryAlignment.START, result.alignment)
    }

    @ParameterizedTest(name = "extracts {0} into PrimaryAlignment {1}")
    @CsvSource(
        "Arrangement.Center, CENTER",
        "Arrangement.SpaceBetween, SPACE_BETWEEN",
        "Arrangement.Bottom, END",
        "Arrangement.Top, START"
    )
    fun `extracts arrangement constants into PrimaryAlignment`(
        arrangementConstant: String,
        expectedAlignment: PrimaryAlignment,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(verticalArrangement = $arrangementConstant) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(expectedAlignment, result.alignment)
    }

    @Test
    fun `returns default values when arrangement argument is missing`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(0f), result.spacing)
        assertEquals(PrimaryAlignment.START, result.alignment)
    }

    @Test
    fun `extracts spacedBy with positional alignment argument`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing)
        assertEquals(PrimaryAlignment.CENTER, result.alignment)
    }

    @Test
    fun `extracts spacedBy with reversed named arguments`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(alignment = Alignment.Bottom, space = 24.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(24f), result.spacing)
        assertEquals(PrimaryAlignment.END, result.alignment)
    }
}
