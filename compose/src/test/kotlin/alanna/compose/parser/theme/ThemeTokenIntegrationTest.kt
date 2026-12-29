package alanna.compose.parser.theme

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import alanna.core.ir.transform.collectDirectSuggestedTokenWarnings
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests of how colors, shapes, typography and spacing from the project's theme reach the layout tree.
 */
@ExtendWith(PsiTestExtension::class)
class ThemeTokenIntegrationTest {

    /**
     * Checks that the transformer recursively folds theme tokens across container background, border, and nested text child.
     */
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
        val box = assertIs<ContainerNode>(root)
        val bg = assertIs<BackgroundStyle.Solid>((box.style.background as IrValue.Known).value)
        val bgToken = assertIs<ColorValue.TokenRef>(bg.color)
        assertEquals("surface", bgToken.name)
        assertEquals(IrValue.Known("#FFFFFFFF"), bgToken.resolvedHex)
        assertEquals(IrValue.Known("#FF121212"), bgToken.resolvedDarkHex)

        val border = box.style.border.knownValue()
        assertNotNull(border)
        val borderToken = assertIs<ColorValue.TokenRef>(border.color.knownValue())
        assertEquals("outline", borderToken.name)
        assertEquals(IrValue.Known("#FF79747E"), borderToken.resolvedHex)
        assertEquals(IrValue.Known("#FF938F99"), borderToken.resolvedDarkHex)

