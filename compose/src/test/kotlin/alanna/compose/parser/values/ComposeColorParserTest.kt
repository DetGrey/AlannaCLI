package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Unit tests for [ComposeColorParser], covering colour literals, theme tokens and `.copy(alpha = ...)` overrides.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeColorParserTest {

    /**
     * Checks that `ComposeValueParser` extracts Color from various literal representations.
     */
    @ParameterizedTest(name = "extracts {0} -> {1}")
    @CsvSource(
        "Color.White, #FFFFFFFF",
        "androidx.compose.ui.graphics.Color.White, #FFFFFFFF",
        "Color.Black, #FF000000",
        "Color.Red, #FFFF0000",
        "Color.Blue, #FF0000FF",
        "Color.Transparent, #00000000",
        "'Color(0xFF1E88E5)', #FF1E88E5",
        "'Color(255, 0, 0)', #FFFF0000",
        "'Color(0, 255, 0, 128)', #8000FF00",
        "'Color(0.0f, 1.0f, 0.0f)', #FF00FF00",
        "'Color(1.0f, 0.0f, 0.0f, 0.5f)', #80FF0000",
        "'Color(alpha = 128, blue = 0, red = 255, green = 0)', #80FF0000",
        "'Color(0x80_FF_00_00L)', #80FF0000",
        "'Color(0x112233)', #00112233"
    )
    fun `extracts Color from various literal representations`(
        colorExpression: String,
        expectedHex: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = $colorExpression) {}")
        val colorArg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeColorParser.extractColor(colorArg)

        assertEquals(ColorValue.Literal(expectedHex), color)
    }

    /**
     * Checks that `extractColor` safely returns null for null or invalid expressions.
     */
    @Test
    fun `extractColor safely returns null for null or invalid expressions`(
        psi: PsiTestEnvironment
    ) {
        assertNull(ComposeColorParser.extractColor(null))

        val call = psi.parseCall("Surface(color = 42) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeColorParser.extractColor(arg))
    }

    /**
     * Checks that `extractColor` returns TokenRef for semantic theme references.
     */
    @Test
    fun `extractColor returns TokenRef for semantic theme references`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = MaterialTheme.colorScheme.primary) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeColorParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals("primary", token.name)
    }

    /**
     * Checks that `extractColor` resolves token name from copy expression on theme token.
     */
    @Test
    fun `extractColor resolves token name from copy expression on theme token`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeColorParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals("primary", token.name)
    }

    /**
     * Checks that `extractColor` universally resolves custom design tokens and identifier references.
     */
    @ParameterizedTest(name = "extracts token {0} -> name {1}")
    @CsvSource(
        "AppDesign.brandAccent, brandAccent",
        "CustomColor.White, White",
        "CustomDS.primary, primary",
        "LocalColors.current.surface, surface",
        "Purple40, Purple40"
    )
    fun `extractColor universally resolves custom design tokens and identifier references`(
        colorExpression: String,
        expectedTokenName: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = $colorExpression) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeColorParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals(expectedTokenName, token.name)
    }

    /**
     * Checks that resolveColorExpression resolves local MaterialTheme colorScheme aliases and
     * `.copy(alpha = ...)` variants while leaving custom `Palette.primary` tokens unguessed.
     */
    @Test
    fun `resolveColorExpression resolves colorScheme aliases and copy alpha while isolating custom objects`(
        psi: PsiTestEnvironment
    ) {
        val tokens = ThemeTokensMap(
            light = mapOf("primary" to "#FF7E1E80", "onPrimaryContainer" to "#FF31111D"),
            dark = mapOf("primary" to "#FFEBB2FF", "onPrimaryContainer" to "#FFFFD8E4")
        )
        val aliasExpr = psi.parseCall("Holder(MaterialTheme.colorScheme)").valueArguments.single().getArgumentExpression()!!
        val locals = mapOf("colors" to aliasExpr)

        val directAlias = psi.parseCall("Text(color = colors.onPrimaryContainer)").valueArguments.single().getArgumentExpression()
        val copiedAlias = psi.parseCall("Text(color = colors.onPrimaryContainer.copy(alpha = 0.5f))").valueArguments.single().getArgumentExpression()
        val customObj = psi.parseCall("Text(color = Palette.primary)").valueArguments.single().getArgumentExpression()

        val resolvedAlias = assertIs<ColorValue.TokenRef>(
            ComposeColorParser.resolveColorExpression(directAlias, tokens, locals)
        )
        assertEquals(IrValue.Known("#FF31111D"), resolvedAlias.resolvedHex)
        assertEquals(IrValue.Known("#FFFFD8E4"), resolvedAlias.resolvedDarkHex)

        val resolvedCopy = assertIs<ColorValue.TokenRef>(
            ComposeColorParser.resolveColorExpression(copiedAlias, tokens, locals)
        )
        assertEquals(IrValue.Known("#8031111D"), resolvedCopy.resolvedHex)
        assertEquals(IrValue.Known("#80FFD8E4"), resolvedCopy.resolvedDarkHex)

        val unresolvedCustom = assertIs<ColorValue.TokenRef>(
            ComposeColorParser.resolveColorExpression(customObj, tokens, locals)
        )
        assertEquals(IrValue.Unknown(), unresolvedCustom.resolvedHex)
    }
}
