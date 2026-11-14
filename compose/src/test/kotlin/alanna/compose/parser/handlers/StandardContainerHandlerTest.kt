package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [StandardContainerHandler], verifying container dispatching and callee guards.
 */
@ExtendWith(PsiTestExtension::class)
class StandardContainerHandlerTest {

    private val handler = StandardContainerHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    @Test
    fun `supportedCallees contains Column Row Box FlowRow and FlowColumn`() {
        assertEquals(setOf("Column", "Row", "Box", "FlowRow", "FlowColumn"), handler.supportedCallees)
    }

    @ParameterizedTest(name = "transforms empty {0} into ContainerNode with direction {1}")
    @CsvSource(
        "Column, VERTICAL",
        "Row, HORIZONTAL",
        "Box, STACK",
        "FlowRow, HORIZONTAL",
        "FlowColumn, VERTICAL"
    )
    fun `transforms empty container calls into ContainerNode`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "$calleeName {}")
        val context = TransformContext(
            filePath = tempDir.resolve("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

        val nodes = handler.handle(call, dummyLocation, context)
        assertEquals(1, nodes.size)
        val container = assertInstanceOf(ContainerNode::class.java, nodes.first())
        assertEquals(expectedDirection, container.direction)
        assertEquals(calleeName, container.name)
        assertTrue(container.children.isEmpty())
    }

    @Test
    fun `extracts spacing from horizontalArrangement on FlowRow`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FlowRowSpacingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.FlowRow
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun FlowRowSpacingScreen() {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Item")
                }
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(alanna.core.ir.Spacing.Uniform(12f), container.spacing)
    }

    @Test
    fun `returns empty list when callee is not supported`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "LazyColumn {}")
        val context = TransformContext(
            filePath = tempDir.resolve("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

        val nodes = handler.handle(call, dummyLocation, context)
        assertTrue(nodes.isEmpty())
    }
}
