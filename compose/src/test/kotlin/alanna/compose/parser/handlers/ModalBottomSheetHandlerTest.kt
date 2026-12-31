package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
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

    /** Unlike a menu, the sheet covers the screen until it is closed. */
    @Test
    fun `marks the sheet as modal`(psi: PsiTestEnvironment) {
        assertTrue(handle(psi, "ModalBottomSheet(onDismissRequest = {}) {}").isModal)
    }

    /** The sheet's maximum width of 640dp is wider than a phone. */
    @Test
    fun `fills the width`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}) {}")

        assertEquals(IrValue.Known(SizingRule.FILL()), sheet.constraints.horizontal)
    }

    /** The default drag handle precedes the trailing lambda's content as an optional control leaf. */
    @Test
    fun `emits optional default drag handle before sheet content`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}) { Text(\"Edit\") }")

        assertEquals(2, sheet.children.size)
        val dragHandle = assertIs<LeafNode>(sheet.children[0])
        assertEquals(LeafKind.CONTROL, dragHandle.kind)
        assertTrue(dragHandle.isOptional)
        assertTrue(dragHandle.isDragHandle)
        assertEquals(content, sheet.children[1])
    }

    /** Passing `dragHandle = null` omits the default drag handle leaf. */
    @Test
    fun `omits drag handle when dragHandle is explicitly null`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}, dragHandle = null) { Text(\"Edit\") }")

        assertEquals(listOf<LayoutNode>(content), sheet.children)
    }

    /** A sheet with no content and `dragHandle = null` gives an empty overlay instead of failing. */
    @Test
    fun `gives an empty overlay when the sheet has no content and null dragHandle`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}, dragHandle = null)")

        assertTrue(sheet.children.isEmpty())
    }

    /**
     * Verifies that `ModalBottomSheet` defaults to Material 3's top-rounded `extraLarge` shape
     * (28dp top, 0dp bottom) and `surfaceContainerLow` container color.
     */
    @Test
    fun `applies Material 3 default shape and containerColor to ModalBottomSheet`(psi: PsiTestEnvironment) {
        val sheet = handle(psi, "ModalBottomSheet(onDismissRequest = {}) { Text(\"Edit\") }")

        assertEquals(
            IrValue.Known(
                CornerRadius(
                    topStartDp = IrValue.Known(28f),
                    topEndDp = IrValue.Known(28f),
                    bottomEndDp = CornerRadius.ZERO_DP,
                    bottomStartDp = CornerRadius.ZERO_DP
                )
            ),
            sheet.style.cornerRadius
        )
        assertEquals(
            IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef("surfaceContainerLow"))),
            sheet.style.background
        )
    }

    /**
     * Verifies that explicit `shape` and `containerColor` arguments override the Material 3 defaults.
     */
    @Test
    fun `extracts explicit shape and containerColor on ModalBottomSheet`(psi: PsiTestEnvironment) {
        val sheet = handle(
            psi,
            "ModalBottomSheet(onDismissRequest = {}, shape = RoundedCornerShape(16.dp), containerColor = Color(0xFF112233)) {}"
        )

        assertEquals(IrValue.Known(CornerRadius.all(16f)), sheet.style.cornerRadius)
        assertEquals(
            IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF112233"))),
            sheet.style.background
        )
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
