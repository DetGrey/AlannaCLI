package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.ContainerNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VisualLeafHandlerTest {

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
    fun `transforms Icon into LeafNode with LeafKind ICON`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "IconScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.runtime.Composable

            @Composable
            fun IconScreen() {
                Icon()
            }
            """
        )

        assertTrue(root is LeafNode)
        val leaf = root as LeafNode
        assertEquals(LeafKind.ICON, leaf.kind)
        assertTrue(leaf.isIcon)
        assertEquals("Icon", leaf.name)
    }

    @Test
    fun `transforms Image into LeafNode with LeafKind IMAGE`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "ImageScreen.kt",
            """
            package test
            import androidx.compose.foundation.Image
            import androidx.compose.runtime.Composable

            @Composable
            fun ImageScreen() {
                Image()
            }
            """
        )

        assertTrue(root is LeafNode)
        val leaf = root as LeafNode
        assertEquals(LeafKind.IMAGE, leaf.kind)
        assertTrue(leaf.isImage)
        assertEquals("Image", leaf.name)
    }

    @Test
    fun `transforms Divider and HorizontalDivider into LeafNode with LeafKind DIVIDER`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "DividerScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Divider
            import androidx.compose.material3.HorizontalDivider
            import androidx.compose.runtime.Composable

            @Composable
            fun DividerScreen() {
                Column {
                    Divider()
                    HorizontalDivider()
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val container = root as ContainerNode
        assertEquals(2, container.children.size)

        val first = container.children[0] as LeafNode
        assertEquals(LeafKind.DIVIDER, first.kind)
        assertTrue(first.isDivider)

        val second = container.children[1] as LeafNode
        assertEquals(LeafKind.DIVIDER, second.kind)
        assertTrue(second.isDivider)
    }

    @Test
    fun `transforms Spacer into LeafNode with LeafKind SPACER`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "SpacerScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.runtime.Composable

            @Composable
            fun SpacerScreen() {
                Spacer()
            }
            """
        )

        assertTrue(root is LeafNode)
        val leaf = root as LeafNode
        assertEquals(LeafKind.SPACER, leaf.kind)
        assertTrue(leaf.isSpacer)
        assertEquals("Spacer", leaf.name)
    }
}
