package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [NavigationHandler] covering navigation rails, short navigation bars,
 * and permanent/dismissible navigation drawers.
 */
@ExtendWith(PsiTestExtension::class)
class NavigationHandlerTest {

    /**
     * Verifies that `NavigationRail` extracts `NavigationRailItem` children vertically with an 80dp minimum width.
     */
    @Test
    fun `extracts NavigationRail with 80dp minimum width and vertical items`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "RailScreen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Home
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationRail
            import androidx.compose.material3.NavigationRailItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun RailScreen() {
                NavigationRail {
                    NavigationRailItem(
                        selected = true,
                        onClick = {},
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text("Home") }
                    )
                }
            }
            """
        )

        val rail = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, rail.direction.knownValue())
        assertEquals(80f, rail.constraints.minWidth.knownValue()?.valueDp?.knownValue())
        val item = assertIs<ContainerNode>(rail.children.single())
        assertEquals(LayoutDirection.VERTICAL, item.direction.knownValue())
        assertEquals(2, item.children.size)
        assertIs<LeafNode>(item.children[0])
        assertEquals("Home", assertIs<TextNode>(item.children[1]).text)
    }

    /**
     * Verifies that `ShortNavigationBar` extracts `ShortNavigationBarItem` children horizontally
     * with a 64dp minimum height.
     */
    @Test
    fun `extracts ShortNavigationBar with 64dp minimum height`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ShortBarScreen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Home
            import androidx.compose.material3.Icon
            import androidx.compose.material3.ShortNavigationBar
            import androidx.compose.material3.ShortNavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ShortBarScreen() {
                ShortNavigationBar {
                    ShortNavigationBarItem(
                        selected = true,
                        onClick = {},
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text("Week") }
                    )
                }
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.HORIZONTAL, bar.direction.knownValue())
        assertEquals(64f, bar.constraints.minHeight.knownValue()?.valueDp?.knownValue())
        assertEquals(1, bar.children.size)
    }

    /** The items of a `ShortNavigationBar` share its width, unless another arrangement is set. */
    @ParameterizedTest(name = "arguments ({0}) -> weight {1}")
    @CsvSource(
        "'', 1",
        "'arrangement = ShortNavigationBarArrangement.EqualWeight', 1",
        "'arrangement = ShortNavigationBarDefaults.arrangement', 1",
        "'arrangement = ShortNavigationBarArrangement.Centered', "
    )
    fun `items of a ShortNavigationBar share the width equally`(
        arguments: String,
        weight: Float?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ShortBarScreen.kt",
            """
            package test
            import androidx.compose.material3.ShortNavigationBar
            import androidx.compose.material3.ShortNavigationBarItem
            import androidx.compose.runtime.Composable

            @Composable
            fun ShortBarScreen() {
                ShortNavigationBar($arguments) {
                    ShortNavigationBarItem(selected = true, onClick = {}, icon = {}, label = {})
                }
            }
            """
        )

        val item = assertIs<ContainerNode>(root).children.single()

        assertEquals(weight, item.constraints.weight.knownValue()?.value?.knownValue())
    }

    /**
     * Verifies that `PermanentNavigationDrawer` and `DismissibleNavigationDrawer` place
     * `drawerContent` before `content` horizontally, marking the drawer optional only when dismissible.
     */
    @Test
    fun `extracts PermanentNavigationDrawer and marks DismissibleNavigationDrawer sheet optional`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val permanent = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "PermanentDrawerScreen.kt",
                """
                package test
                import androidx.compose.material3.NavigationDrawerItem
                import androidx.compose.material3.PermanentDrawerSheet
                import androidx.compose.material3.PermanentNavigationDrawer
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable

                @Composable
                fun PermanentDrawerScreen() {
                    PermanentNavigationDrawer(
                        drawerContent = {
                            PermanentDrawerSheet {
                                NavigationDrawerItem(label = { Text("Family") }, selected = true, onClick = {})
                            }
                        }
                    ) {
                        Text("Main")
                    }
                }
                """
            )
        )
        assertEquals(LayoutDirection.HORIZONTAL, permanent.direction.knownValue())
        val permSheet = assertIs<ContainerNode>(permanent.children[0])
        assertFalse(permSheet.isOptional)
        assertEquals(IrValue.Known(SizingRule.FIXED(360f)), permSheet.constraints.horizontal)
        assertEquals("Main", assertIs<TextNode>(permanent.children[1]).text)

        val dismissible = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "DismissibleDrawerScreen.kt",
                """
                package test
                import androidx.compose.material3.DismissibleDrawerSheet
                import androidx.compose.material3.DismissibleNavigationDrawer
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable

                @Composable
                fun DismissibleDrawerScreen() {
                    DismissibleNavigationDrawer(
                        drawerContent = { DismissibleDrawerSheet { Text("Nav") } }
                    ) {
                        Text("Main")
                    }
                }
                """
            )
        )
        val dismSheet = assertIs<ContainerNode>(dismissible.children[0])
        assertTrue(dismSheet.isOptional)
        assertEquals("Main", assertIs<TextNode>(dismissible.children[1]).text)
    }

    /**
     * Verifies that `ModalNavigationDrawer` emits a `STACK` container with primary `content`
     * and `ModalDrawerSheet` marked as an optional overlay.
     */
    @Test
    fun `extracts ModalNavigationDrawer with ModalDrawerSheet as optional overlay`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val drawer = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "ModalDrawerScreen.kt",
                """
                package test
                import androidx.compose.material3.ModalDrawerSheet
                import androidx.compose.material3.ModalNavigationDrawer
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable

                @Composable
                fun ModalDrawerScreen() {
                    ModalNavigationDrawer(
                        drawerContent = { ModalDrawerSheet { Text("Feed") } }
                    ) {
                        Text("Main")
                    }
                }
                """
            )
        )
        assertEquals(LayoutDirection.VERTICAL, drawer.direction.knownValue())
        assertEquals("Main", assertIs<TextNode>(drawer.children[0]).text)
        val sheet = assertIs<ContainerNode>(drawer.children[1])
        assertEquals("ModalDrawerSheet", sheet.name)
        assertTrue(sheet.isOverlay)
        assertTrue(sheet.isOptional)
        assertEquals(IrValue.Known(SizingRule.FIXED(360f)), sheet.constraints.horizontal)
    }

    /**
     * Verifies that `ModalWideNavigationRail` is extracted as a vertical rail container holding its
     * header and destination items.
     */
    @Test
    fun `extracts ModalWideNavigationRail as vertical rail container`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val rail = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "ModalWideRailScreen.kt",
                """
                package test
                import androidx.compose.material3.ModalWideNavigationRail
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable

                @Composable
                fun ModalWideRailScreen() {
                    ModalWideNavigationRail(header = { Text("Menu") }) {
                        Text("Photos")
                    }
                }
                """
            )
        )

        assertEquals("ModalWideNavigationRail", rail.name)
        assertEquals(LayoutDirection.VERTICAL, rail.direction.knownValue())
        assertEquals(2, rail.children.size)
        assertEquals("Menu", assertIs<TextNode>(rail.children[0]).text)
        assertEquals("Photos", assertIs<TextNode>(rail.children[1]).text)
    }
}
