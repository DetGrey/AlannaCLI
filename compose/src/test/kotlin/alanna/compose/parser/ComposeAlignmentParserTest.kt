package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.transform.flattenRedundantBoxes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Column(horizontalAlignment = $alignmentConstant) {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(expectedAlignment.knownOrUnknown(), result)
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Box(contentAlignment = $alignmentConstant) {}"
        )

        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)

        assertEquals(expectedPrimary.knownOrUnknown(), alignment.primary)
        assertEquals(expectedCounter.knownOrUnknown(), alignment.counter)
    }

    /**
     * Checks that the alignment parser returns CounterAlignment START as fallback when parameter is omitted.
     */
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

        val box = assertInstanceOf(ContainerNode::class.java, root.flattenRedundantBoxes())
        assertEquals(vertical.knownOrUnknown(), box.alignment.primary)
    }
}
