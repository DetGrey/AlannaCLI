package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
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
 * Unit tests for [TextHandler], verifying argument resolution and callee guards.
 */
@ExtendWith(PsiTestExtension::class)
class TextHandlerTest {

    private val handler = TextHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    @ParameterizedTest(name = "extracts text from {0}")
    @CsvSource(
        "'Text(\"Hello Positional\")', 'Hello Positional'",
        "'Text(text = \"Hello Named\")', 'Hello Named'",
        "'Text()', ''"
    )
    fun `extracts raw text from positional or named text parameter`(
        callCode: String,
        expectedText: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, callCode)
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
        val textNode = assertInstanceOf(TextNode::class.java, nodes.first())
        assertEquals(expectedText, textNode.text)
        assertEquals(14f, textNode.fontSizeSp)
    }

    @Test
    fun `returns empty list when callee is not Text`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "Button {}")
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
