package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.core.ir.IrValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [AppBarHandler], verifying slot unpacking for top app bars and item container extraction
 * for navigation bars.
 */
@ExtendWith(PsiTestExtension::class)
class AppBarHandlerTest {

    /**
     * Checks that the handler transforms TopAppBar variants into horizontal container with sequential navigation, title, and actions.
     */
    @ParameterizedTest(name = "transforms {0} with primary alignment {1}")
    @CsvSource(
        "CenterAlignedTopAppBar, SPACE_BETWEEN",
        "TopAppBar, START",
        "MediumTopAppBar, START",
        "LargeTopAppBar, START"
    )
    fun `transforms TopAppBar variants into horizontal container with sequential navigation, title, and actions`(
        calleeName: String,
        expectedPrimary: PrimaryAlignment,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    navigationIcon = { Icon() },
                    title = { Text("App Title") },
                    actions = { Icon() }
                )
            }
            """
        )

        val bar = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(calleeName, bar.name)
        assertEquals(LayoutDirection.HORIZONTAL, bar.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(expectedPrimary), counter = IrValue.Known(CounterAlignment.CENTER)), bar.alignment)
        assertEquals(3, bar.children.size)

        val navIcon = assertInstanceOf(LeafNode::class.java, bar.children[0])
        val titleText = assertInstanceOf(TextNode::class.java, bar.children[1])
        val actionIcon = assertInstanceOf(LeafNode::class.java, bar.children[2])

        assertEquals("Icon", navIcon.name)
        assertEquals("App Title", titleText.text)
        assertEquals("Icon", actionIcon.name)
    }

    /**
     * Checks that the handler transforms NavigationBar and maps NavigationBarItem into vertical item containers.
     */
    @Test
    fun `transforms NavigationBar and maps NavigationBarItem into vertical item containers`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NavBarScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationBar
            import androidx.compose.material3.NavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun NavBarScreen() {
                NavigationBar {
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Home") },
                        selected = true,
                        onClick = {}
                    )
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Settings") },
                        selected = false,
                        onClick = {}
                    )
                }
            }
            """
        )

        val navBar = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals("NavigationBar", navBar.name)
        assertEquals(LayoutDirection.HORIZONTAL, navBar.direction.knownValue())
        assertEquals(2, navBar.children.size)

        val homeItem = assertInstanceOf(ContainerNode::class.java, navBar.children[0])
        assertEquals("NavigationBarItem", homeItem.name)
        assertEquals(LayoutDirection.VERTICAL, homeItem.direction.knownValue())
        assertEquals(2, homeItem.children.size)
        assertInstanceOf(LeafNode::class.java, homeItem.children[0])
        val homeLabel = assertInstanceOf(TextNode::class.java, homeItem.children[1])
        assertEquals("Home", homeLabel.text)

        val settingsItem = assertInstanceOf(ContainerNode::class.java, navBar.children[1])
        assertEquals("NavigationBarItem", settingsItem.name)
        assertEquals(LayoutDirection.VERTICAL, settingsItem.direction.knownValue())
        assertEquals(2, settingsItem.children.size)
        val settingsLabel = assertInstanceOf(TextNode::class.java, settingsItem.children[1])
        assertEquals("Settings", settingsLabel.text)
    }
}
