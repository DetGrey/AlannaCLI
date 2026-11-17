package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path

/**
 * Unit and integration tests for [ComposeIrTransformer], verifying end-to-end transformation
 * of resolved Compose ASTs into canonical [alanna.core.ir.LayoutNode] trees.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeIrTransformerTest {

    @ParameterizedTest(name = "transforms {0} primitive into ContainerNode with {1} direction")
    @CsvSource(
        "Column, VERTICAL",
        "Row, HORIZONTAL",
        "Box, STACK"
    )
    fun `transforms container primitives into ContainerNode with corresponding direction`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.$calleeName

            @Composable
            fun ${calleeName}Screen() {
                $calleeName {}
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(expectedDirection, container.direction)
    }

    @Test
    fun `preserves exact SourceLocation file line and column on parsed nodes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val parsed = psi.createAndParse(
            tempDir,
            "LocationScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LocationScreen() {
                Column {
                    Text("Headline")
                }
            }
            """
        )
        val resolution = psi.resolver.resolve(parsed)
        val root = psi.transformer.transform(parsed, resolution)

        val column = assertInstanceOf(ContainerNode::class.java, root)
        val textNode = assertInstanceOf(TextNode::class.java, column.children.first())
        assertNotNull(textNode.sourceLocation)
        assertEquals(parsed.filePath.toString(), textNode.sourceLocation?.file)
        assertEquals(9, textNode.sourceLocation?.line)
        assertEquals(9, textNode.sourceLocation?.column)
    }

    @Test
    fun `recursively inlines intra-file helper composables into parent container`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "InliningScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun InliningScreen() {
                Column {
                    HeaderSection()
                }
            }

            @Composable
            private fun HeaderSection() {
                Text("Inlined Header")
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, column.children.size)
        val inlinedText = assertInstanceOf(TextNode::class.java, column.children.first())
        assertEquals("Inlined Header", inlinedText.text)
    }

    @Test
    fun `breaks recursion cycles gracefully with placeholder node`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CycleScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun CycleScreen() {
                Column {
                    RecursiveA()
                }
            }

            @Composable
            fun RecursiveA() {
                RecursiveA()
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, column.children.size)
        val cycleNode = assertInstanceOf(LeafNode::class.java, column.children.first())
        assertEquals(LeafKind.GENERIC, cycleNode.kind)
        assertTrue(cycleNode.name?.contains("recursive") == true)
    }

    @Test
    fun `filters out non-UI statements from container body`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LogicScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LogicScreen() {
                Column {
                    val count = 42
                    Text("Only UI Node")
                }
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, column.children.size)
        val textNode = assertInstanceOf(TextNode::class.java, column.children.first())
        assertEquals("Only UI Node", textNode.text)
    }

    @Test
    fun `creates generic LeafNode for unknown PascalCase UI calls`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "UnknownUiScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun UnknownUiScreen() {
                Column {
                    ExternalAvatarBadge()
                }
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, column.children.size)
        val unknownLeaf = assertInstanceOf(LeafNode::class.java, column.children.first())
        assertEquals(LeafKind.GENERIC, unknownLeaf.kind)
        assertEquals("ExternalAvatarBadge", unknownLeaf.name)
    }

    @Test
    fun `merges modifiers on container and children into IR tree`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ModifierScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.height
            import androidx.compose.foundation.layout.padding
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ModifierScreen() {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                ) {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            """
        )

        val column = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(PaddingValues.all(16f), column.padding)
        assertEquals(SizingRule.FILL(1f), column.constraints.horizontal)

        assertEquals(1, column.children.size)
        val spacer = assertInstanceOf(LeafNode::class.java, column.children.first())
        assertEquals(LeafKind.SPACER, spacer.kind)
        assertEquals(SizingRule.FIXED(24f), spacer.constraints.vertical)
    }

    @Test
    fun `recursively folds theme tokens across container background, border, and nested text child`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeTokens = ThemeTokensMap(
            light = mapOf("surface" to "#FFFFFFFF", "outline" to "#FF79747E", "primary" to "#FF6650A4"),
            dark = mapOf("surface" to "#FF121212", "outline" to "#FF938F99", "primary" to "#FFD0BCFF")
        )

        val root = psi.createAndTransform(
            tempDir,
            "ThemedCardScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.border
            import androidx.compose.foundation.layout.Box
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ThemedCardScreen() {
                Box(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Text(text = "Themed", color = MaterialTheme.colorScheme.primary)
                }
            }
            """,
            themeTokens = themeTokens
        )

        // Verify container background and border styling are resolved
        val box = assertInstanceOf(ContainerNode::class.java, root)
        val bg = assertInstanceOf(BackgroundStyle.Solid::class.java, box.style.background)
        val bgToken = assertInstanceOf(ColorValue.TokenRef::class.java, bg.color)
        assertEquals("surface", bgToken.name)
        assertEquals("#FFFFFFFF", bgToken.resolvedHex)
        assertEquals("#FF121212", bgToken.resolvedDarkHex)

        val border = box.style.border
        assertNotNull(border)
        val borderToken = assertInstanceOf(ColorValue.TokenRef::class.java, border!!.color)
        assertEquals("outline", borderToken.name)
        assertEquals("#FF79747E", borderToken.resolvedHex)
        assertEquals("#FF938F99", borderToken.resolvedDarkHex)

        // Verify recursive traversal resolves child text node color
        assertEquals(1, box.children.size)
        val textChild = assertInstanceOf(TextNode::class.java, box.children.first())
        assertEquals("Themed", textChild.text)
        val textToken = assertInstanceOf(ColorValue.TokenRef::class.java, textChild.color)
        assertEquals("primary", textToken.name)
        assertEquals("#FF6650A4", textToken.resolvedHex)
        assertEquals("#FFD0BCFF", textToken.resolvedDarkHex)
        assertEquals("#FF6650A4", textToken.hexValue)
    }

    @Test
    fun `transforms Composable with unresolved token preserving token name and null hexes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeTokens = ThemeTokensMap(
            light = mapOf("primary" to "#FF6650A4")
        )

        val root = psi.createAndTransform(
            tempDir,
            "UnresolvedTokenScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text

            @Composable
            fun UnresolvedTokenScreen() {
                Text(text = "Fallback", color = MaterialTheme.colorScheme.tertiary)
            }
            """,
            themeTokens = themeTokens
        )

        val textNode = assertInstanceOf(TextNode::class.java, root)
        val token = assertInstanceOf(ColorValue.TokenRef::class.java, textNode.color)
        assertEquals("tertiary", token.name)
        assertNull(token.resolvedHex)
        assertNull(token.resolvedDarkHex)
    }

    @Test
    fun `transforms Composable and discovers theme automatically when ThemeFinder is configured`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        val themeFile = themeDir.resolve("Theme.kt")
        Files.writeString(
            themeFile,
            """
            package test.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.ui.graphics.Color

            val LightTheme = lightColorScheme(primary = Color(0xFF6650a4))
            val DarkTheme = darkColorScheme(primary = Color(0xFFD0BCFF))
            """.trimIndent()
        )

        val screenDir = tempDir.resolve("ui").resolve("screens")
        Files.createDirectories(screenDir)
        val screenFile = screenDir.resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package test.ui.screens
            import test.ui.theme.*
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun HomeScreen() {
                Text(text = "AutoTheme", color = MaterialTheme.colorScheme.primary)
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)

        val transformerWithFinder = ComposeIrTransformer(
            themeFinder = ThemeFinder(psi.parser)
        )
        val root = transformerWithFinder.transform(parsed, resolution, projectRoot = tempDir)

        val textNode = assertInstanceOf(TextNode::class.java, root)
        val token = assertInstanceOf(ColorValue.TokenRef::class.java, textNode.color)
        assertEquals("primary", token.name)
        assertEquals("#FF6650A4", token.resolvedHex)
        assertEquals("#FFD0BCFF", token.resolvedDarkHex)
    }
}
