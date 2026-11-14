package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Unit tests for [ComposableHandlerRegistry], verifying handler registration,
 * O(1) retrieval, and safe fallbacks for unmapped composables.
 */
class ComposableHandlerRegistryTest {

    @ParameterizedTest(name = "registry resolves default callee: {0}")
    @ValueSource(
        strings = [
            "Column", "Row", "Box",
            "LazyColumn", "LazyRow",
            "Icon", "Image", "Spacer", "Divider", "HorizontalDivider", "VerticalDivider",
            "Text",
            "Card", "ElevatedCard", "OutlinedCard", "Surface",
            "Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton", "IconButton",
            "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton",
            "TextField", "OutlinedTextField",
            "Scaffold",
            "TopAppBar", "CenterAlignedTopAppBar", "MediumTopAppBar", "LargeTopAppBar", "BottomAppBar", "NavigationBar",
            "FlowRow", "FlowColumn",
            "Checkbox", "TriStateCheckbox", "RadioButton", "Switch",
            "AssistChip", "FilterChip", "InputChip", "SuggestionChip",
            "BadgedBox", "Badge"
        ]
    )
    fun `default registry resolves all built-in composable callees`(calleeName: String) {
        val registry = ComposableHandlerRegistry()
        val handler = registry.get(calleeName)
        assertNotNull(handler)
    }

    @Test
    fun `get returns null for unregistered composable callee`() {
        val registry = ComposableHandlerRegistry()
        assertNull(registry.get("UnknownCustomComponent"))
        assertNull(registry.get("ModalBottomSheet"))
    }

    @Test
    fun `registry initializes with custom handler list`() {
        val customHandler = object : ComposableCallHandler {
            override val supportedCallees: Set<String> = setOf("CustomBadge")
            override fun handle(
                call: KtCallExpression,
                location: SourceLocation,
                context: TransformContext
            ): List<LayoutNode> = emptyList()
        }

        val emptyRegistry = ComposableHandlerRegistry(emptyList())
        assertNull(emptyRegistry.get("CustomBadge"))

        val customRegistry = ComposableHandlerRegistry(listOf(customHandler))
        assertEquals(customHandler, customRegistry.get("CustomBadge"))
    }
}