        // Verify recursive traversal resolves child text node color
        assertEquals(1, box.children.size)
        val textChild = assertIs<TextNode>(box.children.first())
        assertEquals("Themed", textChild.text)
        val textToken = assertIs<ColorValue.TokenRef>((textChild.color as IrValue.Known).value)
        assertEquals("primary", textToken.name)
        assertEquals(IrValue.Known("#FF6650A4"), textToken.resolvedHex)
        assertEquals(IrValue.Known("#FFD0BCFF"), textToken.resolvedDarkHex)
        assertEquals(IrValue.Known("#FF6650A4"), textToken.hexValue)
    }

    /**
     * Checks that the transformer preserves an explicit card alpha override during theme folding.
     */
    @Test
    fun `preserves an explicit card alpha override during theme folding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "StatScreen.kt",
            """
            @Composable
            fun StatScreen() {
                Card(colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )) {}
            }
            """,
            themeTokens = ThemeTokensMap(dark = mapOf("surfaceVariant" to "#402D2D2D"))
        )

        assertEquals(
            IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef("surfaceVariant", resolvedDarkHex = IrValue.Known("#402D2D2D")), IrValue.Known(0.5f))),
            root.style.background
        )
    }

    /**
     * Checks that the transformer resolves typography only from an unambiguous active theme definition.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            " | 22 | 600",
            "MaterialTheme(typography = OtherType) {} | | "
        ]
    )
    fun `resolves typography only from an unambiguous active theme definition`(
        extraThemeCall: String?,
        fontSize: Float?,
        fontWeight: Int?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        // The test theme has two sets of styles. Only those passed to MaterialTheme should count.
        Files.writeString(themeDir.resolve("Type.kt"), """
            package test.ui.theme
            val AppType = Typography(displaySmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold))
            val OtherType = Typography(displaySmall = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Black))
        """.trimIndent())
        Files.writeString(themeDir.resolve("Theme.kt"), """
            package test.ui.theme
            @Composable
            fun AppTheme() {
                MaterialTheme(typography = AppType) {}
                ${extraThemeCall.orEmpty()}
            }
        """.trimIndent())

        val parsed = psi.createAndParse(tempDir, "TypographyScreen.kt", """
            package test
            @Composable
            fun TypographyScreen() {
                Text(book.title, style = MaterialTheme.typography.displaySmall)
            }
        """)
        val transformer = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
        val root = transformer.transform(parsed, psi.resolver.resolve(parsed), projectRoot = tempDir, material3 = TEST_MATERIAL3)
        val text = assertIs<TextNode>(root)

        assertEquals(Triple("displaySmall", fontSize.knownOrUnknown("Font size could not be read"), fontWeight.knownOrUnknown("Font weight could not be read")), Triple(text.typographyRole, text.fontSizeSp, text.fontWeight))
    }

    /** Keeps the weight of an identified Material 3 role through a size-only copy. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `inherits body weight only from a recognized Material typography constructor`(
        material: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val source = if (material) "import androidx.compose.material3.Typography" else ""
        val parsed = psi.createAndParse(tempDir, "TypographyScreen.kt", """
            package test
            $source
            val base = Typography()
            val appType = Typography(bodyMedium = base.bodyMedium.copy(fontSize = 16.sp))
            @Composable fun TypographyScreen() {
                MaterialTheme(typography = appType) { Text(value, style = MaterialTheme.typography.bodyMedium) }
            }
        """)
        val roles = parseThemeTypography(listOf(parsed.ktFile), ThemeTokensMap(), material3 = TEST_MATERIAL3)

        assertEquals(if (material) 400 else null, roles["bodyMedium"]?.fontWeight)
    }

    /**
     * Checks that an unresolved token retains its name and marks both palette values as unknown.
     */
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

        val textNode = assertIs<TextNode>(root)
        val token = assertIs<ColorValue.TokenRef>((textNode.color as IrValue.Known).value)
        assertEquals("tertiary", token.name)
        assertEquals(IrValue.Unknown(), token.resolvedHex)
        assertEquals(IrValue.Unknown(), token.resolvedDarkHex)
    }

    /**
     * Checks that the transformer transforms Composable and discovers theme automatically when ThemeFinder is configured.
     */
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
        val root = transformerWithFinder.transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val textNode = assertIs<TextNode>(root)
        val token = assertIs<ColorValue.TokenRef>((textNode.color as IrValue.Known).value)
        assertEquals("primary", token.name)
        assertEquals(IrValue.Known("#FF6650A4"), token.resolvedHex)
        assertEquals(IrValue.Known("#FFD0BCFF"), token.resolvedDarkHex)
    }

    /**
     * Checks that the transformer discovers Shape.kt and resolves MaterialTheme.shapes.large to 20dp.
     */
    @Test
    fun `transforms Composable and resolves shape tokens from discovered Shape file`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        val shapeFile = themeDir.resolve("Shape.kt")
        Files.writeString(
            shapeFile,
            """
            package test.ui.theme
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Shapes
            import androidx.compose.ui.unit.dp

            val AppShapes = Shapes(
                large = RoundedCornerShape(20.dp)
            )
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
            import androidx.compose.foundation.layout.Box
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.draw.clip
            import androidx.compose.runtime.Composable

            @Composable
            fun HomeScreen() {
                Box(modifier = Modifier.clip(MaterialTheme.shapes.large))
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)

        val transformerWithFinder = ComposeIrTransformer(
            themeFinder = ThemeFinder(psi.parser)
        )
        val root = transformerWithFinder.transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val container = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(CornerRadius.all(20f)), container.style.cornerRadius)
    }

    /**
     * Checks that `ComposeIrTransformer` discovers `Spacing.kt` `data class` defaults via `ThemeFinder`
     * and folds spacing and padding dimension tokens into concrete dp values (`isSuggested == false`).
     */
    @Test
    fun `folds spacing data class dimension tokens across padding and arrangement spacing`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Spacing.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.ui.unit.Dp
            import androidx.compose.ui.unit.dp

            data class AppSpacing(
                val small: Dp = 8.dp,
                val medium: Dp = 16.dp
            )

            object LifeTogetherTokens {
                val spacing = AppSpacing()
            }
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("ui").resolve("ListScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import com.example.ui.theme.LifeTogetherTokens

            @Composable
            fun ListScreen() {
                Column(
                    modifier = Modifier.padding(LifeTogetherTokens.spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(LifeTogetherTokens.spacing.small)
                ) {
                    Text("Item")
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val transformer = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
        val root = transformer.transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        assertEquals(16f, column.padding.knownValue()?.effectiveDp(PaddingEdge.TOP)?.knownValue())
        assertEquals(8f, column.spacing.knownValue()?.gapDp(0)?.knownValue())
        assertTrue(column.collectDirectSuggestedTokenWarnings().isEmpty())
    }

    /**
     * Checks that local `val colors = MaterialTheme.colorScheme` aliases and `.copy(alpha = ...)`
     * resolve theme tokens across Text, Icon, Surface, and Modifier background/border end-to-end.
     */
    @Test
    fun `resolves local MaterialTheme colorScheme aliases across Text Icon Surface and modifiers`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Theme.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color

            val LightColors = lightColorScheme(
                primary = Color(0xFF7E1E80),
                onPrimaryContainer = Color(0xFF31111D),
                primaryContainer = Color(0xFFFFD8E4),
                outline = Color(0xFF79747E)
            )
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("ui").resolve("SummaryScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.foundation.background
            import androidx.compose.foundation.border
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Icon
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import com.example.ui.theme.LightColors

            @Composable
            fun SummaryScreen() {
                val colors = MaterialTheme.colorScheme
                Surface(color = colors.primaryContainer) {
                    Column(
                        modifier = Modifier
                            .background(colors.primaryContainer)
                            .border(1.dp, colors.outline)
                    ) {
                        Text("Total", color = colors.onPrimaryContainer)
                        Text("Muted", color = colors.onPrimaryContainer.copy(alpha = 0.7f))
                        Icon(imageVector = icon, contentDescription = null, tint = colors.primary)
                    }
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val transformer = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
        val root = transformer.transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val surface = assertIs<ContainerNode>(root)
        val surfaceBg = assertIs<BackgroundStyle.Solid>(surface.style.background.knownValue())
        val surfaceToken = assertIs<ColorValue.TokenRef>(surfaceBg.color)
        assertEquals(IrValue.Known("#FFFFD8E4"), surfaceToken.resolvedHex)

        val column = assertIs<ContainerNode>(surface.children.single())
        val columnBg = assertIs<BackgroundStyle.Solid>(column.style.background.knownValue())
        assertEquals(IrValue.Known("#FFFFD8E4"), assertIs<ColorValue.TokenRef>(columnBg.color).resolvedHex)
        val borderColor = assertIs<ColorValue.TokenRef>(column.style.border.knownValue()?.color?.knownValue())
        assertEquals(IrValue.Known("#FF79747E"), borderColor.resolvedHex)

        val totalText = assertIs<TextNode>(column.children[0])
        assertEquals(IrValue.Known("#FF31111D"), assertIs<ColorValue.TokenRef>(totalText.color.knownValue()).resolvedHex)

        val mutedText = assertIs<TextNode>(column.children[1])
        assertEquals(IrValue.Known("#B331111D"), assertIs<ColorValue.TokenRef>(mutedText.color.knownValue()).resolvedHex)

        val iconLeaf = assertIs<LeafNode>(column.children[2])
        assertEquals(IrValue.Known("#FF7E1E80"), assertIs<ColorValue.TokenRef>(iconLeaf.tint.knownValue()).resolvedHex)
    }
}
