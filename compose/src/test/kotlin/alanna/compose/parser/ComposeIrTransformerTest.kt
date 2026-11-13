package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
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
class ComposeIrTransformerTest {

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
    fun `transforms Column primitive into ContainerNode with VERTICAL direction`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "ColumnScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun ColumnScreen() {
                Column {}
            }
            """
        )

        assertTrue(root is ContainerNode)
        assertEquals(LayoutDirection.VERTICAL, (root as ContainerNode).direction)
    }

    @Test
    fun `transforms Row primitive into ContainerNode with HORIZONTAL direction`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "RowScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Row

            @Composable
            fun RowScreen() {
                Row {}
            }
            """
        )

        assertTrue(root is ContainerNode)
        assertEquals(LayoutDirection.HORIZONTAL, (root as ContainerNode).direction)
    }

    @Test
    fun `transforms Box primitive into ContainerNode with STACK direction`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "BoxScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Box

            @Composable
            fun BoxScreen() {
                Box {}
            }
            """
        )

        assertTrue(root is ContainerNode)
        assertEquals(LayoutDirection.STACK, (root as ContainerNode).direction)
    }

    @Test
    fun `transforms Text primitive into TextNode with text content`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "TextScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun TextScreen() {
                Text(text = "Welcome to Alanna")
            }
            """
        )

        assertTrue(root is TextNode)
        assertEquals("Welcome to Alanna", (root as TextNode).text)
    }

    @Test
    fun `transforms Spacer primitive into LeafNode with LeafKind SPACER`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "SpacerScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.ui.Modifier

            @Composable
            fun SpacerScreen() {
                Column {
                    Spacer(modifier = Modifier)
                }
            }
            """
        )

        val column = root as ContainerNode
        assertEquals(1, column.children.size)
        val spacer = column.children.first() as LeafNode
        assertEquals(LeafKind.SPACER, spacer.kind)
        assertTrue(spacer.isSpacer)
    }

    @Test
    fun `preserves exact SourceLocation file line and column on parsed nodes`(@TempDir tempDir: Path) {
        val parsed = createParsedFile(
            tempDir,
            "LocationScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LocationScreen() {
                Column {
                    Text("Headline")
                }
            }
            """
        )
        val resolution = resolver.resolve(parsed)
        val root = transformer.transform(parsed, resolution) as ContainerNode

        val textNode = root.children.first() as TextNode
        assertNotNull(textNode.sourceLocation)
        assertEquals(parsed.filePath.toString(), textNode.sourceLocation?.file)
        assertEquals(9, textNode.sourceLocation?.line)
        assertEquals(9, textNode.sourceLocation?.column)
    }

    @Test
    fun `recursively inlines intra-file helper composables into parent container`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "InliningScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun InliningScreen() {
                Column {
                    HeaderSection()
                }
            }

            @Composable
            private fun HeaderSection() {
                Text("Inlined Header")
            }
            """
        )

        val column = root as ContainerNode
        assertEquals(1, column.children.size)
        val inlinedText = column.children.first() as TextNode
        assertEquals("Inlined Header", inlinedText.text)
    }

    @Test
    fun `breaks recursion cycles gracefully with placeholder node`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "CycleScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun CycleScreen() {
                Column {
                    RecursiveA()
                }
            }

            @Composable
            fun RecursiveA() {
                RecursiveA()
            }
            """
        )

        val column = root as ContainerNode
        assertEquals(1, column.children.size)
        val cycleNode = column.children.first() as LeafNode
        assertEquals(LeafKind.GENERIC, cycleNode.kind)
        assertTrue(cycleNode.name?.contains("recursive") == true)
    }

    @Test
    fun `filters out non-UI statements from container body`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "LogicScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LogicScreen() {
                Column {
                    val count = 42
                    Text("Only UI Node")
                }
            }
            """
        )

        val column = root as ContainerNode
        assertEquals(1, column.children.size)
        assertEquals("Only UI Node", (column.children.first() as TextNode).text)
    }

    @Test
    fun `creates generic LeafNode for unknown PascalCase UI calls`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "UnknownUiScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun UnknownUiScreen() {
                Column {
                    ExternalAvatarBadge()
                }
            }
            """
        )

        val column = root as ContainerNode
        assertEquals(1, column.children.size)
        val unknownLeaf = column.children.first() as LeafNode
        assertEquals(LeafKind.GENERIC, unknownLeaf.kind)
        assertEquals("ExternalAvatarBadge", unknownLeaf.name)
    }
}
