package alanna.compose.parser.theme

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [ComposeThemeParser], verifying syntactic extraction of color palettes
 * and semantic design tokens from `Theme.kt` and `Color.kt` files (FR-15, Rule 3).
 */
@ExtendWith(PsiTestExtension::class)
class ComposeThemeParserTest {

    private val themeParser = ComposeThemeParser()

    /**
     * Checks that the theme parser parses all supported light and dark color scheme function variants.
     */
    @ParameterizedTest(name = "parses scheme {0} into light={1}")
    @CsvSource(
        "lightColorScheme, true",
        "lightColors, true",
        "lightTheme, true",
        "darkColorScheme, false",
        "darkColors, false",
        "darkTheme, false"
    )
    fun `parses all supported light and dark color scheme function variants`(
        functionName: String,
        isLight: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.ui.graphics.Color

            val Purple40 = Color(0xFF6650a4)
            val Scheme = $functionName(
                primary = Purple40
            )
            """
        )

        val tokens = themeParser.parse(file.ktFile, TEST_MATERIAL3)

        if (isLight) {
            assertEquals("#FF6650A4", tokens.light["primary"])
            assertTrue(tokens.dark.isEmpty())
        } else {
            assertEquals("#FF6650A4", tokens.dark["primary"])
            assertTrue(tokens.light.isEmpty())
        }
    }

    /**
     * Checks that the theme parser resolves various color argument expressions into correct hex tokens.
     */
    @ParameterizedTest(name = "resolves argument {0} -> token {1}={2}")
    @CsvSource(
        delimiter = ';',
        value = [
            "primary = Purple40; primary; #FF6650A4",
            "primary = BrandPrimary; primary; #FF1E88E5",
            "primary = Palette.Purple40; primary; #FF6650A4",
            "primary = Color(0xFF1E88E5); primary; #FF1E88E5",
            "surface = Color.White; surface; #FFFFFFFF",
            "customAccent = Color(0xFFFF4081); customAccent; #FFFF4081"
        ]
    )
    fun `resolves various color argument expressions into correct hex tokens`(
        argumentDeclaration: String,
        expectedTokenName: String,
        expectedHex: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val colorFile = psi.createAndParse(
            tempDir,
            "Color.kt",
            """
            package com.example.ui.theme
            import androidx.compose.ui.graphics.Color

            val Purple40 = Color(0xFF6650A4)
            val BasePrimary = Color(0xFF1E88E5)
            val BrandPrimary = BasePrimary

            object Palette {
                val Purple40 = Color(0xFF6650A4)
            }
            """
        )

        val themeFile = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color

            val LightColors = lightColorScheme(
                $argumentDeclaration
            )
            """
        )

