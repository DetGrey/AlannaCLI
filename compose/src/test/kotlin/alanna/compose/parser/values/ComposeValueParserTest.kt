package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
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
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ComposeValueParser], verifying literal and token extraction for shapes,
 * dimensions, numbers and borders. Colour parsing is tested in [ComposeColorParserTest].
 */
@ExtendWith(PsiTestExtension::class)
class ComposeValueParserTest {

    /**
     * Checks that a readable corner survives when another corner cannot be extracted.
     */
    @Test
    fun `keeps known corners beside unknown corners`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("Box(shape = RoundedCornerShape(topStart = 12.dp, topEnd = getRadius()))")
        val radius = ComposeValueParser.extractCornerRadius(call.valueArguments.single().getArgumentExpression(), material3 = TEST_MATERIAL3)
        assertEquals(CornerRadius(topStartDp = IrValue.Known(12f),
            topEndDp = IrValue.Unknown("Dimension could not be read")), radius)
    }

    private fun cornerRadius(arguments: String, psi: PsiTestEnvironment): CornerRadius? {
        val call = psi.parseCall("Box(shape = RoundedCornerShape($arguments))")
        return ComposeValueParser.extractCornerRadius(call.valueArguments.single().getArgumentExpression(), material3 = TEST_MATERIAL3)
    }

    /** `CircleShape` is `RoundedCornerShape(50)` in Compose. A lower percentage depends on the size, and `50f` is pixels. */
    @ParameterizedTest(name = "RoundedCornerShape({0}) is circular: {1}")
    @CsvSource("50, true", "percent = 50, true", "100, true", "49, false", "percent = 20, false", "50f, false", "size = 50.dp, false")
    fun `reads a percentage of at least 50 as a circle`(arguments: String, expected: Boolean, psi: PsiTestEnvironment) {
        assertEquals(expected, cornerRadius(arguments, psi)?.isCircular)
    }

    /** A corner that cannot be given in dp is unknown and never 0dp, also when the argument name is not known. */
    @ParameterizedTest(name = "RoundedCornerShape({0})")
    @ValueSource(strings = ["20", "percent = 20", "percent = getPercent()", "12f", "radius = 12.dp", "topStart = 8.dp, radius = 12.dp"])
    fun `keeps every corner unknown without a dp value`(arguments: String, psi: PsiTestEnvironment) {
        val radius = assertNotNull(cornerRadius(arguments, psi))

        val corners = listOf(radius.topStartDp, radius.topEndDp, radius.bottomEndDp, radius.bottomStartDp)
        assertTrue(corners.all { it is IrValue.Unknown }, "Corners: $corners")
    }

    /** Only the named corner is unknown. The corners left out are 0dp in Compose too. */
    @ParameterizedTest(name = "{0} changes corner {1}")
    @CsvSource("topStartPercent, 0", "topEndPercent, 1", "bottomEndPercent, 2", "bottomStartPercent, 3")
    fun `keeps a corner given in percent unknown`(argument: String, unknownIndex: Int, psi: PsiTestEnvironment) {
        val radius = assertNotNull(cornerRadius("$argument = 50", psi))

        val corners = listOf(radius.topStartDp, radius.topEndDp, radius.bottomEndDp, radius.bottomStartDp)
        assertEquals(List(4) { it == unknownIndex }, corners.map { it is IrValue.Unknown })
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

    /**
     * Checks that `ComposeValueParser` extracts dp dimensions across literal and extension variants.
     */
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

    /**
     * Checks that `ComposeValueParser` extracts DimensionValue Literal across numeric and dp expressions.
     */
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

    /**
     * Checks that `ComposeValueParser` extracts DimensionValue TokenRef with suggestedDp across design token variants.
     */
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

    /**
     * Checks that `ComposeValueParser` extracts CornerRadius from dot-qualified RoundedCornerShape call.
     */
    @Test
    fun `extracts CornerRadius from dot-qualified RoundedCornerShape call`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, material3 = TEST_MATERIAL3)

        assertNotNull(radius)
        assertEquals(CornerRadius.all(20f), radius)
    }

    /**
     * Checks that `ComposeValueParser` extracts CircleShape as CornerRadius Circular without magic numbers.
     */
    @Test
    fun `extracts CircleShape as CornerRadius Circular without magic numbers`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Surface(shape = CircleShape) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, material3 = TEST_MATERIAL3)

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
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, customTokens, material3 = TEST_MATERIAL3)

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
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, material3 = TEST_MATERIAL3)

        assertEquals(CornerRadius.all(expectedDp), radius)
    }

    /**
     * Verifies that a theme shape that could not be read is not replaced by the Material 3 default, which the
     * other shapes still use.
     */
    @ParameterizedTest(name = "MaterialTheme.shapes.{0} -> {1}")
    @CsvSource("large, ", "medium, 12")
    fun `leaves out the default of an unreadable theme shape`(tokenName: String, expectedDp: Float?, psi: PsiTestEnvironment) {
        val shape = psi.parseExpression("MaterialTheme.shapes.$tokenName")
        val themeTokens = ThemeTokensMap(unreadableShapes = setOf("large"))

        val radius = ComposeValueParser.extractCornerRadius(shape, themeTokens, material3 = TEST_MATERIAL3)

        assertEquals(expectedDp?.let { CornerRadius.all(it) }, radius)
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
        val radius = ComposeValueParser.extractCornerRadius(shapeArg, material3 = TEST_MATERIAL3)

        assertEquals(CornerRadius.Circular, radius)
    }

    /**
     * Checks that `ComposeValueParser` extracts BorderStroke with explicit dp width and color literal.
     */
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

    /**
     * Checks that `ComposeValueParser` extracts BorderStroke and falls back to TokenRef for semantic theme tokens.
     */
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

    /**
     * Checks that `extractDp` preserves uncertainty for null and invalid expressions.
     */
    @Test
    fun `extractDp preserves uncertainty for null and invalid expressions`(
        psi: PsiTestEnvironment
    ) {
        assertEquals(IrValue.Unknown("Dimension could not be read"), ComposeValueParser.extractDp(null))

        val call = psi.parseCall("Spacer(width = \"invalid\")")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertEquals(IrValue.Unknown("Dimension could not be read"), ComposeValueParser.extractDp(arg))
    }

    /**
     * Checks that `extractCornerRadius` safely returns null for null or unsupported shape expressions.
     */
    @Test
    fun `extractCornerRadius safely returns null for null or unsupported shape expressions`(
        psi: PsiTestEnvironment
    ) {
        assertNull(ComposeValueParser.extractCornerRadius(null, material3 = TEST_MATERIAL3))

        val call = psi.parseCall("Surface(shape = CutCornerShape(8.dp)) {}")
        val arg = call.valueArguments.first().getArgumentExpression()
        assertNull(ComposeValueParser.extractCornerRadius(arg, material3 = TEST_MATERIAL3))
    }

    /**
     * Checks that `extractBorder` safely returns null for null or non-border expressions.
     */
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
}
