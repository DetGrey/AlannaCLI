package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Unit tests for [ScaffoldHandler], verifying slot unpacking (topBar, content, bottomBar, floatingActionButton)
 * into a canonical vertical container.
 */
@ExtendWith(PsiTestExtension::class)
class ScaffoldHandlerTest {

    @Test
    fun `transforms Scaffold into vertical ContainerNode with sequential slot layout`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "MainScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun MainScaffoldScreen() {
                Scaffold(
                    topBar = { Text("Top Header") },
                    bottomBar = { Text("Bottom Navigation") }
                ) {
                    Text("Main Body")
                }
            }
            """
        )

        val scaffold = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals("Scaffold", scaffold.name)
        assertEquals(LayoutDirection.VERTICAL, scaffold.direction.knownValue())
        assertEquals(3, scaffold.children.size)

        val topBarNode = assertInstanceOf(TextNode::class.java, scaffold.children[0])
        val contentNode = assertInstanceOf(TextNode::class.java, scaffold.children[1])
        val bottomBarNode = assertInstanceOf(TextNode::class.java, scaffold.children[2])

        assertEquals("Top Header", topBarNode.text)
        assertEquals("Main Body", contentNode.text)
        assertEquals("Bottom Navigation", bottomBarNode.text)
    }

    @Test
    fun `extracts floatingActionButton slot sequentially after bottomBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FabScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FabScaffoldScreen() {
                Scaffold(
                    floatingActionButton = { Text("FAB") }
                ) {
                    Text("Body")
                }
            }
            """
        )

        val scaffold = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(2, scaffold.children.size)

        val contentNode = assertInstanceOf(TextNode::class.java, scaffold.children[0])
        val fabNode = assertInstanceOf(TextNode::class.java, scaffold.children[1])

        assertEquals("Body", contentNode.text)
        assertEquals("FAB", fabNode.text)
    }
}
