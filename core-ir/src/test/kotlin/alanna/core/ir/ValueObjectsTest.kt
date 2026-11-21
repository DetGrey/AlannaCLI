package alanna.core.ir

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ValueObjectsTest {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /**
     * Checks that the default constructor initializes all directional insets to zero.
     */
    @Test
    fun `PaddingValues default constructor initializes all insets to zero`() {
        val defaultPadding = PaddingValues()
        assertEquals(0f, defaultPadding.topDp)
        assertEquals(0f, defaultPadding.startDp)
        assertEquals(0f, defaultPadding.bottomDp)
        assertEquals(0f, defaultPadding.endDp)
    }

    /**
     * Checks that the all companion helper applies uniform insets to all edges.
     */
    @Test
    fun `PaddingValues all helper applies uniform insets to all edges`() {
        val allPadding = PaddingValues.all(16f)
        assertEquals(16f, allPadding.topDp)
        assertEquals(16f, allPadding.startDp)
        assertEquals(16f, allPadding.bottomDp)
        assertEquals(16f, allPadding.endDp)
    }

    /**
     * Checks that the symmetric companion helper applies horizontal and vertical insets.
     */
    @Test
    fun `PaddingValues symmetric helper applies horizontal and vertical insets`() {
        val symmetricPadding = PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 12f)
        assertEquals(12f, symmetricPadding.topDp)
        assertEquals(8f, symmetricPadding.startDp)
        assertEquals(12f, symmetricPadding.bottomDp)
        assertEquals(8f, symmetricPadding.endDp)
    }

    /**
     * Checks that PaddingValues serializes to JSON and round-trips correctly.
     */
    @Test
    fun `PaddingValues serializes to JSON and round-trips correctly`() {
        val symmetricPadding = PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 12f)
        val serialized = json.encodeToString(symmetricPadding)
        val deserialized = json.decodeFromString<PaddingValues>(serialized)
        assertEquals(symmetricPadding, deserialized)
    }

    /**
     * Checks that Spacing Uniform exposes a constant gap across all index positions.
     */
    @Test
    fun `Spacing Uniform exposes constant gap across all indices`() {
        val uniform: Spacing = Spacing.Uniform(12f)
        assertEquals(IrValue.Known(12f), uniform.gapDp(0))
        assertEquals(IrValue.Known(12f), uniform.gapDp(5))
    }

    /**
     * Checks that Spacing Variable resolves specific gaps per index and falls back to Unknown when empty.
     */
    @Test
    fun `Spacing Variable resolves specific gap per index and falls back to Unknown when empty`() {
        val variable: Spacing = Spacing.Variable(listOf(4f, 8f, 16f))
        assertEquals(IrValue.Known(4f), variable.gapDp(0))
        assertEquals(IrValue.Known(8f), variable.gapDp(1))
        assertEquals(IrValue.Known(16f), variable.gapDp(2))
        assertEquals(IrValue.Unknown(), variable.gapDp(3))

        val emptyVariable: Spacing = Spacing.Variable(emptyList())
        assertEquals(IrValue.Unknown(), emptyVariable.gapDp(0))
    }

    /**
     * Checks that Spacing serializes polymorphically to JSON with uniform and variable discriminators.
     */
    @Test
    fun `Spacing serializes polymorphically to JSON with type discriminator`() {
        val uniform: Spacing = Spacing.Uniform(12f)
        val uniformJson = json.encodeToString(uniform)
        assertTrue(uniformJson.contains("\"type\": \"uniform\""))
        assertEquals(uniform, json.decodeFromString<Spacing>(uniformJson))

        val variable: Spacing = Spacing.Variable(listOf(4f, 8f, 16f))
        val variableJson = json.encodeToString(variable)
        assertTrue(variableJson.contains("\"type\": \"variable\""))
        val deserializedVariable = json.decodeFromString<Spacing>(variableJson)
        assertEquals(variable, deserializedVariable)
        assertIs<Spacing.Variable>(deserializedVariable)
        assertEquals(listOf(4f, 8f, 16f), deserializedVariable.valuesDp)
    }

    /**
     * Checks that `SizingRule` supports fill, hug, and fixed dimensions polymorphically.
     */
    @Test
    fun `SizingRule supports fill, hug, and fixed dimensions polymorphically`() {
        val fill: SizingRule = SizingRule.FILL(fraction = IrValue.Known(2.5f))
        val hug: SizingRule = SizingRule.HUG
        val fixed: SizingRule = SizingRule.FIXED(valueDp = 48f)

        val fillJson = json.encodeToString(fill)
        assertTrue(fillJson.contains("\"type\": \"fill\""))
        assertEquals(fill, json.decodeFromString<SizingRule>(fillJson))

        val hugJson = json.encodeToString(hug)
        assertTrue(hugJson.contains("\"type\": \"hug\""))
        assertEquals(hug, json.decodeFromString<SizingRule>(hugJson))

        val fixedJson = json.encodeToString(fixed)
        assertTrue(fixedJson.contains("\"type\": \"fixed\""))
        assertEquals(fixed, json.decodeFromString<SizingRule>(fixedJson))
    }

    /**
     * Checks that `BackgroundStyle` supports solid color and linear gradient.
     */
    @Test
    fun `BackgroundStyle supports solid color and linear gradient`() {
        val solid: BackgroundStyle = BackgroundStyle.Solid(ColorValue.Literal("#FFFFFF"))
        val gradient: BackgroundStyle = BackgroundStyle.Gradient(
            colors = listOf(
                ColorValue.Literal("#000000"),
                ColorValue.Literal("#FFFFFF")
            ),
            orientation = GradientOrientation.DIAGONAL
        )

        val solidJson = json.encodeToString(solid)
        assertTrue(solidJson.contains("\"type\": \"solid\""))
        assertEquals(solid, json.decodeFromString<BackgroundStyle>(solidJson))

        val gradientJson = json.encodeToString(gradient)
        assertTrue(gradientJson.contains("\"type\": \"gradient\""))
        assertTrue(gradientJson.contains("\"orientation\": \"DIAGONAL\""))
        val deserializedGradient = json.decodeFromString<BackgroundStyle>(gradientJson)
        assertEquals(gradient, deserializedGradient)
        assertIs<BackgroundStyle.Gradient>(deserializedGradient)
        assertEquals(2, deserializedGradient.colors.size)
    }

    /**
     * Checks that a solid background with no alpha override decodes with that override absent.
     */
    @Test
    fun `legacy solid background decodes without an alpha override`() {
        val encoded = """{"type":"solid","color":{"type":"literal","hex":"#80FF0000"}}"""

        assertEquals(
            BackgroundStyle.Solid(ColorValue.Literal("#80FF0000")),
            json.decodeFromString<BackgroundStyle>(encoded)
        )
    }

    /**
     * Checks that ColorValue Literal and TokenRef correctly resolve their hex values.
     */
    @Test
    fun `ColorValue Literal and TokenRef correctly resolve hex values`() {
        val literal: ColorValue = ColorValue.Literal("#FF0000")
        val tokenResolved: ColorValue = ColorValue.TokenRef("primary", IrValue.Known("#6750A4"))
        val tokenUnresolved: ColorValue = ColorValue.TokenRef("secondary")

        assertEquals(IrValue.Known("#FF0000"), literal.hexValue)
        assertEquals(IrValue.Known("#6750A4"), tokenResolved.hexValue)
        assertEquals(IrValue.Unknown(), tokenUnresolved.hexValue)
    }

    /**
     * Checks that ColorValue serializes polymorphically to JSON preserving literal values and token references.
     */
    @Test
    fun `ColorValue serializes polymorphically to JSON preserving token references`() {
        val literal: ColorValue = ColorValue.Literal("#FF0000")
        val tokenResolved: ColorValue = ColorValue.TokenRef("primary", IrValue.Known("#6750A4"))
        val tokenUnresolved: ColorValue = ColorValue.TokenRef("secondary")

        // Round-trip literal
        val literalJson = json.encodeToString(literal)
        assertTrue(literalJson.contains("\"type\": \"literal\""))
        assertEquals(literal, json.decodeFromString<ColorValue>(literalJson))

        // Round-trip resolved token
        val tokenResolvedJson = json.encodeToString(tokenResolved)
        assertTrue(tokenResolvedJson.contains("\"type\": \"token\""))
        assertEquals(tokenResolved, json.decodeFromString<ColorValue>(tokenResolvedJson))

        // Round-trip unresolved token (resolvedHex is null)
        val tokenUnresolvedJson = json.encodeToString(tokenUnresolved)
        assertTrue(tokenUnresolvedJson.contains("\"type\": \"token\""))
        val deserializedUnresolved = json.decodeFromString<ColorValue>(tokenUnresolvedJson)
        assertEquals(tokenUnresolved, deserializedUnresolved)
        assertEquals(IrValue.Unknown(), deserializedUnresolved.hexValue)
    }

    /**
     * Checks that CornerRadius default constructor and uniform all helper initialize corner insets.
     */
    @Test
    fun `CornerRadius defaults and all helper initialize corner insets`() {
        val defaultRadius = CornerRadius()
        assertEquals(0f, defaultRadius.topStartDp.knownValue())
        assertEquals(0f, defaultRadius.topEndDp.knownValue())
        assertEquals(0f, defaultRadius.bottomEndDp.knownValue())
        assertEquals(0f, defaultRadius.bottomStartDp.knownValue())

        val uniform = CornerRadius.all(12f)
        assertEquals(12f, uniform.topStartDp.knownValue())
        assertEquals(12f, uniform.topEndDp.knownValue())
        assertEquals(12f, uniform.bottomEndDp.knownValue())
        assertEquals(12f, uniform.bottomStartDp.knownValue())
    }

    /**
     * Checks that CornerRadius serializes per-corner dimensions to JSON and round-trips correctly.
     */
    @Test
    fun `CornerRadius serializes per-corner dimensions to JSON and round-trips correctly`() {
        val asymmetric = CornerRadius(
            topStartDp = IrValue.Known(16f),
            topEndDp = IrValue.Known(16f),
            bottomEndDp = IrValue.Known(0f),
            bottomStartDp = IrValue.Known(0f)
        )
        val serialized = json.encodeToString(asymmetric)
        assertEquals(asymmetric, json.decodeFromString<CornerRadius>(serialized))
    }

    /**
     * Checks that a circular corner radius is marked circular and stays distinct from a zero radius.
     */
    @Test
    fun `CornerRadius Circular helper and isZero check behave correctly`() {
        val circular = CornerRadius.Circular
        assertTrue(circular.isCircular)
        assertFalse(circular.isZero)

        val zeroRadius = CornerRadius()
        assertTrue(zeroRadius.isZero)
        assertFalse(zeroRadius.isCircular)

        val nonZeroRadius = CornerRadius.all(8f)
        assertFalse(nonZeroRadius.isZero)
        assertFalse(nonZeroRadius.isCircular)

        val serialized = json.encodeToString(circular)
        val deserialized = json.decodeFromString<CornerRadius>(serialized)
        assertEquals(circular, deserialized)
        assertTrue(deserialized.isCircular)
    }

    /**
     * Checks how the padding helpers classify zero, uniform, and symmetric insets.
     */
    @Test
    fun `PaddingValues properties isZero isUniform and isSymmetric evaluate correctly`() {
        val zero = PaddingValues()
        assertTrue(zero.isZero)
        assertTrue(zero.isUniform)
        assertTrue(zero.isSymmetric)

        val uniform = PaddingValues.all(16f)
        assertFalse(uniform.isZero)
        assertTrue(uniform.isUniform)
        assertTrue(uniform.isSymmetric)

        val symmetric = PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 12f)
        assertFalse(symmetric.isZero)
        assertFalse(symmetric.isUniform)
        assertTrue(symmetric.isSymmetric)

        val asymmetric = PaddingValues(topDp = 1f, startDp = 2f, bottomDp = 3f, endDp = 4f)
        assertFalse(asymmetric.isZero)
        assertFalse(asymmetric.isUniform)
        assertFalse(asymmetric.isSymmetric)
    }

    /**
     * Checks how the radius helper detects matching corners.
     */
    @Test
    fun `CornerRadius isUniform evaluates correctly`() {
        val uniform = CornerRadius.all(8f)
        assertTrue(uniform.isUniform)

        val asymmetric = CornerRadius(topStartDp = IrValue.Known(8f), topEndDp = IrValue.Known(4f))
        assertFalse(asymmetric.isUniform)

        val circular = CornerRadius.Circular
        assertFalse(circular.isUniform)
    }

    /**
     * Checks that `SourceLocation` stores coordinates and serializes correctly.
     */
    @Test
    fun `SourceLocation stores coordinates and serializes correctly`() {
        val location = SourceLocation(file = "app/src/Screen.kt", line = 42, column = 16)
        assertEquals("app/src/Screen.kt", location.file)
        assertEquals(42, location.line)
        assertEquals(16, location.column)
        val serialized = json.encodeToString(location)
        assertEquals(location, json.decodeFromString<SourceLocation>(serialized))
    }
}
