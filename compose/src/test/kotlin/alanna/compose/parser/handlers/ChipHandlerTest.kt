package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.core.ir.IrValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

/**
 * Unit tests for [ChipHandler], verifying label extraction, leading/trailing icons,
 * 8dp corner radius, and outline border across Material 3 chips.
 */
@ExtendWith(PsiTestExtension::class)
class ChipHandlerTest {

    /**
     * Checks that the handler transforms chip variants into horizontal container with centered alignment.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and CENTER alignment")
    @ValueSource(
        strings = [
            "AssistChip",
            "FilterChip",
            "InputChip",
            "SuggestionChip"
        ]
    )
    fun `transforms chip variants into horizontal container with centered alignment`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    onClick = {},
                    label = { Text("Trending") }
                )
            }
            """
        )

        val chip = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(calleeName, chip.name)
        assertEquals(LayoutDirection.HORIZONTAL, chip.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)), chip.alignment)
        assertEquals(1, chip.children.size)
        val label = assertInstanceOf(TextNode::class.java, chip.children.first())
        assertEquals("Trending", label.text)
    }

    /**
     * Checks that the handler extracts leading and trailing icons sequentially around label.
     */
    @Test
    fun `extracts leading and trailing icons sequentially around label`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FilterChipScreen.kt",
            """
            package test
            import androidx.compose.material3.FilterChip
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FilterChipScreen() {
                FilterChip(
                    selected = true,
                    onClick = {},
                    leadingIcon = { Icon() },
                    label = { Text("Active Filter") },
                    trailingIcon = { Icon() }
                )
            }
            """
        )

        val chip = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(3, chip.children.size)

        val leading = assertInstanceOf(LeafNode::class.java, chip.children[0])
        val label = assertInstanceOf(TextNode::class.java, chip.children[1])
        val trailing = assertInstanceOf(LeafNode::class.java, chip.children[2])

        assertEquals("Icon", leading.name)
        assertEquals("Active Filter", label.text)
        assertEquals("Icon", trailing.name)
    }

    /**
     * Checks that the handler applies default 8dp corner radius and 1dp outline border.
     */
    @Test
    fun `applies default 8dp corner radius and 1dp outline border`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "DefaultChipScreen.kt",
            """
            package test
            import androidx.compose.material3.AssistChip
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun DefaultChipScreen() {
                AssistChip(
                    onClick = {},
                    label = { Text("Assist") }
                )
            }
            """
        )

        val chip = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(CornerRadius.all(8f), chip.style.cornerRadius.knownValue())
        assertNotNull(chip.style.border.knownValue())
        assertEquals(1f, chip.style.border.knownValue()?.widthDp?.knownValue())
        assertEquals(ColorValue.TokenRef("outline"), chip.style.border.knownValue()?.color?.knownValue())
    }

    /**
     * Checks that the handler applies default padding for chip with and without leading icon.
     */
    @Test
    fun `applies default padding for chip with and without leading icon`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ChipPaddingScreen.kt",
            """
            package test
            import androidx.compose.material3.AssistChip
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun ChipPaddingScreen() {
                Column {
                    AssistChip(
                        onClick = {},
                        label = { Text("No Icon") }
                    )
                    AssistChip(
                        onClick = {},
                        leadingIcon = { Icon() },
                        label = { Text("With Icon") }
                    )
                }
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        val chipNoIcon = assertInstanceOf(ContainerNode::class.java, column.children[0])
        val chipWithIcon = assertInstanceOf(ContainerNode::class.java, column.children[1])

        assertEquals(
            PaddingValues(startDp = 16f, topDp = 8f, endDp = 16f, bottomDp = 8f),
            chipNoIcon.padding.knownValue()
        )
        assertEquals(
            PaddingValues(startDp = 8f, topDp = 8f, endDp = 16f, bottomDp = 8f),
            chipWithIcon.padding.knownValue()
        )
    }
}
