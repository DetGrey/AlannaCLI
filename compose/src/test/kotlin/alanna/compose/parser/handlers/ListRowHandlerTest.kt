package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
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
 * Unit tests for [ListRowHandler], verifying the slot order, padding, spacing, minimum sizes and
 * background that `ListItem` and `DropdownMenuItem` get from Material 3 1.4.0.
 */
@ExtendWith(PsiTestExtension::class)
class ListRowHandlerTest {

    /** Transforms a screen whose root is [call] and returns the root container. */
    private fun transform(psi: PsiTestEnvironment, tempDir: Path, call: String): ContainerNode =
        assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "RowScreen.kt", """
                @Composable
                fun RowScreen() {
                    $call
                }
            """)
        )

    /** Describes a node by its text or its name, e.g. `Home` or `ListItem texts`. */
    private fun label(node: LayoutNode): String = (node as? TextNode)?.text ?: node.name.orEmpty()

    /** `ListItem` places the leading slot, a column of the texts and the trailing slot in a row. */
    @Test
    fun `reads ListItem slots into a row with a text column`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, """
            ListItem(
                headlineContent = { Text("Title") },
                leadingContent = { Text("L") },
                trailingContent = { Text("T") }
            )
        """)

        assertEquals(listOf("L", "ListItem texts", "T"), row.children.map(::label))
    }

    /**
     * The number of text lines sets the vertical padding and the minimum height. Two lines are
     * unknown, because the supporting text may wrap.
     */
    @ParameterizedTest(name = "{0} -> top padding {1}, min height {2}")
    @CsvSource(
        delimiter = ';',
        value = [
            "headlineContent = { Text(\"A\") }; 8; 56",
            "headlineContent = { Text(\"A\") }, overlineContent = { Text(\"O\") }, supportingContent = { Text(\"S\") }; 12; 88",
            "headlineContent = { Text(\"A\") }, supportingContent = { Text(\"S\") }; ; "
        ]
    )
    fun `sets ListItem padding and height from the number of lines`(
        arguments: String,
        topDp: Float?,
        minHeightDp: Float?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, "ListItem($arguments)")

        val padding = row.padding.knownValue()
        // A known padding is a plain number; an unknown one is kept as a contribution on the edge.
        val top = padding?.takeIf { PaddingEdge.TOP !in it.contributions }?.topDp
        assertEquals(topDp to minHeightDp, top to row.constraints.minHeight.knownValue()?.valueDp?.knownValue())
    }

    /** `ListItem` has 16dp at the sides, 16dp between slots and a `surface` background. */
    @Test
    fun `gives ListItem the Material side padding, spacing and background`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, "ListItem(headlineContent = { Text(\"A\") })")

        assertEquals(
            Triple(16f to 16f, Spacing.Uniform(16f), BackgroundStyle.Solid(ColorValue.TokenRef("surface"))),
            Triple(
                row.padding.knownValue()?.let { it.startDp to it.endDp },
                row.spacing.knownValue(),
                row.style.background.knownValue()
            )
        )
    }

    /** The text of a `DropdownMenuItem` takes the free width, so a trailing icon ends up at the end. */
    @Test
    fun `lets the DropdownMenuItem text fill the free width`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, "DropdownMenuItem(text = { Text(\"Home\") }, onClick = {}, trailingIcon = { Text(\"T\") })")

        assertEquals(IrValue.Known(SizingRule.FILL()), row.children.first().constraints.horizontal)
    }

    /** A positional text slot, `DropdownMenuItem({ Text("Home") }, onClick)`, is read too. */
    @Test
    fun `reads a positional DropdownMenuItem text`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, "DropdownMenuItem({ Text(\"Home\") }, {})")

        assertEquals(listOf("Home"), row.children.map(::label))
    }

    /** `DropdownMenuItem` is at least 48dp tall and between 112dp and 280dp wide. */
    @Test
    fun `gives DropdownMenuItem the Material size bounds`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, "DropdownMenuItem(text = { Text(\"Home\") }, onClick = {})")

        val constraints = row.constraints
        assertEquals(
            listOf(48f, 112f, 280f),
            listOf(constraints.minHeight, constraints.minWidth, constraints.maxWidth).map { it.knownValue()?.valueDp?.knownValue() }
        )
    }
}
