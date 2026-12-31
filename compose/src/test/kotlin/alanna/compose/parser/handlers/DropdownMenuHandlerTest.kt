package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [DropdownMenuHandler], verifying popup suppression when closed or dynamic
 * and vertical item extraction when explicitly fixed open.
 */
@ExtendWith(PsiTestExtension::class)
class DropdownMenuHandlerTest {

    private val handler = DropdownMenuHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Checks that supportedCallees includes DropdownMenu and ExposedDropdownMenu.
     */
    @Test
    fun `supportedCallees includes DropdownMenu and ExposedDropdownMenu`() {
        assertEquals(setOf("DropdownMenu", "ExposedDropdownMenu"), handler.supportedCallees)
    }

    /**
     * Verifies that statically closed dropdown popups (`expanded = false`) emit no layout nodes.
     */
    @ParameterizedTest(name = "{0} omits children when statically closed")
    @CsvSource(
        delimiter = '|',
        value = [
            "DropdownMenu(expanded = false, onDismissRequest = {}) { Text(\"Item\") }",
            "ExposedDropdownMenu(expanded = false, onDismissRequest = {}) { Text(\"Item\") }"
        ]
    )
    fun `returns empty list when dropdown is statically closed`(
        callCode: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(callCode)

        val nodes = handler.handle(call, dummyLocation, emptyContext())

        assertTrue(nodes.isEmpty())
    }

    /**
     * Verifies that dynamically controlled or omitted-expanded dropdown popups emit an optional
     * vertical overlay container so open menus can pair against Figma overlays while closed ones skip.
     */
    @ParameterizedTest(name = "{0} emits optional overlay container")
    @CsvSource(
        delimiter = '|',
        value = [
            "DropdownMenu(expanded = expanded, onDismissRequest = {}) { Text(\"Item\") }",
            "DropdownMenu(onDismissRequest = {}) { Text(\"Item\") }",
            "ExposedDropdownMenu(expanded = isOpen, onDismissRequest = {}) { Text(\"Item\") }"
        ]
    )
    fun `returns optional overlay container when dropdown is dynamic or omits expanded`(
        callCode: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(callCode)
        val context = emptyContext(
            extractBlock = { _, _ -> listOf(TextNode(text = "Item", fontSizeSp = IrValue.Absent)) }
        )

        val nodes = handler.handle(call, dummyLocation, context)

        assertEquals(1, nodes.size)
        val container = assertIs<ContainerNode>(nodes.single())
        assertEquals(LayoutDirection.VERTICAL, container.direction.knownValue())
        assertTrue(container.isOverlay)
        assertTrue(container.isOptional)
        assertEquals(1, container.children.size)
    }

    /**
     * Verifies that DropdownMenu and ExposedDropdownMenu extract menu items into a required
     * vertical overlay container when expanded is statically fixed to true.
     */
    @ParameterizedTest(name = "{0}(expanded = true) extracts required overlay container")
    @ValueSource(strings = ["DropdownMenu", "ExposedDropdownMenu"])
    fun `extracts vertical container when expanded is literal true`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("$calleeName(expanded = true, onDismissRequest = {}) { Text(\"Fruit\") }")
        val context = emptyContext(
            extractBlock = { _, _ -> listOf(TextNode(text = "Fruit", fontSizeSp = IrValue.Absent)) }
        )

        val nodes = handler.handle(call, dummyLocation, context)

        assertEquals(1, nodes.size)
        val container = assertIs<ContainerNode>(nodes.single())
        assertEquals(LayoutDirection.VERTICAL, container.direction.knownValue())
        assertEquals(calleeName, container.name)
        assertTrue(container.isOverlay)
        assertFalse(container.isModal)
        assertEquals(false, container.isOptional)
        assertEquals(1, container.children.size)
    }

    /**
     * Verifies that an explicitly open popup with an empty lambda body emits an empty vertical container.
     */
    @Test
    fun `extracts empty vertical container when expanded is true and lambda is empty`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("DropdownMenu(expanded = true, onDismissRequest = {}) {}")

        val nodes = handler.handle(call, dummyLocation, emptyContext())

        val container = assertIs<ContainerNode>(nodes.single())
        assertTrue(container.children.isEmpty())
    }

    /**
     * Verifies that DropdownMenu and ExposedDropdownMenu default to Material 3's extraSmall (4dp)
     * corner radius when `shape` is omitted, and honor an explicit `shape` argument.
     */
    @ParameterizedTest(name = "{0} reads default and explicit shape")
    @ValueSource(strings = ["DropdownMenu", "ExposedDropdownMenu"])
    fun `extracts default extraSmall and explicit shape on dropdown menus`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val defaultMenu = assertIs<ContainerNode>(
            handler.handle(psi.parseCall("$calleeName(expanded = true, onDismissRequest = {}) {}"), dummyLocation, emptyContext()).single()
        )
        assertEquals(IrValue.Known(CornerRadius.all(4f)), defaultMenu.style.cornerRadius)

        val customMenu = assertIs<ContainerNode>(
            handler.handle(
                psi.parseCall("$calleeName(expanded = true, onDismissRequest = {}, shape = RoundedCornerShape(12.dp)) {}"),
                dummyLocation,
                emptyContext()
            ).single()
        )
        assertEquals(IrValue.Known(CornerRadius.all(12f)), customMenu.style.cornerRadius)
    }

    /**
     * Creates a context with no composables in scope and an optional block extractor.
     */
    private fun emptyContext(
        extractBlock: (org.jetbrains.kotlin.psi.KtBlockExpression, TransformContext) -> List<alanna.core.ir.LayoutNode> = { _, _ -> emptyList() }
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
