package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.transform.flattenRedundantBoxes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [ComposeAlignmentParser], verifying counter and box alignment extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeAlignmentParserTest {

    /**
     * Checks that the alignment parser extracts counter alignment from alignment expression.
     */
    @ParameterizedTest(name = "extracts {0} into CounterAlignment {1}")
    @CsvSource(
        "Alignment.CenterHorizontally, CENTER",
        "Alignment.End, END",
        "Alignment.Start, START",
        "Alignment.CenterVertically, ",
        "Alignment.Top, ",
        "Alignment.Bottom, ",
        "Alignment.Center, ",
        "UnknownAlignment, "
    )
    fun `extracts counter alignment from alignment expression`(
        alignmentConstant: String,
        expectedAlignment: CounterAlignment?,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column(horizontalAlignment = $alignmentConstant) {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment", declarations = emptyMap())

        val expected = expectedAlignment?.let { IrValue.Known(it) }
            ?: IrValue.Unknown("Unknown horizontalAlignment counter alignment")
        assertEquals(expected, result)
    }

    /**
     * Checks that the alignment parser extracts Box contentAlignment into Primary and Counter alignments.
     */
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
        "Alignment.Unrecognized, , "
    )
    fun `extracts Box contentAlignment into Primary and Counter alignments`(
        alignmentConstant: String,
        expectedPrimary: PrimaryAlignment?,
        expectedCounter: CounterAlignment?,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Box(contentAlignment = $alignmentConstant) {}"
        )

        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call, declarations = emptyMap())

        val expPrimary = expectedPrimary?.let { IrValue.Known(it) }
            ?: IrValue.Unknown("Unknown Box primary alignment")
        val expCounter = expectedCounter?.let { IrValue.Known(it) }
            ?: IrValue.Unknown("Unknown Box counter alignment")

        assertEquals(expPrimary, alignment.primary)
        assertEquals(expCounter, alignment.counter)
    }

    /**
     * Checks that the alignment parser returns CounterAlignment START as fallback when parameter is omitted.
     */
    @Test
    fun `returns CounterAlignment START as fallback when parameter is omitted`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Column {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment", declarations = emptyMap())

        assertEquals(IrValue.Known(CounterAlignment.START), result)
    }

    /**
     * Checks that the alignment parser preserves a Box when its content placement can affect the child.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Box(Modifier, Alignment.BottomEnd) | END",
            "Box(contentAlignment = anchor) | CENTER",
            "Box(Modifier, getAlignment()) | "
        ]
    )
    fun `preserves a Box when its content placement can affect the child`(
        boxCall: String,
        vertical: PrimaryAlignment?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "BoxAlignmentScreen.kt", """
            @Composable
            fun BoxAlignmentScreen() {
                val anchor = Alignment.Center
                $boxCall { Text("Item") }
            }
        """)

        val box = assertIs<ContainerNode>(root.flattenRedundantBoxes().node)
        val expected = vertical?.let { IrValue.Known(it) } ?: IrValue.Unknown("Unknown Box primary alignment")
        assertEquals(expected, box.alignment.primary)
    }
}
