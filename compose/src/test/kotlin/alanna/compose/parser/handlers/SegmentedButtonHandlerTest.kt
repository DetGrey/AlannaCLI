package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [SegmentedButtonHandler] covering single-choice and multi-choice segmented button rows.
 */
@ExtendWith(PsiTestExtension::class)
class SegmentedButtonHandlerTest {

    /**
     * Verifies that segmented button rows distribute equal weight across `SegmentedButton` children
     * and extract each segment's `icon` and `label` with 8dp spacing and 40dp minimum height.
     */
    @ParameterizedTest(name = "{0} extracts equal-width SegmentedButton segments")
    @ValueSource(strings = ["SingleChoiceSegmentedButtonRow", "MultiChoiceSegmentedButtonRow"])
    fun `extracts equal-width segmented buttons with icon and label`(
        rowCallee: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${rowCallee}Screen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Check
            import androidx.compose.material3.$rowCallee
            import androidx.compose.material3.Icon
            import androidx.compose.material3.SegmentedButton
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${rowCallee}Screen() {
                $rowCallee {
                    SegmentedButton(
                        selected = true,
                        onClick = {},
                        shape = shape,
                        icon = { Icon(Icons.Filled.Check, contentDescription = null) },
                        label = { Text("Daily") }
                    )
                    SegmentedButton(
                        selected = false,
                        onClick = {},
                        shape = shape,
                        label = { Text("Weekly") }
                    )
                }
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals(rowCallee, row.name)
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals(listOf(1f, 1f), row.children.map { it.constraints.weight.knownValue()?.value?.knownValue() })

        val first = assertIs<ContainerNode>(row.children[0])
        assertEquals(2, first.children.size)
        assertIs<LeafNode>(first.children[0])
        assertEquals("Daily", assertIs<TextNode>(first.children[1]).text)
        assertEquals(IrValue.Known(Spacing.Uniform(8f)), first.spacing)
        assertEquals(40f, first.constraints.minHeight.knownValue()?.valueDp?.knownValue())
    }
}
