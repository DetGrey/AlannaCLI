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
    fun `supportedCallees contains Column Row and Box`() {
        assertEquals(setOf("Column", "Row", "Box"), handler.supportedCallees)
    }

    @ParameterizedTest(name = "transforms empty {0} into ContainerNode with direction {1}")
    @CsvSource(
        "Column, VERTICAL",
        "Row, HORIZONTAL",
        "Box, STACK"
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
        assertTrue(container.children.isEmpty())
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
