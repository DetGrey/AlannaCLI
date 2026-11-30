package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ComposeValueParser], verifying literal and token extraction for colors,
 * shapes, dimensions, and borders.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeValueParserTest {

    /**
     * Checks that a readable corner survives when another corner cannot be extracted.
     */
    @Test
    fun `keeps known corners beside unknown corners`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("Box(shape = RoundedCornerShape(topStart = 12.dp, topEnd = getRadius()))")
        val radius = ComposeValueParser.extractCornerRadius(call.valueArguments.single().getArgumentExpression())
        assertEquals(CornerRadius(topStartDp = IrValue.Known(12f),
            topEndDp = IrValue.Unknown("Dimension could not be read")), radius)
    }

    /**
     * Checks that a known stroke color survives when the stroke width is unknown.
     */
    @Test
    fun `keeps a border color beside an unknown width`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("Card(border = BorderStroke(getWidth(), Color.Red)) {}")
        val border = ComposeValueParser.extractBorder(PsiExpressionUtils.findArgumentExpression(call, "border"))
        assertEquals(BorderStroke(IrValue.Unknown("Dimension could not be read"),
            IrValue.Known(ColorValue.Literal("#FFFF0000"))), border)
    }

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
        val color = ComposeValueParser.extractColor(colorArg)

        assertEquals(ColorValue.Literal(expectedHex), color)
    }

    @ParameterizedTest(name = "extracts dp from {0} -> {1}f")
    @CsvSource(
        "16.dp, 16.0",
        "8.5.dp, 8.5",
        "0.dp, 0.0",
        "24f, 24.0",
        "32, 32.0"
    )
    fun `extracts dp dimensions across literal and extension variants`(
        dimensionCode: String,
        expectedDp: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Spacer(width = $dimensionCode)")
        val arg = call.valueArguments.first().getArgumentExpression()
        val extracted = ComposeValueParser.extractDp(arg)

        assertEquals(IrValue.Known(expectedDp), extracted)
    }

    @ParameterizedTest(name = "extracts DimensionValue Literal from {0} -> {1}f")
    @CsvSource(
        "16.dp, 16.0",
        "8.5.dp, 8.5",
        "24f, 24.0",
        "32, 32.0"
    )
    fun `extracts DimensionValue Literal across numeric and dp expressions`(
        dimensionCode: String,
        expectedDp: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Spacer(width = $dimensionCode)")
        val arg = call.valueArguments.first().getArgumentExpression()
        val dimension = ComposeValueParser.extractDimension(arg)

        val literal = assertIs<DimensionValue.Literal>(dimension)
        assertEquals(expectedDp, literal.dp)
        assertEquals(IrValue.Known(expectedDp), literal.valueDp)
    }

    @ParameterizedTest(name = "extracts TokenRef from {0} -> name={1}, suggestedDp={2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "LifeTogetherTokens.spacing.small   | small              | 8.0",
            "Spacing.medium                     | medium             | 16.0",
            "LocalSpacing.current.large         | large              | 24.0",
            "AppDimens.xLarge                   | xLarge             | 32.0",
            "TouchTarget.touchTargetMinimum     | touchTargetMinimum | 48.0"
        ]
    )
    fun `extracts DimensionValue TokenRef with suggestedDp across design token variants`(
        tokenExpr: String,
        expectedName: String,
        expectedSuggestedDp: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Spacer(width = $tokenExpr)")
        val arg = call.valueArguments.first().getArgumentExpression()
        val dimension = ComposeValueParser.extractDimension(arg)

        val token = assertIs<DimensionValue.TokenRef>(dimension)
        assertEquals(expectedName, token.name)
        assertEquals(IrValue.Unknown(), token.resolvedDp)
        assertEquals(IrValue.Unknown(), token.valueDp)
        assertEquals(expectedSuggestedDp, token.suggestedDp)
        assertTrue(token.isSuggested)
    }

    @Test
    fun `extracts CornerRadius from dot-qualified RoundedCornerShape call`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertNotNull(radius)
        assertEquals(CornerRadius.all(20f), radius)
    }

    @Test
    fun `extracts CircleShape as CornerRadius Circular without magic numbers`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Surface(shape = CircleShape) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertNotNull(radius)
        assertEquals(CornerRadius.Circular, radius)
        assertTrue(radius.isCircular)
    }

    /**
     * Checks that MaterialTheme shape tokens resolve to custom theme values when present.
     */
    @Test
    fun `extracts CornerRadius from MaterialTheme shapes token with custom theme`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Box(shape = MaterialTheme.shapes.large)"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val customTokens = ThemeTokensMap(
            shapes = mapOf("large" to CornerRadius.all(20f))
        )
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, customTokens)

        assertEquals(CornerRadius.all(20f), radius)
    }

    /**
     * Checks that MaterialTheme shape tokens fall back to standard Material 3 ShapeDefaults.
     */
    @ParameterizedTest(name = "MaterialTheme.shapes.{0} -> {1}dp")
    @CsvSource(
        "extraSmall, 4.0",
        "small, 8.0",
        "medium, 12.0",
        "large, 16.0",
        "extraLarge, 28.0"
    )
    fun `resolves standard Material 3 shape tokens as fallback`(
        tokenName: String,
        expectedDp: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Box(shape = MaterialTheme.shapes.$tokenName)"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertEquals(CornerRadius.all(expectedDp), radius)
    }

    /**
     * Checks that the full shape token resolves to Circular.
     */
    @Test
    fun `resolves standard Material 3 full shape token as Circular`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Box(shape = MaterialTheme.shapes.full)"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertEquals(CornerRadius.Circular, radius)
    }

    @Test
    fun `extracts BorderStroke with explicit dp width and color literal`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Card(border = BorderStroke(2.dp, Color.Red)) {}"
        )
        val borderArg = call.valueArguments.first().getArgumentExpression()
        val border = ComposeValueParser.extractBorder(borderArg)

        assertNotNull(border)
        assertEquals(2f, border.widthDp.knownValue())
        assertEquals(ColorValue.Literal("#FFFF0000"), border.color.knownValue())
    }

    @Test
    fun `extracts BorderStroke and falls back to TokenRef for semantic theme tokens`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Card(border = BorderStroke(2.dp, MaterialTheme.colorScheme.outline)) {}"
        )
        val borderArg = call.valueArguments.first().getArgumentExpression()
        val border = ComposeValueParser.extractBorder(borderArg)

        assertNotNull(border)
        assertEquals(2f, border.widthDp.knownValue())
        val token = assertIs<ColorValue.TokenRef>(border.color.knownValue())
        assertEquals("outline", token.name)
    }

    @Test
    fun `extractDp preserves uncertainty for null and invalid expressions`(
        psi: PsiTestEnvironment
    ) {
        assertEquals(IrValue.Unknown("Dimension could not be read"), ComposeValueParser.extractDp(null))

        val call = psi.parseCall("Spacer(width = \"invalid\")")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertEquals(IrValue.Unknown("Dimension could not be read"), ComposeValueParser.extractDp(arg))
    }

    @Test
    fun `extractColor safely returns null for null or invalid expressions`(
        psi: PsiTestEnvironment
    ) {
        assertNull(ComposeValueParser.extractColor(null))

        val call = psi.parseCall("Surface(color = 42) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeValueParser.extractColor(arg))
    }

    @Test
    fun `extractColor returns TokenRef for semantic theme references`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = MaterialTheme.colorScheme.primary) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeValueParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals("primary", token.name)
    }

    @Test
    fun `extractColor resolves token name from copy expression on theme token`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Surface(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeValueParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals("primary", token.name)
    }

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
        val color = ComposeValueParser.extractColor(arg)

        val token = assertIs<ColorValue.TokenRef>(color)
        assertEquals(expectedTokenName, token.name)
    }

    @Test
    fun `extractCornerRadius safely returns null for null or unsupported shape expressions`(
        psi: PsiTestEnvironment
    ) {
        assertNull(ComposeValueParser.extractCornerRadius(null))

        val call = psi.parseCall("Surface(shape = CutCornerShape(8.dp)) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeValueParser.extractCornerRadius(arg))
    }

    @Test
    fun `extractBorder safely returns null for null or non-border expressions`(
        psi: PsiTestEnvironment
    ) {
        assertNull(ComposeValueParser.extractBorder(null))

        val call = psi.parseCall("Card(border = 16.dp) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeValueParser.extractBorder(arg))
    }

    /**
     * Checks that extractFloat accurately evaluates numeric constants, parenthesized expressions,
     * and binary arithmetic expressions (such as fraction-based aspect ratios).
     */
    @ParameterizedTest(name = "evaluates {0} -> {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "1.5f | 1.5",
            "2f / 3f | 0.6666667",
            "16f / 9f | 1.7777778",
            "(4f / 3f) | 1.3333334",
            "10f * 2f | 20.0",
            "1f + 0.5f | 1.5",
            "2.5f - 1f | 1.5",
            "-2.5f | -2.5"
        ]
    )
    fun `evaluates floating point expressions and fractions`(
        expression: String,
        expected: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("RatioConsumer($expression)")
        val arg = call.valueArguments.first().getArgumentExpression()
        val result = ComposeValueParser.extractFloat(arg)
        assertNotNull(result)
        assertEquals(expected, result, 0.0001f)
    }

    /**
     * Checks that extractFloat safely returns null for invalid expressions such as division by zero.
     */
    @Test
    fun `returns null for division by zero`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("RatioConsumer(1f / 0f)")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeValueParser.extractFloat(arg))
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
            ComposeValueParser.resolveColorExpression(directAlias, tokens, locals)
        )
        assertEquals(IrValue.Known("#FF31111D"), resolvedAlias.resolvedHex)
        assertEquals(IrValue.Known("#FFFFD8E4"), resolvedAlias.resolvedDarkHex)

        val resolvedCopy = assertIs<ColorValue.TokenRef>(
            ComposeValueParser.resolveColorExpression(copiedAlias, tokens, locals)
        )
        assertEquals(IrValue.Known("#8031111D"), resolvedCopy.resolvedHex)
        assertEquals(IrValue.Known("#80FFD8E4"), resolvedCopy.resolvedDarkHex)

        val unresolvedCustom = assertIs<ColorValue.TokenRef>(
            ComposeValueParser.resolveColorExpression(customObj, tokens, locals)
        )
        assertEquals(IrValue.Unknown(), unresolvedCustom.resolvedHex)
    }
}
