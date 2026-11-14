package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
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
class LazyListHandlerTest {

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
    fun `transforms LazyColumn into ContainerNode with VERTICAL direction and spacing`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "LazyColumnScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun LazyColumnScreen() {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item {
                        Text("Header")
                    }
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val container = root as ContainerNode
        assertEquals(LayoutDirection.VERTICAL, container.direction)
        assertEquals(Spacing.Uniform(16f), container.spacing)
        assertEquals(1, container.children.size)
        assertTrue(container.children[0] is TextNode)
        assertEquals("Header", (container.children[0] as TextNode).text)
    }

    @Test
    fun `extracts single template item from items declaration`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "ItemsScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ItemsScreen() {
                LazyColumn {
                    items(listOf("A", "B", "C")) { item ->
                        Text(item)
                    }
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val container = root as ContainerNode
        assertEquals(1, container.children.size)
        assertTrue(container.children[0] is TextNode)
    }

    @Test
    fun `extracts both header item and templated items in order`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "CompositeListScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun CompositeListScreen() {
                LazyColumn {
                    item {
                        Text("List Title")
                    }
                    items(listOf("1", "2")) {
                        Text("List Row")
                    }
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val container = root as ContainerNode
        assertEquals(2, container.children.size)
        assertEquals("List Title", (container.children[0] as TextNode).text)
        assertEquals("List Row", (container.children[1] as TextNode).text)
    }

    @Test
    fun `transforms LazyRow into ContainerNode with HORIZONTAL direction`(@TempDir tempDir: Path) {
        val root = createAndTransform(
            tempDir,
            "LazyRowScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.lazy.LazyRow
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun LazyRowScreen() {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("Card 1")
                    }
                }
            }
            """
        )

        assertTrue(root is ContainerNode)
        val container = root as ContainerNode
        assertEquals(LayoutDirection.HORIZONTAL, container.direction)
        assertEquals(Spacing.Uniform(8f), container.spacing)
        assertEquals(1, container.children.size)
    }
}
