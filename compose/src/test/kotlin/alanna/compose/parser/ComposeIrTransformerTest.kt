package alanna.compose.parser

import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.parser.theme.parseThemeTypography
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit and integration tests for [ComposeIrTransformer], verifying end-to-end transformation
 * of resolved Compose ASTs into canonical [alanna.core.ir.LayoutNode] trees.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeIrTransformerTest {

    /** Preserves a width only when the sibling extension is verified to leave layout unchanged. */
    @ParameterizedTest
    @CsvSource("toggleable(true, onValueChange = {}); true", "width(200.dp); false", delimiter = ';')
    fun `retains sizing through a sibling modifier extension only when layout neutral`(
        extensionBody: String,
        neutral: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("OfferModifiers.kt"), """
            package test
            import androidx.compose.ui.Modifier
            import androidx.compose.foundation.selection.toggleable
            fun Modifier.offerModifier(): Modifier = $extensionBody
        """.trimIndent())
        val parsed = psi.createAndParse(tempDir, "OfferScreen.kt", """
            package test
            @Composable
            fun OfferScreen() {
                Box(modifier = Modifier.width(120.dp).offerModifier()) {}
            }
        """)
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        val width = transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3).constraints.horizontal

        if (neutral) assertEquals(SizingRule.FIXED(120f), width.knownValue())
        else assertIs<IrValue.Unknown>(width)
    }

    /**
     * Checks that the transformer transforms container primitives into ContainerNode with corresponding direction.
     */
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

        val container = assertIs<ContainerNode>(root)
        assertEquals(expectedDirection, container.direction.knownValue())
    }

    /**
     * Checks that the transformer preserves exact SourceLocation file line and column on parsed nodes.
     */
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
        val root = psi.transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        val textNode = assertIs<TextNode>(column.children.first())
        assertNotNull(textNode.sourceLocation)
        assertEquals(parsed.filePath.toString(), textNode.sourceLocation?.file)
        assertEquals(9, textNode.sourceLocation?.line)
        assertEquals(9, textNode.sourceLocation?.column)
    }

    /**
     * Checks that the transformer recursively inlines intra-file helper composables into parent container.
     */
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

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val inlinedText = assertIs<TextNode>(column.children.first())
        assertEquals("Inlined Header", inlinedText.text)
    }

    /**
     * Checks that the transformer breaks recursion cycles gracefully with placeholder node.
     */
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

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val cycleNode = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.GENERIC, cycleNode.kind)
        assertEquals(cycleNode.name?.contains("recursive"), true)
    }

    /**
     * Checks that the transformer filters out non-UI statements from container body.
     */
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

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val textNode = assertIs<TextNode>(column.children.first())
        assertEquals("Only UI Node", textNode.text)
    }

    /**
     * Checks that the transformer creates generic LeafNode for unknown PascalCase UI calls.
     */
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

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val unknownLeaf = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.GENERIC, unknownLeaf.kind)
        assertEquals("ExternalAvatarBadge", unknownLeaf.name)
    }

    /**
     * Checks that the transformer merges modifiers on container and children into IR tree.
     */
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

        val column = assertIs<ContainerNode>(root)
        assertEquals(PaddingValues.all(16f), column.padding.knownValue())
        assertEquals(SizingRule.FILL(fraction = IrValue.Known(1f)), column.constraints.horizontal.knownValue())

        assertEquals(1, column.children.size)
        val spacer = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.SPACER, spacer.kind)
        assertEquals(SizingRule.FIXED(24f), spacer.constraints.vertical.knownValue())
    }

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
     * Checks that the transformer does not overwrite the card fill with a modifier background.
     */
    @Test
    fun `does not overwrite the card fill with a modifier background`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "FilledCardScreen.kt", """
            @Composable
            fun FilledCardScreen() {
                Card(
                    modifier = Modifier.background(Color.Red),
                    colors = CardDefaults.cardColors(containerColor = Color.Blue)
                ) {}
            }
        """)

        assertEquals(IrValue.Unknown("Multiple background paints"), root.style.background)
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
     * Checks that the transformer unwraps unstyled logic and animation wrappers transparently without styling.
     */
    @ParameterizedTest(name = "unwraps unstyled wrapper {0} transparently")
    @ValueSource(strings = [
        "AnimatedLoadingContent(isLoading = false)",
        "AnimatedVisibility(visible = true)",
        "BoxWithConstraints"
    ])
    fun `unwraps unstyled logic and animation wrappers transparently without styling`(
        wrapperCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LogicWrapperScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun LogicWrapperScreen() {
                $wrapperCall {
                    Text(text = "Unwrapped text")
                }
            }
            """
        )

        val textNode = assertIs<TextNode>(root)
        assertEquals("Unwrapped text", textNode.text)
    }

    /** A fixed false flag removes the hidden child and leaves the next sibling in place. */
    @ParameterizedTest
    @ValueSource(strings = ["false", "hidden"])
    fun `omits AnimatedVisibility content when the flag is false`(
        argument: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "VisibilityScreen.kt",
            """
            package test

            @Composable
            fun VisibilityScreen() {
                val hidden = false
                AnimatedVisibility(visible = $argument) { Text("Hidden") }
                Text("Still here")
            }
            """.trimIndent()
        )

        assertEquals("Still here", assertIs<TextNode>(root).text)
    }

    /** Retains both settled states when visibility is supplied by the app at runtime. */
    @Test
    fun `keeps both alternatives for runtime AnimatedVisibility`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "VisibilityScreen.kt",
            """
            package test

            @Composable
            fun VisibilityScreen(expanded: Boolean) {
                AnimatedVisibility(expanded) { Text("Details") }
            }
            """.trimIndent()
        )

        val alternatives = assertIs<ChoiceNode>(root).branches.map { branch ->
            branch.nodes.map { assertIs<TextNode>(it).text }
        }
        assertEquals(listOf(listOf("Details"), emptyList()), alternatives)
    }
    /**
     * Checks that the transformer wraps styled custom wrapper in ContainerNode with stack direction.
     */
    @Test
    fun `wraps styled custom wrapper in ContainerNode with stack direction`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "StyledWrapperScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.material3.Text

            @Composable
            fun StyledWrapperScreen() {
                CustomCard(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Inside custom card")
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, container.direction.knownValue())
        assertEquals("CustomCard", container.name)
        assertEquals(16f, container.padding.knownValue()!!.topDp)
        assertEquals(1, container.children.size)
        val textNode = assertIs<TextNode>(container.children.first())
        assertEquals("Inside custom card", textNode.text)
    }

    /**
     * Checks that the transformer treats external custom component without lambda as opaque LeafNode.
     */
    @Test
    fun `treats external custom component without lambda as opaque LeafNode`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LeafScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable

            @Composable
            fun LeafScreen() {
                CustomTopBar(title = "Header")
            }
            """
        )

        val leafNode = assertIs<LeafNode>(root)
        assertEquals("CustomTopBar", leafNode.name)
    }

    /**
     * Checks that the transformer extracts single template instance across loop variants into parent container.
     */
    @ParameterizedTest(name = "extracts template child from {0} loop")
    @CsvSource(
        delimiter = '|',
        value = [
            "listOf(\"Alice\", \"Bob\").forEach { name -> Text(text = name) } | name     | UNKNOWN | 0",
            "for (item in listOf(\"A\", \"B\")) { Text(text = item) }          | item     | UNKNOWN | 0",
            "repeat(3) { Text(text = \"repeated\") }                           | repeated | KNOWN   | 3",
            "repeat(0) { Text(text = \"zero\") }                               | zero     | KNOWN   | 0"
        ]
    )
    fun `extracts single template instance across loop variants into parent container`(
        loopCode: String,
        expectedText: String,
        countKind: String,
        expectedCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LoopScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LoopScreen() {
                Column {
                    $loopCode
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children.first())
        if (countKind == "KNOWN") {
            val count = assertIs<IrValue.Known<*>>(repeatNode.count)
            assertEquals(expectedCount, count.value)
        } else {
            assertIs<IrValue.Unknown>(repeatNode.count)
        }
        val child = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals(expectedText, child.text)
    }

    /**
     * Checks that a loop over an enum's constants repeats once per declared constant,
     * while a loop over another property of the same name stays unknown.
     */
    @ParameterizedTest(name = "{0} gives count {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Tab.entries.forEach { tab -> Text(text = tab.name) }  | 3",
            "Tab.values().forEach { tab -> Text(text = tab.name) } | 3",
            "Holder.entries.forEach { tab -> Text(text = tab) }    | -1"
        ]
    )
    fun `counts the constants of an iterated enum`(
        loopCode: String,
        expectedCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "TabScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text

            enum class Tab { Home, Search, Settings }

            object Holder { val entries = listOf("A") }

            @Composable
            fun TabScreen() {
                Row {
                    $loopCode
                }
            }
            """
        )

        val repeatNode = assertIs<RepeatNode>(assertIs<ContainerNode>(root).children.single())

        if (expectedCount >= 0) {
            assertEquals(IrValue.Known(expectedCount), repeatNode.count)
        } else {
            assertIs<IrValue.Unknown>(repeatNode.count)
        }
    }

    /**
     * A gap passed by name, e.g. `Arrangement.spacedBy(ItemGap)` with `private val ItemGap = 12.dp`,
     * is read like a named padding value in rows, columns and lazy lists.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Column(verticalArrangement = Arrangement.spacedBy(ItemGap)) { Text(\"A\") }",
            "Row(horizontalArrangement = Arrangement.spacedBy(ItemGap)) { Text(\"A\") }",
            "LazyColumn(verticalArrangement = Arrangement.spacedBy(ItemGap)) { item { Text(\"A\") } }"
        ]
    )
    fun `reads a named arrangement gap declared in the file`(
        container: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "GapScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.material3.Text
            import androidx.compose.ui.unit.dp

            private val ItemGap = 12.dp

            @Composable
            fun GapScreen() {
                $container
            }
            """
        )

        assertEquals(IrValue.Known(Spacing.Uniform(12f)), assertIs<ContainerNode>(root).spacing)
    }

    /**
     * Checks that a loop yielding no UI nodes does not emit a RepeatNode.
     */
    @Test
    fun `loop yielding no UI nodes emits no RepeatNode`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NoUiLoopScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun NoUiLoopScreen() {
                Column {
                    repeat(3) {
                        val x = it * 2
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertTrue(container.children.isEmpty())
    }

    /**
     * Checks that the transformer resolves local variable declarations when extracting repeat counts.
     */
    @Test
    fun `resolves local variable declarations when extracting repeat counts`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LocalRepeatScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LocalRepeatScreen() {
                val repeatTimes = 4
                Column {
                    repeat(repeatTimes) {
                        Text(text = "Repeated")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children.first())
        val count = assertIs<IrValue.Known<*>>(repeatNode.count)
        assertEquals(4, count.value)
        val child = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals("Repeated", child.text)
    }

    /**
     * Checks that the transformer maps if-else expression into ChoiceNode with both alternative branches.
     */
    @Test
    fun `maps if-else expression into ChoiceNode with both alternative branches`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "IfElseScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun IfElseScreen(isEditing: Boolean) {
                Column {
                    if (isEditing) {
                        Text(text = "Edit Mode")
                        Text(text = "Form")
                    } else {
                        Text(text = "View Mode")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children.first())
        assertFalse(choice.isOptional)
        assertEquals(
            listOf(listOf("Edit Mode", "Form"), listOf("View Mode")),
            choice.branches.map { branch -> branch.nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * `if (showBar) CatalogBottomBar()` gives an optional bar that is still marked as the bottom bar,
     * so it can be matched with a design "Tab Bar".
     */
    @Test
    fun `keeps the bottom bar mark on a bar shown by a condition`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val parsed = psi.createAndParse(
            tempDir,
            "OptionalBarScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text

            @Composable
            fun OptionalBarScreen(showBar: Boolean) {
                Column {
                    Text("Body")
                    if (showBar) CatalogBottomBar()
                }
            }

            @Composable
            fun CatalogBottomBar() {
                Row { Text("Home") }
            }
            """.trimIndent()
        )
        val hints = ComposeMatchHintsBuilder()

        val root = psi.transformer.transform(parsed, psi.resolver.resolve(parsed), matchHints = hints, material3 = TEST_MATERIAL3)

        val bar = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.last())
        assertEquals(true to NavigationRegion.BOTTOM, bar.isOptional to hints.build().navigationRegion(bar))
    }

    /**
     * Checks that the transformer maps single if statement into child nodes marked with isOptional true.
     */
    @Test
    fun `maps single if statement into child nodes marked with isOptional true`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SingleIfScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun SingleIfScreen(hasError: Boolean) {
                Column {
                    if (hasError) {
                        Text(text = "Error message")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val textNode = assertIs<TextNode>(container.children.first())
        assertTrue(textNode.isOptional)
        assertEquals("Error message", textNode.text)
    }

    /**
     * Checks that the transformer maps when expression into ChoiceNode with branches for each entry.
     */
    @Test
    fun `maps when expression into ChoiceNode with branches for each entry`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "WhenScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun WhenScreen(state: Int) {
                Column {
                    when (state) {
                        1 -> Text(text = "Step 1")
                        2 -> Text(text = "Step 2")
                        else -> {}
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children.first())
        assertFalse(choice.isOptional)
        assertEquals(
            listOf(listOf("Step 1"), listOf("Step 2"), emptyList()),
            choice.branches.map { branch -> branch.nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * Checks that the transformer keeps multiple nodes under one shared condition.
     */
    @ParameterizedTest
    @ValueSource(strings = ["if (present)", "value?.let"])
    fun `keeps multiple nodes under one shared condition`(
        condition: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "GroupedScreen.kt", """
            @Composable
            fun GroupedScreen(present: Boolean, value: String?) {
                $condition {
                    Text("First")
                    if (present) Text("Nested")
                }
            }
        """)

        val choice = assertIs<ChoiceNode>(root)
        val branches = choice.branches.map { branch ->
            branch.nodes.map { node -> assertIs<TextNode>(node).let { it.text to it.isOptional } }
        }
        assertEquals(listOf(listOf("First" to false, "Nested" to true), emptyList()), branches)
    }

    /**
     * Checks that the transformer preserves the position of an explicit empty if alternative.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = ';',
        value = [
            "if (present) Text(value) else {}; 1; 0",
            "if (present) {} else Text(value); 0; 1"
        ]
    )
    fun `preserves the position of an explicit empty if alternative`(
        expression: String,
        thenCount: Int,
        elseCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "EmptyBranchScreen.kt", """
            @Composable
            fun EmptyBranchScreen(present: Boolean, value: String) {
                $expression
            }
        """)

        val choice = assertIs<ChoiceNode>(root)
        assertEquals(listOf(thenCount, elseCount), choice.branches.map { it.nodes.size })
    }

    /**
     * Checks that the transformer makes a single safe let child optional and skips nonvisual let content.
     */
    @Test
    fun `makes a single safe let child optional and skips nonvisual let content`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "SafeLetScreen.kt", """
            @Composable
            fun SafeLetScreen(value: String?) {
                value?.let { println(it) }
                value?.let { Text(it) }
            }
        """)

        assertTrue(assertIs<TextNode>(root).isOptional)
    }

    /**
     * Checks that the transformer nests guard continuations and keeps preceding UI outside the choice.
     */
    @Test
    fun `nests guard continuations and keeps preceding UI outside the choice`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "GuardScreen.kt", """
            @Composable
            fun GuardScreen(loading: Boolean, missing: Boolean) {
                Scaffold(content = {
                    Text("Header")
                    if (loading) {
                        Text("Loading")
                        return@Scaffold
                    }
                    if (missing) return@Scaffold
                    Text("Main")
                })
            }
        """)

        val children = assertIs<ContainerNode>(root).children
        val loading = assertIs<ChoiceNode>(children[1])
        val missing = assertIs<ChoiceNode>(loading.branches[1].nodes.single())
        val alternatives = listOf(
            listOf(children[0]),
            loading.branches[0].nodes,
            missing.branches[0].nodes,
            missing.branches[1].nodes
        )
        assertEquals(
            listOf(listOf("Header"), listOf("Loading"), emptyList(), listOf("Main")),
            alternatives.map { nodes -> nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * Checks that the transformer keeps the outer continuation after a return targeting an inner lambda.
     */
    @Test
    fun `keeps the outer continuation after a return targeting an inner lambda`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "InnerReturnScreen.kt", """
            @Composable
            fun InnerReturnScreen(skip: Boolean) {
                Column {
                    if (skip) {
                        Box inner@ {
                            Text("Inner")
                            return@inner
                        }
                    }
                    Text("Main")
                }
            }
        """)

        val children = assertIs<ContainerNode>(root).children
        assertEquals("Main" to false, assertIs<TextNode>(children.last()).let { it.text to it.isOptional })
    }

    /**
     * Checks that the transformer keeps alert dialog visual slots together under the original condition.
     */
    @Test
    fun `keeps alert dialog visual slots together under the original condition`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "DialogScreen.kt", """
            @Composable
            fun DialogScreen(show: Boolean) {
                if (show) {
                    AlertDialog(
                        onDismissRequest = { DismissEvent() },
                        title = { Text("Title") },
                        text = { Text("Body") },
                        dismissButton = { Text("Cancel") },
                        confirmButton = { Text("Confirm") }
                    )
                }
            }
        """)

        val dialog = assertIs<ContainerNode>(root)
        val actions = assertIs<ContainerNode>(dialog.children.last())
        val slotTexts = listOf(dialog.children.dropLast(1), actions.children).map { nodes ->
            nodes.map { assertIs<TextNode>(it).text }
        }
        assertEquals(true to listOf(listOf("Title", "Body"), listOf("Cancel", "Confirm")), dialog.isOptional to slotTexts)
    }

    /**
     * Checks that the transformer transforms real-world LifeTogether FamilyScreen extracting full hierarchy across wrappers and loops.
     */
    @Test
    fun `transforms real-world LifeTogether FamilyScreen extracting full hierarchy across wrappers and loops`(
        psi: PsiTestEnvironment
    ) {
        val lifetogetherPath = realWorldScreen("lt_family.kt")
        val parsed = psi.parser.parseFile(lifetogetherPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "FamilyScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is Scaffold container
        val scaffoldContainer = assertIs<ContainerNode>(root)
        assertTrue(scaffoldContainer.children.isNotEmpty())

        // Find the topBar (AppTopBar)
        val topBar = scaffoldContainer.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        // Content contains the LazyColumn (unwrapped from AnimatedLoadingContent) and the dialog ChoiceNode
        val bodyContent = scaffoldContainer.children.drop(1)
        assertTrue(bodyContent.size >= 2)

        val lazyColumn = assertIs<ContainerNode>(bodyContent.first())
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())
        assertEquals("LazyColumn", lazyColumn.name)

        // LazyColumn contains 2 items: the main content Column and the bottom Spacer
        assertEquals(2, lazyColumn.children.size)
        val mainColumn = assertIs<ContainerNode>(lazyColumn.children.first())
        assertEquals(LayoutDirection.VERTICAL, mainColumn.direction.knownValue())

        // Main Column contains Box, inlined FamilyTogetherSinceRow, TextHeadingMedium, members.forEach ProfileDetails, Spacers, and SettingsItems
        assertTrue(mainColumn.children.size >= 5)

        // Find image Box and verify the directional token (top = LifeTogetherTokens.spacing.medium). It comes
        // before `.clip(...)` and `.background(...)`, so it is the box's margin.
        val centerBox = assertIs<ContainerNode>(mainColumn.children.first())
        val topEndBox = assertIs<ContainerNode>(centerBox.children.first())
        val imageBox = assertIs<ContainerNode>(topEndBox.children.first())
        val imageMargin = assertIs<PaddingValues>(imageBox.margin.knownValue())
        assertEquals(0f, imageMargin.topDp)
        val topPaddingToken = assertIs<DimensionValue.TokenRef>(
            imageMargin.contributions.getValue(PaddingEdge.TOP).single().knownValue()
        )
        assertEquals("medium", topPaddingToken.name)
        assertEquals(16f, topPaddingToken.suggestedDp)

        // Dialog handling is extracted as a ChoiceNode
        val dialogChoice = assertIs<ChoiceNode>(bodyContent[1])
        assertTrue(dialogChoice.branches.isNotEmpty())
    }

    /**
     * Checks that the transformer transforms real-world LifeTogether SettingsScreen preserving the optional admin section in LazyColumn.
     */
    @Test
    fun `transforms real-world LifeTogether SettingsScreen preserving optional admin section in LazyColumn`(
        psi: PsiTestEnvironment
    ) {
        val settingsPath = realWorldScreen("lt_settings.kt")
        val parsed = psi.parser.parseFile(settingsPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "SettingsScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is synthetic vertical Container wrapping Scaffold and ActionSheet ChoiceNode
        val rootContainer = assertIs<ContainerNode>(root)
        val scaffold = assertIs<ContainerNode>(rootContainer.children.first())

        // TopBar is AppTopBar
        val topBar = scaffold.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        // LazyColumn is unwrapped from AnimatedLoadingContent in content lambda
        val lazyColumn = assertIs<ContainerNode>(scaffold.children[1])
        assertEquals("LazyColumn", lazyColumn.name)
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())

        // LazyColumn outer padding preserves small token across all edges alongside innerPadding parameter
        val lazyPadding = assertIs<PaddingValues>(lazyColumn.padding.knownValue())
        assertEquals(0f, lazyPadding.topDp)
        assertEquals(0f, lazyPadding.bottomDp)
        assertEquals(0f, lazyPadding.startDp)
        assertEquals(0f, lazyPadding.endDp)
        for (edge in listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM, PaddingEdge.START, PaddingEdge.END)) {
            val edgeContributions = lazyPadding.contributions.getValue(edge)
            assertTrue(edgeContributions.any { it is IrValue.Unknown })
            val token = assertIs<DimensionValue.TokenRef>(
                edgeContributions.last().knownValue()
            )
            assertEquals("small", token.name)
            assertEquals(8f, token.suggestedDp)
        }

        // LazyColumn scrollContentInsets preserves bottom token from contentPadding = PaddingValues(...)
        val scrollInsets = assertIs<PaddingValues>(lazyColumn.scrollContentInsets.knownValue())
        assertEquals(0f, scrollInsets.bottomDp)
        val bottomInsetToken = assertIs<DimensionValue.TokenRef>(
            scrollInsets.contributions.getValue(PaddingEdge.BOTTOM).single().knownValue()
        )
        assertEquals("bottomInsetMedium", bottomInsetToken.name)

        // LazyColumn contains 3 sections: profile/family, admin (conditional), and about
        assertEquals(3, lazyColumn.children.size)

        // Section 0: Profile/Family settings (non-optional)
        val profileSection = assertIs<ContainerNode>(lazyColumn.children[0])
        assertFalse(profileSection.isOptional)

        // Section 1: Admin section from `if (content.isAdmin) { item { Column { ... } } }`
        val adminSection = assertIs<ContainerNode>(lazyColumn.children[1])
        assertTrue(adminSection.isOptional)
        assertEquals("Column", adminSection.name)
        val adminHeading = assertIs<LeafNode>(adminSection.children[0])
        assertEquals("TextHeadingMedium", adminHeading.name)

        // Section 2: About / version / User ID section (non-optional)
        val aboutSection = assertIs<ContainerNode>(lazyColumn.children[2])
        assertFalse(aboutSection.isOptional)
    }

    /**
     * Checks that the transformer transforms real-world LifeTogether SignupScreen extracting symmetric vertical padding tokens.
     */
    @Test
    fun `transforms real-world LifeTogether SignupScreen extracting symmetric vertical padding tokens`(
        psi: PsiTestEnvironment
    ) {
        val signupPath = realWorldScreen("lt_signup.kt")
        val parsed = psi.parser.parseFile(signupPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "SignupScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is Scaffold
        val scaffold = assertIs<ContainerNode>(root)
        val topBar = scaffold.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        val lazyColumn = assertIs<ContainerNode>(scaffold.children[1])
        assertEquals("LazyColumn", lazyColumn.name)

        // LazyColumn contains 1 item: the form Column
        val formColumn = assertIs<ContainerNode>(lazyColumn.children.single())
        assertEquals("Column", formColumn.name)

        val formPadding = assertIs<PaddingValues>(formColumn.padding.knownValue())
        assertEquals(0f, formPadding.topDp)
        assertEquals(0f, formPadding.bottomDp)
        assertEquals(0f, formPadding.startDp)
        assertEquals(0f, formPadding.endDp)

        for (edge in listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM)) {
            val token = assertIs<DimensionValue.TokenRef>(
                formPadding.contributions.getValue(edge).single().knownValue()
            )
            assertEquals("xLarge", token.name)
            assertEquals(32f, token.suggestedDp)
        }
    }

    /**
     * Checks that the transformer transforms real-world a-bookshelf BookshelfScreen preserving conditional and choice lazy items in original order.
     */
    @Test
    fun `transforms real-world a-bookshelf BookshelfScreen preserving conditional and choice lazy items in original order`(
        psi: PsiTestEnvironment
    ) {
        val bookshelfPath = realWorldScreen("ab_bookshelf.kt")
        val parsed = psi.parser.parseFile(bookshelfPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "BookshelfScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is synthetic vertical Container wrapping LazyColumn and BookshelfFilterSheet
        val rootContainer = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, rootContainer.direction.knownValue())
        assertEquals(2, rootContainer.children.size)

        // LazyColumn unwrapped from MainScreenContainer
        val lazyColumn = assertIs<ContainerNode>(rootContainer.children[0])
        assertEquals("LazyColumn", lazyColumn.name)
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())

        // LazyColumn contains 7 items in original declaration order
        assertEquals(7, lazyColumn.children.size)

        // 0: PageHeader (item, non-optional)
        val pageHeader = assertIs<LeafNode>(lazyColumn.children[0])
        assertEquals("PageHeader", pageHeader.name)
        assertFalse(pageHeader.isOptional)

        // 1: SearchAndFiltersBar (item, non-optional)
        val searchBar = assertIs<LeafNode>(lazyColumn.children[1])
        assertEquals("SearchAndFiltersBar", searchBar.name)
        assertFalse(searchBar.isOptional)

        // 2: WaitingUpdateSection (conditional item without else -> isOptional)
        val waitingSection = assertIs<LeafNode>(lazyColumn.children[2])
        assertEquals("WaitingUpdateSection", waitingSection.name)
        assertTrue(waitingSection.isOptional)

        // 3: Loading Box (conditional item without else -> isOptional)
        val loadingBox = assertIs<ContainerNode>(lazyColumn.children[3])
        assertEquals("Box", loadingBox.name)
        assertTrue(loadingBox.isOptional)

        // 4: Books found count (conditional item without else -> isOptional)
        val countText = assertIs<TextNode>(lazyColumn.children[4])
        assertTrue(countText.isOptional)

        // 5: Choice between empty state Box and BookCard template (if-else -> ChoiceNode)
        val booksChoice = assertIs<ChoiceNode>(lazyColumn.children[5])
        assertFalse(booksChoice.isOptional)
        assertEquals(2, booksChoice.branches.size)

        val emptyBox = assertIs<ContainerNode>(booksChoice.branches[0].nodes.single())
        assertEquals("Box", emptyBox.name)

        val repeatNode = assertIs<RepeatNode>(booksChoice.branches[1].nodes.single())
        assertIs<IrValue.Unknown>(repeatNode.count)
        val bookCard = assertIs<LeafNode>(repeatNode.nodes.single())
        assertEquals("BookCard", bookCard.name)

        // 6: PaginationRow (conditional item without else -> isOptional)
        val pagination = assertIs<LeafNode>(lazyColumn.children[6])
        assertEquals("PaginationRow", pagination.name)
        assertTrue(pagination.isOptional)

        // BookshelfFilterSheet outside the LazyColumn
        val filterSheet = assertIs<LeafNode>(rootContainer.children[1])
        assertEquals("BookshelfFilterSheet", filterSheet.name)
        assertTrue(filterSheet.isOptional)
    }

    /**
     * Checks that the transformer transforms real-world a-bookshelf BookDetailScreen preserving repeats in FlowRow and stats grid.
     */
    @Test
    fun `transforms real-world a-bookshelf BookDetailScreen preserving repeats in FlowRow and stats grid`(
        psi: PsiTestEnvironment
    ) {
        val detailPath = realWorldScreen("ab_bookdetails.kt")
        val parsed = psi.parser.parseFile(detailPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "BookDetailScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        fun findNodes(node: LayoutNode, predicate: (LayoutNode) -> Boolean): List<LayoutNode> {
            val result = mutableListOf<LayoutNode>()
            if (predicate(node)) result.add(node)
            when (node) {
                is ContainerNode -> result.addAll(node.children.flatMap { findNodes(it, predicate) })
                is ChoiceNode -> result.addAll(node.branches.flatMap { branch -> branch.nodes.flatMap { findNodes(it, predicate) } })
                is RepeatNode -> result.addAll(node.nodes.flatMap { findNodes(it, predicate) })
                else -> {}
            }
            return result
        }

        val allRepeats = findNodes(root) { it is RepeatNode }.filterIsInstance<RepeatNode>()
        assertTrue(allRepeats.isNotEmpty())

        // 1. Genres FlowRow repeat containing SuggestionChip template
        val genresRepeat = allRepeats.first { repeat ->
            repeat.nodes.any { child ->
                (child is ContainerNode && child.name == "SuggestionChip") ||
                    (child is LeafNode && child.name == "SuggestionChip")
            }
        }
        assertIs<IrValue.Unknown>(genresRepeat.count)
        assertEquals(1, genresRepeat.nodes.size)

        // 2. Stats grid for-loop repeat containing Row template
        val statsGridRepeat = allRepeats.first { repeat ->
            repeat.nodes.any { child ->
                child is ContainerNode && (child.name == "Row" || child.direction.knownValue() == LayoutDirection.HORIZONTAL)
            }
        }
        assertIs<IrValue.Unknown>(statsGridRepeat.count)
        assertEquals(1, statsGridRepeat.nodes.size)
        val statRow = assertIs<ContainerNode>(statsGridRepeat.nodes.single())
        assertTrue(statRow.children.isNotEmpty())
    }

    /**
     * Checks that the transformer places weight on the padding wrapper that the parent lays out.
     */
    @ParameterizedTest
    @ValueSource(strings = [
        "Text(\"Action\", modifier = Modifier.weight(2f, fill = false).padding(8.dp))",
        "Button(onClick = {}, modifier = Modifier.weight(2f, fill = false).padding(8.dp)) { Text(\"Action\") }"
    ])
    fun `places weight on the padding wrapper that the parent lays out`(
        childCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "WeightedScreen.kt", """
            @Composable
            fun WeightedScreen() {
                Row { $childCall }
            }
        """)
        val row = assertIs<ContainerNode>(root)
        val wrapper = assertIs<ContainerNode>(row.children.single())

        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(2f), IrValue.Known(false))) to IrValue.Absent, wrapper.constraints.weight to wrapper.children.single().constraints.weight)
    }

    /**
     * Checks that the transformer keeps an inlined call weight on the nodes emitted by its alternatives.
     */
    @Test
    fun `keeps an inlined call weight on the nodes emitted by its alternatives`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "WeightedChoiceScreen.kt", """
            @Composable
            fun WeightedChoiceScreen(show: Boolean) {
                Row { ConditionalItem(show, Modifier.weight(2f)) }
            }

            @Composable
            private fun ConditionalItem(show: Boolean, modifier: Modifier) {
                if (show) Text("Visible", modifier) else {}
            }
        """)
        val row = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(row.children.single())

        assertEquals(
            IrValue.Absent to listOf(listOf(IrValue.Known(LayoutWeight(IrValue.Known(2f), IrValue.Known(true)))), emptyList()),
            choice.constraints.weight to choice.branches.map { branch -> branch.nodes.map { it.constraints.weight } }
        )
    }

    /**
     * Checks that the transformer wraps padded TextNode in synthetic STACK ContainerNode preserving padding.
     */
    @Test
    fun `wraps padded TextNode in synthetic STACK ContainerNode preserving padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PaddedTextScreen.kt",
            """
            package test
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.layout.padding

            @Composable
            fun PaddedTextScreen() {
                Text("Padded Text", modifier = Modifier.padding(16.dp))
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, wrapper.direction.knownValue())
        assertEquals(PaddingValues.all(16f), wrapper.padding.knownValue())
        assertEquals(1, wrapper.children.size)
        val text = assertIs<TextNode>(wrapper.children[0])
        assertEquals("Padded Text", text.text)
    }

    /**
     * A text has no margin of its own, so padding before its background becomes the margin of the
     * padding wrapper, while the background stays on the text.
     */
    @Test
    fun `puts padding before a text background on the wrapper's margin`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "MarginTextScreen.kt",
            """
            package test
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.padding

            @Composable
            fun MarginTextScreen() {
                Text("Tag", modifier = Modifier.padding(8.dp).background(Color.White))
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(
            IrValue.Known(PaddingValues.all(8f)) to IrValue.Known(PaddingValues()),
            wrapper.margin to wrapper.padding
        )
    }

    /**
     * Checks that the transformer creates two layer hierarchy when Button has outer Modifier padding.
     */
    @Test
    fun `creates two layer hierarchy when Button has outer Modifier padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "TwoLayerButtonScreen.kt",
            """
            package test
            import androidx.compose.material3.Button
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.layout.padding

            @Composable
            fun TwoLayerButtonScreen() {
                Button(
                    onClick = {},
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text("Submit")
                }
            }
            """
        )

        val outer = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, outer.direction.knownValue())
        assertEquals(PaddingValues.all(16f), outer.padding.knownValue())

        assertEquals(1, outer.children.size)
        val button = assertIs<ContainerNode>(outer.children[0])
        assertEquals("Button", button.name)
        assertEquals(IrValue.Known(24f), button.padding.knownValue()?.effectiveDp(PaddingEdge.START))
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
     * Checks that trailing non-composable event callbacks (`onToggle: () -> Unit`, `onClick: () -> Unit`),
     * `key(...)` runtime wrappers, and safe `?.forEach` loops preserve inlined child subtrees.
     */
    @Test
    fun `preserves inlined bodies inside key forEach and safe forEach when trailing callback is non-composable`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "GroceryPlanningScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.key

            @Composable
            fun GroceryPlanningScreen(
                categories: List<Pair<String, List<String>>>,
                optionalHints: List<String>?
            ) {
                Column {
                    LazyColumn {
                        items(categories) { category ->
                            Text(category.first)
                            category.second.forEach { itemName ->
                                key(itemName) {
                                    PlanningRow(label = itemName) {
                                        onToggle(itemName)
                                    }
                                }
                            }
                        }
                    }
                    optionalHints?.forEach { hint ->
                        Text(hint)
                    }
                }
            }

            @Composable
            fun PlanningRow(label: String, onToggle: () -> Unit) {
                Row {
                    Text(label)
                    Text("Edit")
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val lazy = assertIs<ContainerNode>(column.children[0])
        val outerRepeat = assertIs<RepeatNode>(lazy.children.single())
        val innerRepeat = assertIs<RepeatNode>(outerRepeat.nodes[1])
        val row = assertIs<ContainerNode>(innerRepeat.nodes.single())
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals("Edit", assertIs<TextNode>(row.children[1]).text)

        val optionalRepeat = assertIs<RepeatNode>(column.children[1])
        assertTrue(optionalRepeat.isOptional)
        assertIs<TextNode>(optionalRepeat.nodes.single())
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

    /**
     * Checks that inlined `@Composable` calls resolve passed `stringResource(...)` and local `val`
     * text arguments into `TextSourceKind.LITERAL`.
     */
    @Test
    fun `binds inlined text and stringResource parameters across composable boundaries`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val valuesDir = tempDir.resolve("src").resolve("main").resolve("res").resolve("values")
        Files.createDirectories(valuesDir)
        Files.writeString(
            valuesDir.resolve("strings.xml"),
            """
            <resources>
                <string name="choose_seats">Choose Seats</string>
            </resources>
            """.trimIndent()
        )
        val sourceDir = tempDir.resolve("src").resolve("main").resolve("kotlin").resolve("com").resolve("example")
        Files.createDirectories(sourceDir)
        val screenFile = sourceDir.resolve("SeatsScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.stringResource

            @Composable
            fun SeatsScreen() {
                val headerTitle = stringResource(R.string.choose_seats)
                MovieTopBar(title = headerTitle)
            }

            @Composable
            private fun MovieTopBar(title: String) {
                Text(text = title)
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = ComposeIrTransformer().transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val titleNode = assertIs<TextNode>(root)
        assertEquals("Choose Seats", titleNode.text)
        assertEquals(TextSourceKind.LITERAL, titleNode.textSourceKind)
    }

    /**
     * Checks that a string in the calling module wins over the same key in the `app` module, while
     * keys that only the `app` module defines are still found.
     */
    @Test
    fun `resolves stringResource keys with the calling module before the app module`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("settings.gradle.kts"), """include(":app", ":feature:checkout")""")
        val featureStrings = tempDir.resolve("feature/checkout/src/main/res/values/strings.xml")
        val appStrings = tempDir.resolve("app/src/main/res/values/strings.xml")
        val screenFile = tempDir.resolve("feature/checkout/src/main/kotlin/com/example/CheckoutScreen.kt")
        listOf(featureStrings, appStrings, screenFile).forEach { Files.createDirectories(it.parent) }
        Files.writeString(
            featureStrings,
            """<resources><string name="screen_title">Feature Checkout</string></resources>"""
        )
        Files.writeString(
            appStrings,
            """
            <resources>
                <string name="screen_title">Default Checkout</string>
                <string name="common_ok">OK</string>
            </resources>
            """.trimIndent()
        )
        Files.writeString(
            screenFile,
            """
            package com.example
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.stringResource

            @Composable
            fun CheckoutScreen() {
                Column {
                    Text(stringResource(R.string.screen_title))
                    Text(stringResource(R.string.common_ok))
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = assertIs<ContainerNode>(ComposeIrTransformer().transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3))

        assertEquals(listOf("Feature Checkout", "OK"), root.children.map { assertIs<TextNode>(it).text })
    }

    /**
     * Checks that inlined `@Composable` calls bind color parameters together with the caller's
     * `MaterialTheme.colorScheme` alias so expressions like `accent.copy(alpha = 0.20f)` resolve.
     */
    @Test
    fun `binds inlined color parameters and caller colorScheme aliases including alpha copy`(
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
                primary = Color(0xFF7E1E80)
            )
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("ui").resolve("ChipScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.graphics.Color
            import com.example.ui.theme.LightColors

            @Composable
            fun ChipScreen() {
                val colors = MaterialTheme.colorScheme
                AccentChip(accent = colors.primary)
            }

            @Composable
            private fun AccentChip(accent: Color) {
                Surface(color = accent.copy(alpha = 0.20f)) {
                    Text("Selected")
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
            .transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val surface = assertIs<ContainerNode>(root)
        val bg = assertIs<BackgroundStyle.Solid>(surface.style.background.knownValue())
        val token = assertIs<ColorValue.TokenRef>(bg.color)
        assertEquals(IrValue.Known("#FF7E1E80"), token.resolvedHex)
        assertEquals(IrValue.Known(0.20f), bg.alphaOverride)
    }

    /**
     * Checks that inlined `@Composable` calls bind dp arguments and parameter defaults, while unbound
     * top-level parameters remain `IrValue.Unknown` rather than becoming design token references.
     */
    @Test
    fun `binds inlined dimension parameters and defaults while keeping unbound parameters unknown`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ParamSizingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.foundation.layout.size
            import androidx.compose.foundation.layout.height
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.Dp
            import androidx.compose.ui.unit.dp

            @Composable
            fun ParamSizingScreen(unboundHeight: Dp) {
                Column(modifier = Modifier.height(unboundHeight)) {
                    SizedBox(boxSize = 24.dp)
                }
            }

            @Composable
            private fun SizedBox(boxSize: Dp, innerPadding: Dp = 12.dp) {
                Box(modifier = Modifier.size(boxSize).padding(innerPadding)) {}
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val verticalRule = assertIs<SizingRule.FIXED>(column.constraints.vertical.knownValue())
        assertIs<IrValue.Unknown>(verticalRule.measure)

        val innerBox = assertIs<ContainerNode>(column.children.single())
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), innerBox.constraints.horizontal)
        assertEquals(IrValue.Known(PaddingValues.all(12f)), innerBox.padding)
    }

    /**
     * Checks that Scaffold content wrapped in AnimatedContent or Crossfade with Modifier.padding(innerPadding)
     * unwraps transparently so the inner ChoiceNode sits directly inside Scaffold.
     */
    @ParameterizedTest(name = "unwraps {0} carrying innerPadding inside Scaffold")
    @ValueSource(strings = ["AnimatedContent", "Crossfade"])
    fun `unwraps animation wrapper carrying Scaffold innerPadding without extra container`(
        wrapperName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "AnimationScaffoldScreen.kt",
            """
            package test
            import androidx.compose.animation.AnimatedContent
            import androidx.compose.animation.Crossfade
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun AnimationScaffoldScreen(isPlanning: Boolean) {
                Scaffold { innerPadding ->
                    $wrapperName(targetState = isPlanning, modifier = Modifier.padding(innerPadding)) { planning ->
                        if (planning) {
                            Column { Text("Plan") }
                        } else {
                            Column { Text("Shop") }
                        }
                    }
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(scaffold.children.single())
        assertEquals(2, choice.branches.size)
        val firstBranchColumn = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        assertEquals("Column", firstBranchColumn.name)
    }

    /**
     * Checks that concrete modifiers (such as weight and literal dp padding) on AnimatedContent
     * propagate into each non-empty branch of an inner ChoiceNode without keeping an animation shell.
     */
    @Test
    fun `forwards weight and concrete padding from AnimatedContent onto each ChoiceNode branch`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "AnimatedWeightedChoice.kt",
            """
            package test
            import androidx.compose.animation.AnimatedContent
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun AnimatedWeightedChoice(mode: Boolean) {
                Column {
                    AnimatedContent(
                        targetState = mode,
                        modifier = Modifier.weight(1f).padding(16.dp)
                    ) { flag ->
                        if (flag) {
                            Column { Text("A") }
                        } else {
                            Row { Text("B") }
                        }
                    }
                }
            }
            """
        )

        val parentColumn = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(parentColumn.children.single())
        val firstBranch = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        val secondBranch = assertIs<ContainerNode>(choice.branches[1].nodes.single())
        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))), firstBranch.constraints.weight)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), firstBranch.padding)
        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))), secondBranch.constraints.weight)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), secondBranch.padding)
    }

    /**
     * Checks that an unknown 3rd-party wrapper with only unresolved innerPadding unwraps transparently,
     * while an unknown wrapper with concrete dp padding preserves its ContainerNode.
     */
    @Test
    fun `unwraps unknown wrapper with only innerPadding while preserving concrete padded wrapper`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ThirdPartyWrapperScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ThirdPartyWrapperScreen() {
                Scaffold { innerPadding ->
                    Column {
                        PullToRefreshBox(modifier = Modifier.padding(innerPadding)) {
                            Column { Text("Unwrapped") }
                        }
                        CustomFrame(modifier = Modifier.padding(16.dp)) {
                            Column { Text("Kept") }
                        }
                    }
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        val outerColumn = assertIs<ContainerNode>(scaffold.children.single())
        val firstChild = assertIs<ContainerNode>(outerColumn.children[0])
        val secondChild = assertIs<ContainerNode>(outerColumn.children[1])
        assertEquals("Column", firstChild.name)
        assertEquals("CustomFrame", secondChild.name)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), secondChild.padding)
    }

    /**
     * Verifies that an inlined dropdown-picker helper hosting a neutral anchor Box with a
     * fillMaxSize Row and a closed DropdownMenu collapses the Box into the Row, propagates
     * call-site weight and height onto the Row, and emits no REDUNDANT_BOX_WRAPPER warning.
     */
    @Test
    fun `unwraps neutral dropdown anchor Box and forwards helper weight and height to trigger Row`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CategoryPickerScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.height
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.DropdownMenu
            import androidx.compose.material3.DropdownMenuItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.getValue
            import androidx.compose.runtime.mutableStateOf
            import androidx.compose.runtime.remember
            import androidx.compose.runtime.setValue
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun CategoryPickerScreen() {
                Row {
                    CategoryPicker(Modifier.weight(1f).height(36.dp))
                }
            }

            @Composable
            private fun CategoryPicker(modifier: Modifier) {
                var expanded by remember { mutableStateOf(false) }
                Box(modifier) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .background(Color(0xFF3A233D), RoundedCornerShape(12.dp))
                    ) {
                        Text("Category")
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("Dairy") }, onClick = {})
                    }
                }
            }
            """
        )

        val outerRow = assertIs<ContainerNode>(root)
        val flowChildren = outerRow.children.filterNot { it.isOverlay }
        val overlayChildren = outerRow.children.filter { it.isOverlay }
        val trigger = assertIs<ContainerNode>(flowChildren.single())
        assertEquals("Row", trigger.name)
        assertEquals(LayoutDirection.HORIZONTAL, trigger.direction.knownValue())
        assertEquals(SizingRule.FILL(IrValue.Known(1f)), trigger.constraints.horizontal.knownValue())
        assertEquals(SizingRule.FIXED(36f), trigger.constraints.vertical.knownValue())
        assertEquals(
            LayoutWeight(IrValue.Known(1f), IrValue.Known(true)),
            trigger.constraints.weight.knownValue()
        )
        assertEquals(1, trigger.children.size)
        assertIs<TextNode>(trigger.children.single())
        val menuOverlay = assertIs<ContainerNode>(overlayChildren.single())
        assertEquals("DropdownMenu", menuOverlay.name)
        assertTrue(menuOverlay.isOptional)
    }

    /**
     * Verifies that a styled anchor Box or an anchor Box whose child defines a conflicting FIXED
     * dimension keeps its Box container when hosting a closed DropdownMenu.
     */
    @ParameterizedTest(name = "keeps Box when {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "anchor Box has visual styling | Box(Modifier.background(Color.Red)) { Row(Modifier.fillMaxSize()) { Text(\"Pick\") }; DropdownMenu(expanded = open, onDismissRequest = {}) {} }",
            "child defines conflicting FIXED height | Box(Modifier.height(36.dp)) { Row(Modifier.height(24.dp)) { Text(\"Pick\") }; DropdownMenu(expanded = open, onDismissRequest = {}) {} }"
        ]
    )
    fun `preserves dropdown anchor Box when styled or when child defines conflicting fixed size`(
        scenario: String,
        bodyCode: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PreservedBoxScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.height
            import androidx.compose.material3.DropdownMenu
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun PreservedBoxScreen(open: Boolean) {
                $bodyCode
            }
            """
        )

        val box = assertIs<ContainerNode>(root)
        assertEquals("Box", box.name)
        assertEquals(LayoutDirection.STACK, box.direction.knownValue())
    }

    /**
     * Checks that forwarding a `@Composable` lambda parameter by identifier name to `Row(content = content)`
     * preserves the inner container direction, styling, and caller children instead of falling back to STACK.
     */
    @Test
    fun `resolves forwarded content slot on Row inside custom composable wrapper`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedRowScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun ForwardedRowScreen() {
                PillRow {
                    Text("Deals")
                    Text("Review")
                }
            }

            @Composable
            private fun PillRow(content: @Composable () -> Unit) {
                Row(
                    modifier = Modifier.background(Color(0xFF112233)).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals("Row", row.name)
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals(16f, row.padding.knownValue()?.startDp)
        assertEquals(2, row.children.size)
        assertEquals("Deals", assertIs<TextNode>(row.children[0]).text)
        assertEquals("Review", assertIs<TextNode>(row.children[1]).text)
    }

    /**
     * Checks that forwarding named `@Composable` slot parameters to `CenterAlignedTopAppBar`
     * resolves both `navigationIcon` and `title` inside the caller's context.
     */
    @Test
    fun `resolves forwarded named slots on CenterAlignedTopAppBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedTopBarScreen.kt",
            """
            package test
            import androidx.compose.material3.CenterAlignedTopAppBar
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedTopBarScreen() {
                CustomTopBar(
                    nav = { Icon() },
                    heading = { Text("Grocery List") }
                )
            }

            @Composable
            private fun CustomTopBar(
                nav: @Composable () -> Unit,
                heading: @Composable () -> Unit
            ) {
                CenterAlignedTopAppBar(
                    navigationIcon = nav,
                    title = heading
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals("CenterAlignedTopAppBar", bar.name)
        assertEquals(2, bar.children.size)
        assertIs<LeafNode>(bar.children[0])
        assertEquals("Grocery List", assertIs<TextNode>(bar.children[1]).text)
    }

    /**
     * Checks that forwarding a `@Composable` content slot to `LazyColumn(content = body)` preserves
     * lazy container flags and extracts `RepeatNode` item templates from the caller lambda.
     */
    @Test
    fun `resolves forwarded content slot on LazyColumn`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedLazyScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.LazyListScope
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedLazyScreen(itemsList: List<String>) {
                CustomLazyList {
                    items(itemsList) {
                        Text("Item")
                    }
                }
            }

            @Composable
            private fun CustomLazyList(body: LazyListScope.() -> Unit) {
                LazyColumn(content = body)
            }
            """
        )

        val lazyColumn = assertIs<ContainerNode>(root)
        assertEquals("LazyColumn", lazyColumn.name)
        assertTrue(lazyColumn.isLazyContainer)
        val repeat = assertIs<RepeatNode>(lazyColumn.children.single())
        assertEquals("Item", assertIs<TextNode>(repeat.nodes.single()).text)
    }

    /**
     * Checks that forwarding a content slot to `NavigationBar(content = content)` extracts
     * nested `NavigationBarItem` nodes cleanly.
     */
    @Test
    fun `resolves forwarded content slot on NavigationBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedNavBarScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationBar
            import androidx.compose.material3.NavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedNavBarScreen() {
                AppBottomNav {
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Home") },
                        selected = true,
                        onClick = {}
                    )
                }
            }

            @Composable
            private fun AppBottomNav(content: @Composable () -> Unit) {
                NavigationBar(content = content)
            }
            """
        )

        val navBar = assertIs<ContainerNode>(root)
        assertEquals("NavigationBar", navBar.name)
        val navItem = assertIs<ContainerNode>(navBar.children.single())
        assertEquals("NavigationBarItem", navItem.name)
        assertEquals("Home", assertIs<TextNode>(navItem.children[1]).text)
    }

    /**
     * Checks that forwarding an unbound content slot reference on `Row(content = externalSlot)` safely
     * yields empty children without throwing.
     */
    @Test
    fun `ignores unbound forwarded slot reference safely`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "UnboundForwardedSlotScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Row
            import androidx.compose.runtime.Composable

            @Composable
            fun UnboundForwardedSlotScreen(externalSlot: @Composable () -> Unit) {
                Row(content = externalSlot)
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals("Row", row.name)
        assertTrue(row.children.isEmpty())
    }

    /**
     * A colour passed into a component and used in `Modifier.background(...)` is read from the
     * call-site argument, also when that argument names a member of a colour object in the theme
     * folder, e.g. `Cell(bg = AppColors.Blue)` with `Box(Modifier.background(bg))`.
     */
    @ParameterizedTest(name = "AppColors.{0} -> {1}")
    @CsvSource("Blue, #FF007AFF", "Green, #FF34C759")
    fun `reads a colour parameter in a background modifier from the call-site argument`(
        member: String,
        expectedHex: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Color.kt"),
            """
            package test.ui.theme
            import androidx.compose.ui.graphics.Color

            object AppColors {
                val Blue = Color(0xFF007AFF)
                val Green = Color(0xFF34C759)
            }
            """.trimIndent()
        )
        val screenDir = tempDir.resolve("ui").resolve("screens")
        Files.createDirectories(screenDir)
        val screenFile = screenDir.resolve("ColourParamScreen.kt")
        Files.writeString(
            screenFile,
            """
            package test.ui.screens
            import test.ui.theme.AppColors
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.size
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun ColourParamScreen() {
                Column {
                    Cell(bg = AppColors.${member})
                }
            }

            @Composable
            private fun Cell(bg: Color) {
                Box(modifier = Modifier.size(30.dp).background(bg)) {}
            }
            """.trimIndent()
        )
        val parsed = psi.parser.parseFile(screenFile)
        val root = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
            .transform(parsed, psi.resolver.resolve(parsed), projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val box = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        val paint = assertIs<BackgroundStyle.Solid>(box.style.background.knownValue())
        assertEquals(expectedHex, paint.color.hexValue.knownValue())
    }

    /**
     * A shape named by a same-file `val`, or passed in as a parameter, is followed once to its value,
     * so `Modifier.background(color, IconShape)` reads the 7dp corner of `RoundedCornerShape(7.dp)`.
     */
    @ParameterizedTest(name = "shape from {0}")
    @ValueSource(strings = ["val", "parameter"])
    fun `reads a named shape in a background modifier`(
        source: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val shapeArgument = if (source == "val") "IconShape" else "shape"
        val root = psi.createAndTransform(
            tempDir,
            "ShapeParamScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.size
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.graphics.Shape
            import androidx.compose.ui.unit.dp

            private val IconShape = RoundedCornerShape(7.dp)

            @Composable
            fun ShapeParamScreen() {
                Column {
                    Cell(shape = RoundedCornerShape(7.dp))
                }
            }

            @Composable
            private fun Cell(shape: Shape) {
                Box(modifier = Modifier.size(30.dp).background(Color.Blue, ${shapeArgument})) {}
            }
            """
        )

        val box = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(IrValue.Known(CornerRadius(IrValue.Known(7f), IrValue.Known(7f), IrValue.Known(7f), IrValue.Known(7f))), box.style.cornerRadius)
    }

    /**
     * Verifies that `Modifier.menuAnchor(...)` is treated as layout-neutral so following sizing
     * modifiers such as `fillMaxWidth()` are preserved.
     */
    @Test
    fun `preserves fillMaxWidth after Modifier menuAnchor`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "DropdownAnchorScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun DropdownAnchorScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(SizingRule.FILL(IrValue.Known(1f))), field.constraints.horizontal)
    }

    /**
     * Verifies that a composable lambda stored in a local `val` and passed as a slot argument is read.
     */
    @Test
    fun `reads composable lambda stored in a local val`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "LocalLambdaScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LocalLambdaScreen() {
                val body: @Composable () -> Unit = { Text("Shared content") }
                Column(content = body)
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val text = assertIs<TextNode>(column.children.single())
        assertEquals("Shared content", text.text)
    }

    /**
     * Verifies that a composable call annotated with `@Suppress` is still extracted into IR.
     */
    @Test
    fun `extracts composable call annotated with Suppress`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "AnnotatedCallScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun AnnotatedCallScreen() {
                Column {
                    @Suppress("DEPRECATION")
                    Text("Visible")
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val text = assertIs<TextNode>(column.children.single())
        assertEquals("Visible", text.text)
    }

    /**
     * Verifies that `if (uiState.isLoading)` marks the loading branch with `isLoading = true`.
     */
    @Test
    fun `marks loading branch on ChoiceBranch for isLoading condition`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "LoadingBranchScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LoadingBranchScreen(isLoading: Boolean) {
                Column {
                    if (isLoading) {
                        Box {}
                    } else {
                        Text("Loaded")
                    }
                }
            }
            """
        )

        val choice = assertIs<ChoiceNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(2, choice.branches.size)
        assertTrue(choice.branches[0].isLoading)
        assertFalse(choice.branches[1].isLoading)
    }

    /**
     * Verifies that a 48dp vector drawable inside `IconButton` is read from `res/drawable` and
     * capped at Material 3's 40dp icon button surface.
     */
    @Test
    fun `caps 48dp drawable Icon inside IconButton to 40dp`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val drawableFile = tempDir.resolve("app/src/main/res/drawable/ic_back.xml")
        Files.createDirectories(drawableFile.parent)
        Files.writeString(
            drawableFile,
            """<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="48dp" android:height="48dp" />"""
        )
        val screenFile = tempDir.resolve("app/src/main/java/test/TopBarScreen.kt")
        Files.createDirectories(screenFile.parent)
        Files.writeString(
            screenFile,
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.IconButton
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.painterResource

            @Composable
            fun TopBarScreen() {
                IconButton(onClick = {}) {
                    Icon(painter = painterResource(R.drawable.ic_back), contentDescription = null)
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val root = psi.transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3)
        val button = assertIs<ContainerNode>(root)
        val icon = assertIs<LeafNode>(button.children.single())
        assertEquals(IrValue.Known(SizingRule.FIXED(40f)), icon.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(40f)), icon.constraints.vertical)
    }
}

/**
 * Resolves a real-world Compose screen stored in `src/test/resources/realworld/`.
 *
 * @param fileName file name of the screen, e.g. `lt_family.kt`.
 * @return path to the screen on the test classpath.
 */
private fun realWorldScreen(fileName: String): Path {
    val resource = requireNotNull(ComposeIrTransformerTest::class.java.getResource("/realworld/$fileName")) {
        "Missing test resource realworld/$fileName"
    }
    return Path.of(resource.toURI())
}
