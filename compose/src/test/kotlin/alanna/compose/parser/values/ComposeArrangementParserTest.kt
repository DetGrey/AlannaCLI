package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.IrValue
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [ComposeArrangementParser], verifying spacing and primary alignment extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeArrangementParserTest {

    /**
     * Checks that the arrangement parser extracts spacedBy dp value into Uniform Spacing.
     */
    @Test
    fun `extracts spacedBy dp value into Uniform Spacing`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing.knownValue())
        assertEquals(IrValue.Known(PrimaryAlignment.START), result.alignment)
    }

    /**
     * Checks that the arrangement parser extracts arrangement constants into PrimaryAlignment.
     */
    @ParameterizedTest(name = "extracts {0} into PrimaryAlignment {1}")
    @CsvSource(
        "Arrangement.Center, CENTER",
        "Arrangement.SpaceBetween, SPACE_BETWEEN",
        "Arrangement.SpaceAround, SPACE_AROUND",
        "Arrangement.SpaceEvenly, SPACE_EVENLY",
        "Arrangement.Bottom, END",
        "Arrangement.Top, START"
    )
    fun `extracts arrangement constants into PrimaryAlignment`(
        arrangementConstant: String,
        expectedAlignment: PrimaryAlignment,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column(verticalArrangement = $arrangementConstant) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(IrValue.Known(expectedAlignment), result.alignment)
    }

    /**
     * Checks that the arrangement parser returns default values when arrangement argument is missing.
     */
    @Test
    fun `returns default values when arrangement argument is missing`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(0f), result.spacing.knownValue())
        assertEquals(IrValue.Known(PrimaryAlignment.START), result.alignment)
    }

    /**
     * Checks that the arrangement parser extracts spacedBy with positional alignment argument.
     */
    @Test
    fun `extracts spacedBy with positional alignment argument`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing.knownValue())
        assertEquals(IrValue.Known(PrimaryAlignment.CENTER), result.alignment)
    }

    /**
     * Checks that the arrangement parser extracts spacedBy with reversed named arguments.
     */
    @Test
    fun `extracts spacedBy with reversed named arguments`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column(verticalArrangement = Arrangement.spacedBy(alignment = Alignment.Bottom, space = 24.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(24f), result.spacing.knownValue())
        assertEquals(IrValue.Known(PrimaryAlignment.END), result.alignment)
    }

    /**
     * Checks that `Arrangement.Absolute.*` constants map to LTR horizontal alignments and remain
     * unknown on a vertical axis.
     */
    @ParameterizedTest(name = "Arrangement.Absolute.{0} -> {1}")
    @CsvSource(
        "Left, START",
        "Right, END",
        "Center, CENTER",
        "SpaceBetween, SPACE_BETWEEN",
        "SpaceAround, SPACE_AROUND",
        "SpaceEvenly, SPACE_EVENLY"
    )
    fun `extracts Arrangement Absolute horizontal alignments`(
        constant: String,
        expected: PrimaryAlignment,
        psi: PsiTestEnvironment
    ) {
        val rowCall = psi.parseCall("Row(horizontalArrangement = Arrangement.Absolute.$constant) {}")
        assertEquals(IrValue.Known(expected), ComposeArrangementParser.parse(rowCall, "horizontalArrangement").alignment)

        val colCall = psi.parseCall("Column(verticalArrangement = Arrangement.Absolute.$constant) {}")
        assertIs<IrValue.Unknown>(ComposeArrangementParser.parse(colCall, "verticalArrangement").alignment)
    }

    /**
     * Checks that `Arrangement.Absolute.spacedBy(12.dp)` extracts the gap and default start alignment.
     */
    @Test
    fun `extracts Arrangement Absolute spacedBy`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("Row(horizontalArrangement = Arrangement.Absolute.spacedBy(12.dp)) {}")

        val result = ComposeArrangementParser.parse(call, "horizontalArrangement")

        assertEquals(Spacing.Uniform(12f), result.spacing.knownValue())
        assertEquals(IrValue.Known(PrimaryAlignment.START), result.alignment)
    }
}
