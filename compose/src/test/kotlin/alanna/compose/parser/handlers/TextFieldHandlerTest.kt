package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [TextFieldHandler], verifying placeholder/label extraction, leading/trailing icons,
 * and outline styling across `TextField` and `OutlinedTextField`.
 */
@ExtendWith(PsiTestExtension::class)
class TextFieldHandlerTest {

    private val handler = TextFieldHandler()

    /**
     * Checks that the handler transforms text field variants into horizontal container.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and START alignment")
    @ValueSource(strings = ["TextField", "OutlinedTextField"])
    fun `transforms text field variants into horizontal container`(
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
                    value = "",
                    onValueChange = {},
                    placeholder = { Text("Enter text...") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(calleeName, field.name)
        assertEquals(LayoutDirection.HORIZONTAL, field.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)), field.alignment)
        assertEquals(1, field.children.size)
        val text = assertIs<TextNode>(field.children.first())
        assertEquals("Enter text...", text.text)
    }

    /**
     * Checks that the handler extracts label slot when placeholder is absent.
     */
    @Test
    fun `extracts label slot when placeholder is absent`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LabelScreen.kt",
            """
            package test
            import androidx.compose.material3.TextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LabelScreen() {
                TextField(
                    value = "",
                    onValueChange = {},
                    label = { Text("Email Address") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(1, field.children.size)
        val text = assertIs<TextNode>(field.children.first())
        assertEquals("Email Address", text.text)
    }

    /**
     * Checks that the handler extracts leading and trailing icons in sequential order around placeholder.
     */
    @Test
    fun `extracts leading and trailing icons in sequential order around placeholder`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "IconFieldScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun IconFieldScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    leadingIcon = { Icon() },
                    placeholder = { Text("Search...") },
                    trailingIcon = { Icon() }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(3, field.children.size)
        val leadingIcon = assertIs<LeafNode>(field.children[0])
        val placeholderText = assertIs<TextNode>(field.children[1])
        val trailingIcon = assertIs<LeafNode>(field.children[2])

        assertEquals("Icon", leadingIcon.name)
        assertEquals("Search...", placeholderText.text)
        assertEquals("Icon", trailingIcon.name)
    }

    /**
     * Checks that the handler OutlinedTextField keeps component shape and focus dependent border unknown.
     */
    @Test
    fun `OutlinedTextField keeps component shape and focus dependent border unknown`(
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, """OutlinedTextField(value = "", onValueChange = {}, placeholder = { Text("Input") })""").single()

        val field = assertIs<ContainerNode>(root)
        assertIs<IrValue.Unknown>(field.style.cornerRadius)
        assertIs<IrValue.Unknown>(field.style.border)
    }

    /**
     * Verifies that a filled OutlinedTextField with a static value and label emits a vertical
     * container with the label above the value text and unknown internal spacing.
     */
    @Test
    fun `emits vertical label and value stack for filled text field without icons`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FilledTextFieldScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FilledTextFieldScreen() {
                OutlinedTextField(
                    value = "alex@example.com",
                    onValueChange = {},
                    label = { Text("Email") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, field.direction.knownValue())
        assertIs<IrValue.Unknown>(field.spacing)
        assertEquals(2, field.children.size)
        assertEquals("Email", assertIs<TextNode>(field.children[0]).text)
        assertEquals("alex@example.com", assertIs<TextNode>(field.children[1]).text)
    }

    /**
     * Verifies that a dynamic-value text field with a conditional label emits a ChoiceNode with
     * both the filled vertical layout and the empty single-text layout.
     */
    @Test
    fun `emits filled and empty choice for dynamic value with conditional label`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ConditionalLabelScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ConditionalLabelScreen(email: String, showLabel: Boolean) {
                OutlinedTextField(
                    value = email,
                    onValueChange = {},
                    label = if (showLabel) { { Text("Email") } } else null
                )
            }
            """
        )

        val choice = assertIs<alanna.core.ir.ChoiceNode>(root)
        assertEquals(2, choice.branches.size)
        val filled = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        assertEquals(LayoutDirection.VERTICAL, filled.direction.knownValue())
        assertEquals(2, filled.children.size)
        assertEquals("Email", assertIs<TextNode>(filled.children[0]).text)
        val empty = assertIs<ContainerNode>(choice.branches[1].nodes.single())
        assertEquals(LayoutDirection.HORIZONTAL, empty.direction.knownValue())
        assertEquals(1, empty.children.size)
    }

    /**
     * Verifies that `prefix` and `suffix` slots are included around the text in single-text layout.
     */
    @Test
    fun `includes prefix and suffix around text in single-text layout`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PrefixSuffixScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun PrefixSuffixScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    prefix = { Text("kr") },
                    placeholder = { Text("0") },
                    suffix = { Text(".00") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(listOf("kr", "0", ".00"), field.children.map { assertIs<TextNode>(it).text })
    }

    /**
     * Verifies that `supportingText` wraps the input box and supporting text in an undecorated
     * outer vertical container while keeping the field's style on the inner input box.
     */
    @Test
    fun `wraps field and supportingText in outer vertical container while keeping style on input box`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SupportingTextScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun SupportingTextScreen() {
                OutlinedTextField(
                    value = "42",
                    onValueChange = {},
                    label = { Text("Amount") },
                    prefix = { Text("$") },
                    supportingText = { Text("Required") }
                )
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, wrapper.direction.knownValue())
        assertEquals(IrValue.Absent, wrapper.style.background)
        assertEquals(IrValue.Absent, wrapper.style.border)
        assertEquals(2, wrapper.children.size)

        val inputBox = assertIs<ContainerNode>(wrapper.children[0])
        assertEquals(IrValue.Known(alanna.core.ir.SizingRule.FILL()), inputBox.constraints.horizontal)
        assertIs<IrValue.Unknown>(inputBox.style.border)
        assertEquals("Amount", assertIs<TextNode>(inputBox.children[0]).text)
        val valueRow = assertIs<ContainerNode>(inputBox.children[1])
        assertEquals(listOf("$", "42"), valueRow.children.map { assertIs<TextNode>(it).text })

        val supporting = assertIs<TextNode>(wrapper.children[1])
        assertEquals("Required", supporting.text)
    }
}
