package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [SearchBarHandler] covering collapsed search bars, `SearchBarDefaults.InputField`,
 * and `ExpandedFullScreenSearchBar`.
 */
@ExtendWith(PsiTestExtension::class)
class SearchBarHandlerTest {

    /**
     * Verifies that a collapsed `SearchBar` unwraps its `SearchBarDefaults.InputField` into a
     * single 56dp horizontal pill bar containing the leading icon and placeholder text.
     */
    @Test
    fun `unwraps collapsed SearchBar inputField into a single 56dp horizontal bar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CollapsedSearchBarScreen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Search
            import androidx.compose.material3.Icon
            import androidx.compose.material3.SearchBar
            import androidx.compose.material3.SearchBarDefaults
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun CollapsedSearchBarScreen() {
                SearchBar(
                    inputField = {
                        SearchBarDefaults.InputField(
                            query = "",
                            onQueryChange = {},
                            onSearch = {},
                            expanded = false,
                            onExpandedChange = {},
                            placeholder = { Text("Search recipes") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }
                        )
                    },
                    expanded = false,
                    onExpandedChange = {}
                ) {
                    Text("Hidden result")
                }
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals("SearchBar", bar.name)
        assertEquals(LayoutDirection.HORIZONTAL, bar.direction.knownValue())
        assertEquals(IrValue.Known(SizingRule.FIXED(56f)), bar.constraints.vertical)
        assertEquals(CornerRadius.all(28f), bar.style.cornerRadius.knownValue())
        assertEquals(2, bar.children.size)
        assertIs<LeafNode>(bar.children[0])
        assertEquals("Search recipes", assertIs<TextNode>(bar.children[1]).text)
    }

    /**
     * Verifies that `ExpandedFullScreenSearchBar` is emitted as an optional overlay so closed
     * search screens do not report extra-node warnings.
     */
    @Test
    fun `marks ExpandedFullScreenSearchBar as an optional overlay`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ExpandedOverlayScreen.kt",
            """
            package test
            import androidx.compose.material3.ExpandedFullScreenSearchBar
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ExpandedOverlayScreen() {
                ExpandedFullScreenSearchBar(state = state, inputField = {}) {
                    Text("No results")
                }
            }
            """
        )

        val overlay = assertIs<ContainerNode>(root)
        assertTrue(overlay.isOptional)
        assertTrue(overlay.isOverlay)
    }
}
