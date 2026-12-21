package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [ModalBottomSheetHandler]: the sheet becomes a vertical overlay container that
 * holds its content.
 */
@ExtendWith(PsiTestExtension::class)
class ModalBottomSheetHandlerTest {

    private val handler = ModalBottomSheetHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)
    private val content = TextNode("Edit", IrValue.Known(14f))

    /** The sheet is drawn above the screen, so it is marked as an overlay. */
    @Test
    fun `marks the sheet as a vertical overlay container`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}) { Text(\"Edit\") }")

        assertTrue(sheet.isOverlay)
        assertEquals(IrValue.Known(LayoutDirection.VERTICAL), sheet.direction)
    }

    /** The trailing lambda's content becomes the sheet's children. */
    @Test
    fun `keeps the sheet content as children`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}) { Text(\"Edit\") }")

        assertEquals(listOf<LayoutNode>(content), sheet.children)
    }

    /** A sheet with no content gives an empty overlay instead of failing. */
    @Test
    fun `gives an empty overlay when the sheet has no content`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {})")

        assertTrue(sheet.children.isEmpty())
    }

    /** Parses [code] and returns the single node the handler emits. */
    private fun handle(psi: PsiTestEnvironment, code: String): ContainerNode {
        val nodes = handler.handle(psi.parseCall(code), dummyLocation, context { _, _ -> listOf(content) })
        return assertIs<ContainerNode>(nodes.single())
    }

    private fun context(
        extractBlock: (KtBlockExpression, TransformContext) -> List<LayoutNode>
    ): TransformContext = TransformContext(
        filePath = Path.of("Test.kt"),
        document = null,
        intraFileComposables = emptyMap(),
        inliningStack = mutableSetOf(),
        extractNodesFromBlock = extractBlock,
        parseExpression = { _, _ -> emptyList() },
        extractSourceLocation = { _, _ -> dummyLocation },
        material3 = TEST_MATERIAL3
    )
}
