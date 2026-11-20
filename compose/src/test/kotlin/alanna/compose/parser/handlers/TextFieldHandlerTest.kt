package alanna.compose.parser.handlers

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
 * Unit tests for [TextFieldHandler], verifying placeholder/label extraction, leading/trailing icons,
 * and outline styling across `TextField` and `OutlinedTextField`.
 */
@ExtendWith(PsiTestExtension::class)
class TextFieldHandlerTest {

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

        val field = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(calleeName, field.name)
        assertEquals(LayoutDirection.HORIZONTAL, field.direction)
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)), field.alignment)
        assertEquals(1, field.children.size)
        val text = assertInstanceOf(TextNode::class.java, field.children.first())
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

        val field = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, field.children.size)
        val text = assertInstanceOf(TextNode::class.java, field.children.first())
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

        val field = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(3, field.children.size)
        val leadingIcon = assertInstanceOf(LeafNode::class.java, field.children[0])
        val placeholderText = assertInstanceOf(TextNode::class.java, field.children[1])
        val trailingIcon = assertInstanceOf(LeafNode::class.java, field.children[2])

        assertEquals("Icon", leadingIcon.name)
        assertEquals("Search...", placeholderText.text)
        assertEquals("Icon", trailingIcon.name)
    }

    /**
     * Checks that the handler OutlinedTextField applies default 1dp border and 8dp corner radius.
     */
    @Test
    fun `OutlinedTextField applies default 1dp border and 8dp corner radius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "DefaultOutlinedScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun DefaultOutlinedScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    placeholder = { Text("Input") }
                )
            }
            """
        )

        val field = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(CornerRadius.all(8f), field.style.cornerRadius)
        assertNotNull(field.style.border)
        assertEquals(1f, field.style.border?.widthDp)
        assertEquals(ColorValue.TokenRef("outline"), field.style.border?.color)
    }
}
