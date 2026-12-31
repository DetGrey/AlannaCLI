package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit tests for [ComposableHandlerRegistry], verifying handler registration,
 * O(1) retrieval, and safe fallbacks for unmapped composables.
 */
class ComposableHandlerRegistryTest {

    /**
     * Checks that the default registry resolves all built-in composable callees.
     */
    @ParameterizedTest(name = "registry resolves default callee: {0}")
    @ValueSource(
        strings = [
            "Column", "Row", "Box",
            "LazyColumn", "LazyRow",
            "Icon", "Image", "Spacer", "Divider", "HorizontalDivider", "VerticalDivider",
            "Text", "BasicText",
            "Card", "ElevatedCard", "OutlinedCard", "Surface",
            "Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton",
            "IconButton", "IconToggleButton", "FilledIconButton", "FilledTonalIconButton",
            "OutlinedIconButton", "FilledIconToggleButton", "FilledTonalIconToggleButton", "OutlinedIconToggleButton",
            "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton",
            "TextField", "OutlinedTextField",
            "Scaffold",
            "TopAppBar", "CenterAlignedTopAppBar", "MediumTopAppBar", "LargeTopAppBar", "BottomAppBar", "NavigationBar",
            "AlertDialog", "ModalBottomSheet", "DropdownMenu", "ExposedDropdownMenu",
            "FlowRow", "FlowColumn",
            "Checkbox", "TriStateCheckbox", "RadioButton", "Switch",
            "AssistChip", "FilterChip", "InputChip", "SuggestionChip",
            "BadgedBox", "Badge",
            "ListItem", "DropdownMenuItem", "Tab", "SecondaryTabRow", "Snackbar", "SnackbarHost",
            "ExpandedDockedSearchBar", "HorizontalCenteredHeroCarousel", "Label",
            "AsyncImage", "SubcomposeAsyncImage", "GlideImage", "LottieAnimation",
            "GoogleMap", "AndroidView", "AndroidViewBinding", "PlayerSurface", "CameraXViewfinder", "CartesianChartHost",
            "ConstraintLayout"
        ]
    )
    fun `default registry resolves all built-in composable callees`(calleeName: String) {
        val registry = ComposableHandlerRegistry()
        val handler = registry.get(calleeName)
        assertNotNull(handler)
    }

    /**
     * Checks that `get` returns null for unregistered composable callee.
     */
    @Test
    fun `get returns null for unregistered composable callee`() {
        val registry = ComposableHandlerRegistry()
        assertNull(registry.get("UnknownCustomComponent"))
        assertNull(registry.get("PullToRefreshBox"))
    }

    /**
     * Checks that the registry initializes with custom handler list.
     */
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
