package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SourceLocation
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [VisualLeafHandler], verifying transformation of visual leaf composables
 * and selection controls into canonical [LeafNode] IR representations.
 */
@ExtendWith(PsiTestExtension::class)
class VisualLeafHandlerTest {

    private val handler = VisualLeafHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    private fun testContext(): TransformContext =
        TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

    @ParameterizedTest(name = "transforms {0} into LeafNode with LeafKind {1}")
    @CsvSource(
        "Icon, ICON",
        "Image, IMAGE",
        "Spacer, SPACER",
        "Divider, DIVIDER",
        "HorizontalDivider, DIVIDER",
        "VerticalDivider, DIVIDER"
    )
    fun `transforms visual leaf composables into LeafNode with corresponding kind`(
        calleeName: String,
        expectedKind: LeafKind,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("$calleeName()")
        val nodes = handler.handle(call, dummyLocation, testContext())
        val leaf = assertIs<LeafNode>(nodes.single())

        assertEquals(expectedKind, leaf.kind)
        assertEquals(calleeName, leaf.name)

        when (expectedKind) {
            LeafKind.ICON -> assertTrue(leaf.isIcon)
            LeafKind.IMAGE -> assertTrue(leaf.isImage)
            LeafKind.SPACER -> assertTrue(leaf.isSpacer)
            LeafKind.DIVIDER -> assertTrue(leaf.isDivider)
            else -> {}
        }
    }

    @ParameterizedTest(name = "{0} has no declared sizing axes")
    @CsvSource(
        "Checkbox", "TriStateCheckbox", "RadioButton", "Switch"
    )
    fun `transforms selection controls into LeafNode without a declared sizing rule`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("$calleeName()")
        val nodes = handler.handle(call, dummyLocation, testContext())
        val leaf = assertIs<LeafNode>(nodes.single())

        assertEquals(LeafKind.ICON, leaf.kind)
        assertEquals(calleeName, leaf.name)
        assertEquals(IrValue.Absent, leaf.constraints.horizontal)
        assertEquals(IrValue.Absent, leaf.constraints.vertical)
    }
}
