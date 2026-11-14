package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.TextNode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StyledContainerHandlerTest {

    private lateinit var envManager: PsiEnvironmentManager
    private lateinit var fileParser: KotlinFileParser
    private val resolver = TargetComposableResolver()
    private val transformer = ComposeIrTransformer()

    @BeforeAll
    fun setUp() {
        envManager = PsiEnvironmentManager()
        fileParser = KotlinFileParser(envManager)
    }

    @AfterAll
    fun tearDown() {
        envManager.close()
    }

    private fun createAndTransform(tempDir: Path, fileName: String, content: String) =
        createParsedFile(tempDir, fileName, content).let { parsed ->
            val resolution = resolver.resolve(parsed)
            transformer.transform(parsed, resolution)
        }

    private fun createParsedFile(tempDir: Path, fileName: String, content: String): ParsedKotlinFile {
        val file = tempDir.resolve(fileName)
        Files.writeString(file, content.trimIndent())
        return fileParser.parseFile(file)
    }

    @Test
    fun `transforms Card with RoundedCornerShape into ContainerNode with CornerRadius`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "CardScreen.kt",
            """
            package test
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Card
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun CardScreen() {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Text("Inside Card")
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val card = root as ContainerNode
        assertEquals("Card", card.name)
        assertEquals(CornerRadius.all(16f), card.style.cornerRadius)
        assertEquals(1, card.children.size)
        assertTrue(card.children[0] is TextNode)
    }

    @Test
    fun `transforms OutlinedCard with default 1dp BorderStroke`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "OutlinedCardScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedCard
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun OutlinedCardScreen() {
                OutlinedCard {
                    Text("Outlined")
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val card = root as ContainerNode
        assertEquals("OutlinedCard", card.name)
        assertNotNull(card.style.border)
        assertEquals(1f, card.style.border?.widthDp)
    }

    @Test
    fun `transforms Surface with color parameter into ContainerNode with BackgroundStyle Solid`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "SurfaceScreen.kt",
            """
            package test
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.graphics.Color

            @Composable
            fun SurfaceScreen() {
                Surface(color = Color.White) {
                    Text("White Surface")
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val surface = root as ContainerNode
        assertEquals("Surface", surface.name)
        assertTrue(surface.style.background is BackgroundStyle.Solid)
        val solid = surface.style.background as BackgroundStyle.Solid
        assertEquals(ColorValue.Literal("#FFFFFFFF"), solid.color)
    }
}