        val tokens = themeParser.parse(listOf(colorFile.ktFile, themeFile.ktFile), TEST_MATERIAL3)
        assertEquals(expectedHex, tokens.light[expectedTokenName])
    }

    /**
     * Checks that the theme parser parses both light and dark color schemes declared in the same theme file.
     */
    @Test
    fun `parses both light and dark color schemes declared in the same theme file`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeFile = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color

            private val DarkColorScheme = darkColorScheme(
                primary = Color(0xFFD0BCFF),
                secondary = Color(0xFFCCC2DC)
            )

            private val LightColorScheme = lightColorScheme(
                primary = Color(0xFF6650A4),
                secondary = Color(0xFF625B71)
            )
            """
        )

        val tokens = themeParser.parse(themeFile.ktFile, TEST_MATERIAL3)

        assertEquals("#FF6650A4", tokens.light["primary"])
        assertEquals("#FF625B71", tokens.light["secondary"])
        assertEquals("#FFD0BCFF", tokens.dark["primary"])
        assertEquals("#FFCCC2DC", tokens.dark["secondary"])
    }

    /**
     * Checks that the theme parser resolves positional arguments according to standard Material 3 parameter order.
     */
    @Test
    fun `resolves positional arguments according to standard Material 3 parameter order`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeFile = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color

            val LightColors = lightColorScheme(
                Color(0xFF6650a4),
                Color.White
            )
            """
        )

        val tokens = themeParser.parse(themeFile.ktFile, TEST_MATERIAL3)

        assertEquals("#FF6650A4", tokens.light["primary"])
        assertEquals("#FFFFFFFF", tokens.light["onPrimary"])
    }

    /**
     * Checks that the theme parser safely returns empty ThemeTokensMap when file collection is empty.
     */
    @Test
    fun `safely returns empty ThemeTokensMap when file collection is empty`() {
        val emptyTokens = themeParser.parse(emptyList(), TEST_MATERIAL3)
        assertTrue(emptyTokens.light.isEmpty())
        assertTrue(emptyTokens.dark.isEmpty())
    }

    /**
     * Checks that the theme parser safely returns empty ThemeTokensMap when files contain no color schemes.
     */
    @Test
    fun `safely returns empty ThemeTokensMap when files contain no color schemes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val plainFile = psi.createAndParse(
            tempDir,
            "Plain.kt",
            """
            package com.example.ui
            fun PlainFunction() {}
            """
        )
        val plainTokens = themeParser.parse(plainFile.ktFile, TEST_MATERIAL3)
        assertTrue(plainTokens.light.isEmpty())
        assertTrue(plainTokens.dark.isEmpty())
    }

    /**
     * Checks that the theme parser ignores unresolvable palette aliases without throwing exceptions.
     */
    @Test
    fun `ignores unresolvable palette aliases without throwing exceptions`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val brokenFile = psi.createAndParse(
            tempDir,
            "Broken.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme

            val BrokenColor = NonExistentColor
            val BrokenScheme = lightColorScheme(primary = BrokenColor)
            """
        )
        val brokenTokens = themeParser.parse(brokenFile.ktFile, TEST_MATERIAL3)
        assertTrue(brokenTokens.light.isEmpty())
    }

    /**
     * Checks that a token reference receives the hex values from both palettes.
     */
    @Test
    fun `ThemeTokensMap resolveToken enriches TokenRef with resolved hex values`() {
        val map = ThemeTokensMap(
            light = mapOf("primary" to "#FF6650A4"),
            dark = mapOf("primary" to "#FFD0BCFF")
        )

        val unresolvedToken = ColorValue.TokenRef("primary")
        val enrichedToken = map.resolveToken(unresolvedToken)

        assertEquals("primary", enrichedToken.name)
        assertEquals(IrValue.Known("#FF6650A4"), enrichedToken.resolvedHex)
        assertEquals(IrValue.Known("#FFD0BCFF"), enrichedToken.resolvedDarkHex)
        assertEquals(IrValue.Known("#FF6650A4"), enrichedToken.hexValue)
    }

    /**
     * Checks that an unrecognized token has unknown hex values in both palettes.
     */
    @Test
    fun `ThemeTokensMap resolveToken safely leaves hex values null when token is unknown`() {
        val map = ThemeTokensMap(
            light = mapOf("primary" to "#FF6650A4"),
            dark = mapOf("primary" to "#FFD0BCFF")
        )

        val unknownToken = ColorValue.TokenRef("customUnknown")
        val result = map.resolveToken(unknownToken)

        assertEquals("customUnknown", result.name)
        assertEquals(IrValue.Unknown(), result.resolvedHex)
        assertEquals(IrValue.Unknown(), result.resolvedDarkHex)
    }

    /**
     * Checks that literals are returned as supplied and token references receive their palette values.
     */
    @Test
    fun `ThemeTokensMap resolveColor handles both Literal and TokenRef correctly`() {
        val map = ThemeTokensMap(
            light = mapOf("primary" to "#FF6650A4"),
            dark = mapOf("primary" to "#FFD0BCFF")
        )

        // Literal colors should be returned unmodified
        val literal = ColorValue.Literal("#FFFFFFFF")
        assertEquals(literal, map.resolveColor(literal))

        // TokenRef colors should be enriched with light and dark resolved hex values
        val token = ColorValue.TokenRef("primary")
        val resolved = map.resolveColor(token)
        val resolvedToken = assertIs<ColorValue.TokenRef>(resolved)
        assertEquals(IrValue.Known("#FF6650A4"), resolvedToken.resolvedHex)
        assertEquals(IrValue.Known("#FFD0BCFF"), resolvedToken.resolvedDarkHex)
    }

    /**
     * Checks that a dimension token receives its dp value when the theme defines it and stays unresolved otherwise.
     */
    @Test
    fun `ThemeTokensMap resolves dimension tokens when present and keeps unknown otherwise`() {
        val map = ThemeTokensMap(
            dimensions = mapOf("spacing.small" to 8f, "spacing.medium" to 16f)
        )

        val knownToken = DimensionValue.TokenRef("spacing.small")
        val resolvedKnown = map.resolveDimensionToken(knownToken)
        assertEquals(IrValue.Known(8f), resolvedKnown.valueDp)

        val unknownToken = DimensionValue.TokenRef("spacing.large")
        val resolvedUnknown = map.resolveDimensionToken(unknownToken)
        assertEquals(unknownToken.valueDp, resolvedUnknown.valueDp)
    }

    /**
     * Checks that the theme parser extracts custom shapes from Shapes constructor calls with named arguments.
     */
    @Test
    fun `parses Shapes constructor with named arguments and dp literals`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(
            tempDir,
            "Shape.kt",
            """
            package com.example.ui.theme
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Shapes
            import androidx.compose.ui.unit.dp

            val AppShapes = Shapes(
                small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(16.dp),
                large = RoundedCornerShape(20.dp),
                extraLarge = RoundedCornerShape(24.dp)
            )
            """
        )

        val tokens = themeParser.parse(file.ktFile, TEST_MATERIAL3)

        assertEquals(CornerRadius.all(12f), tokens.shapes["small"])
        assertEquals(CornerRadius.all(16f), tokens.shapes["medium"])
        assertEquals(CornerRadius.all(20f), tokens.shapes["large"])
        assertEquals(CornerRadius.all(24f), tokens.shapes["extraLarge"])
    }

    /**
     * Checks that the theme parser resolves shape references from top-level shape property declarations.
     */
    @Test
    fun `parses Shapes constructor with referenced top-level shapes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(
            tempDir,
            "Shape.kt",
            """
            package com.example.ui.theme
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Shapes
            import androidx.compose.ui.unit.dp

            val CardShape = RoundedCornerShape(20.dp)
            val AppShapes = Shapes(
                large = CardShape
            )
            """
        )

        val tokens = themeParser.parse(file.ktFile, TEST_MATERIAL3)

        assertEquals(CornerRadius.all(20f), tokens.shapes["large"])
    }

    /**
     * Verifies that a shape the theme sets to an unreadable value is named, so its Material 3 default is not used.
     */
    @Test
    fun `names theme shapes that could not be read`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val file = psi.createAndParse(
            tempDir,
            "Shape.kt",
            "val AppShapes = Shapes(extraSmall = CutCornerShape(4.dp), small = RoundedCornerShape(12.dp))"
        )

        assertEquals(setOf("extraSmall"), themeParser.parse(file.ktFile, TEST_MATERIAL3).unreadableShapes)
    }

    /**
     * Checks that the theme parser extracts top-level dp dimension constants and aliases into dimensions tokens.
     */
    @Test
    fun `parses top-level dp dimension constants and aliases`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(
            tempDir,
            "Dimens.kt",
            """
            package com.example.ui.theme
            import androidx.compose.ui.unit.dp

            val SpacingSmall = 8.dp
            val SpacingMedium = 16.dp
            val SpacingDefault = SpacingMedium
            """
        )

        val tokens = themeParser.parse(file.ktFile, TEST_MATERIAL3)

        assertEquals(8f, tokens.dimensions["SpacingSmall"])
        assertEquals(16f, tokens.dimensions["SpacingMedium"])
        assertEquals(16f, tokens.dimensions["SpacingDefault"])
    }

    /**
     * Checks that top-level and object-scoped color constants populate the palette fallback map,
     * resolve via ThemeTokensMap without polluting light or dark Material schemes, and defer
     * to explicit color scheme entries when names overlap.
     */
    @Test
    fun `exposes palette constants as fallback without overriding Material color schemes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val colorFile = psi.createAndParse(
            tempDir,
            "Color.kt",
            """
            package com.example.ui.theme
            import androidx.compose.ui.graphics.Color

            object BikeColors {
                val CardBg = Color(0xFF353F54)
                val MutedWhite = Color.White.copy(alpha = 0.6f)
            }
            val StandaloneAccent = Color(0xFF37B6E9)
            val primary = Color(0xFF111111)
            """
        )
        val themeFile = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.ui.graphics.Color

            val DarkColors = darkColorScheme(
                primary = Color(0xFF3C9EEA)
            )
            """
        )

        val tokens = themeParser.parse(listOf(colorFile.ktFile, themeFile.ktFile), TEST_MATERIAL3)

        assertTrue(tokens.light.isEmpty())
        assertEquals("#FF3C9EEA", tokens.dark["primary"])
        assertEquals("#FF353F54", tokens.palette["CardBg"])
        assertEquals("#99FFFFFF", tokens.palette["MutedWhite"])
        assertEquals("#FF37B6E9", tokens.palette["StandaloneAccent"])

        val resolvedCard = tokens.resolveToken(ColorValue.TokenRef("CardBg"))
        assertEquals(IrValue.Known("#FF353F54"), resolvedCard.resolvedHex)
        assertEquals(IrValue.Unknown(), resolvedCard.resolvedDarkHex)

        val resolvedMuted = tokens.resolveToken(ColorValue.TokenRef("MutedWhite"))
        assertEquals(IrValue.Known("#99FFFFFF"), resolvedMuted.resolvedHex)

        val schemePrecedence = tokens.resolveToken(ColorValue.TokenRef("primary"))
        assertEquals(IrValue.Unknown(), schemePrecedence.resolvedHex)
        assertEquals(IrValue.Known("#FF3C9EEA"), schemePrecedence.resolvedDarkHex)
    }

    /**
     * Checks that `.copy(alpha = ...)` expressions on palette aliases and literals resolve inside color schemes.
     */
    @Test
    fun `resolves alpha copy variants in palette aliases and color schemes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(
            tempDir,
            "Theme.kt",
            """
            package com.example.ui.theme
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.ui.graphics.Color

            val BrandBase = Color(0xFF3C9EEA)
            val BrandMuted = BrandBase.copy(alpha = 0.5f)
            val DarkColors = darkColorScheme(
                secondary = BrandBase.copy(alpha = 0.2f),
                tertiary = Color.White.copy(alpha = 0.6f)
            )
            """
        )

        val tokens = themeParser.parse(file.ktFile, TEST_MATERIAL3)

        assertEquals("#803C9EEA", tokens.palette["BrandMuted"])
        assertEquals("#333C9EEA", tokens.dark["secondary"])
        assertEquals("#99FFFFFF", tokens.dark["tertiary"])
    }

    /**
     * Checks that dp constructor defaults on `data class` spacing holders and explicit
     * `*Spacing(...)` overrides populate `ThemeTokensMap.dimensions` while non-dp parameters are ignored.
     */
    @Test
    fun `parses data class spacing constructor dp defaults and overrides`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val spacingFile = psi.createAndParse(
            tempDir,
            "Spacing.kt",
            """
            package com.example.ui.theme
            import androidx.compose.ui.unit.Dp
            import androidx.compose.ui.unit.dp

            data class AppSpacing(
                val small: Dp = 8.dp,
                val medium: Dp = 16.dp,
                val large: Dp = 24.dp,
                val columns: Int = 2
            )

            val CustomSpacing = AppSpacing(large = 28.dp)
            """
        )

        val tokens = themeParser.parse(spacingFile.ktFile, TEST_MATERIAL3)

        assertEquals(8f, tokens.dimensions["small"])
        assertEquals(16f, tokens.dimensions["medium"])
        assertEquals(28f, tokens.dimensions["large"])
        assertEquals(null, tokens.dimensions["columns"])
    }
}
