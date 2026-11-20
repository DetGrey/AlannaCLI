package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.core.ir.IrValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.LayoutDirection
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
 * Unit tests for [ButtonHandler], verifying button transformation, alignment, styling, and child extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ButtonHandlerTest {

    /**
     * Checks that the handler transforms all button variants into horizontal container with centered alignment.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and CENTER alignment")
    @ValueSource(
        strings = [
            "Button",
            "ElevatedButton",
            "FilledTonalButton",
            "OutlinedButton",
            "TextButton",
            "IconButton",
            "FloatingActionButton",
            "SmallFloatingActionButton",
            "LargeFloatingActionButton",
            "ExtendedFloatingActionButton"
        ]
    )
    fun `transforms all button variants into horizontal container with centered alignment`(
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
                $calleeName(onClick = {}) {
                    Text("Action")
                }
            }
            """
        )

        val button = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(calleeName, button.name)
        assertEquals(LayoutDirection.HORIZONTAL, button.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)), button.alignment)
        assertEquals(1, button.children.size)
        val text = assertInstanceOf(TextNode::class.java, button.children.first())
        assertEquals("Action", text.text)
    }

    /**
     * Checks that the handler transforms OutlinedButton with default 1dp outline border.
     */
    @Test
    fun `transforms OutlinedButton with default 1dp outline border`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "OutlinedBtnScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedButton
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun OutlinedBtnScreen() {
                OutlinedButton(onClick = {}) {
                    Text("Cancel")
                }
            }
            """
        )

        val button = assertInstanceOf(ContainerNode::class.java, root)
        val border = button.style.border.knownValue()
        assertNotNull(border)
        assertEquals(1f, border?.widthDp?.knownValue())
        assertEquals(ColorValue.TokenRef("outline"), border?.color?.knownValue())
    }

    /**
     * Checks that the handler extracts custom shape parameter into cornerRadius.
     */
    @Test
    fun `extracts custom shape parameter into cornerRadius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CustomShapeBtnScreen.kt",
            """
            package test
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Button
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun CustomShapeBtnScreen() {
                Button(onClick = {}, shape = RoundedCornerShape(16.dp)) {
                    Text("Rounded")
                }
            }
            """
        )

        val button = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(CornerRadius.all(16f), button.style.cornerRadius.knownValue())
    }

    /**
     * Checks that the handler extracts containerColor from buttonColors into BackgroundStyle Solid.
     */
    @Test
    fun `extracts containerColor from buttonColors into BackgroundStyle Solid`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ColoredBtnScreen.kt",
            """
            package test
            import androidx.compose.material3.Button
            import androidx.compose.material3.ButtonDefaults
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.graphics.Color

            @Composable
            fun ColoredBtnScreen() {
                Button(
                    onClick = {},
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Blue)
                ) {
                    Text("Colored")
                }
            }
            """
        )

        val button = assertInstanceOf(ContainerNode::class.java, root)
        val solid = assertInstanceOf(BackgroundStyle.Solid::class.java, (button.style.background as IrValue.Known).value)
        assertNotNull(solid.color)
    }

    @Test
    fun `applies default padding for Button and TextButton` (
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "DefaultButtonPaddingScreen.kt",
            """
            package test
            import androidx.compose.material3.Button
            import androidx.compose.material3.Text
            import androidx.compose.material3.TextButton
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun DefaultButtonPaddingScreen() {
                Column {
                    Button(onClick = {}) { Text("Standard") }
                    TextButton(onClick = {}) { Text("Text") }
                }
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        val standardButton = assertInstanceOf(ContainerNode::class.java, column.children[0])
        val textButton = assertInstanceOf(ContainerNode::class.java, column.children[1])

        assertEquals(PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 8f), standardButton.padding.knownValue())
        assertEquals(PaddingValues.symmetric(horizontalDp = 12f, verticalDp = 8f), textButton.padding.knownValue())
    }

    @Test
    fun `extracts explicit contentPadding on Button` (
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ContentPaddingButtonScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.material3.Button
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun ContentPaddingButtonScreen() {
                Button(
                    onClick = {},
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Text("Custom")
                }
            }
            """
        )

        val button = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 4f), button.padding.knownValue())
    }
}
