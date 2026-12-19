package alanna.core.ir

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
     * Checks that each polymorphic value object writes the expected `type` discriminator.
     */
    @ParameterizedTest(name = "[{index}] {1}")
    @MethodSource("polymorphicCases")
    fun `polymorphic value objects write their type discriminator`(
        serializer: KSerializer<Any>,
        value: Any,
        expectedType: String
    ) {
        val encoded = json.parseToJsonElement(json.encodeToString(serializer, value))

        assertEquals(expectedType, encoded.jsonObject["type"]?.jsonPrimitive?.content)
    }

    /**
     * Checks that each polymorphic value object decodes back to an equal value.
     */
    @ParameterizedTest(name = "[{index}] {1}")
    @MethodSource("polymorphicCases")
    fun `polymorphic value objects round-trip through JSON`(
        serializer: KSerializer<Any>,
        value: Any,
        @Suppress("UNUSED_PARAMETER") expectedType: String
    ) {
        val encoded = json.encodeToString(serializer, value)

        assertEquals(value, json.decodeFromString(serializer, encoded))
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

    /**
     * Checks that withAlpha replaces only the alpha byte, accepts 6-digit input and clamps alpha to `0f..1f`.
     */
    @ParameterizedTest
    @CsvSource(
        "#FF112233, 0.5, #80112233",
        "#112233, 1.0, #FF112233",
        "#FFabcdef, 0.0, #00abcdef",
        "#FF112233, 1.5, #FF112233",
        "#FF112233, -0.5, #00112233"
    )
    fun `withAlpha replaces the alpha byte and keeps the RGB part`(argbHex: String, alpha: Float, expected: String) {
        assertEquals(expected, withAlpha(argbHex, alpha))
    }

    companion object {
        /**
         * Supplies one value per subtype of the polymorphic value objects, with its serializer
         * and the expected `type` discriminator.
         */
        @JvmStatic
        fun polymorphicCases(): List<Arguments> = listOf(
            Arguments.of(Spacing.serializer(), Spacing.Uniform(12f), "uniform"),
            Arguments.of(Spacing.serializer(), Spacing.Variable(listOf(4f, 8f, 16f)), "variable"),
            Arguments.of(SizingRule.serializer(), SizingRule.FILL(fraction = IrValue.Known(2.5f)), "fill"),
            Arguments.of(SizingRule.serializer(), SizingRule.HUG, "hug"),
            Arguments.of(SizingRule.serializer(), SizingRule.FIXED(valueDp = 48f), "fixed"),
            Arguments.of(BackgroundStyle.serializer(), BackgroundStyle.Solid(ColorValue.Literal("#FFFFFF")), "solid"),
            Arguments.of(
                BackgroundStyle.serializer(),
                BackgroundStyle.Gradient(
                    colors = listOf(ColorValue.Literal("#000000"), ColorValue.Literal("#FFFFFF")),
                    orientation = GradientOrientation.HORIZONTAL
                ),
                "gradient"
            ),
            Arguments.of(ColorValue.serializer(), ColorValue.Literal("#FF0000"), "literal"),
            Arguments.of(ColorValue.serializer(), ColorValue.TokenRef("primary", IrValue.Known("#6750A4")), "token"),
            Arguments.of(ColorValue.serializer(), ColorValue.TokenRef("secondary"), "token")
        )
    }

    /**
     * `layoutDp` skips the unknown inset of a label centred in a button's minimum height, so the 8dp
     * base counts towards the layout. Any other unknown term keeps the edge unknown.
     */
    @ParameterizedTest(name = "centred in min height={0} -> {1}")
    @CsvSource("true, 8", "false, ")
    fun `PaddingValues layoutDp skips only the centred-in-min-height inset`(centred: Boolean, expectedDp: Float?) {
        val unknown = if (centred) PaddingValues.CENTERED_IN_MIN_HEIGHT else IrValue.Unknown("Padding value could not be read")
        val padding = PaddingValues.symmetric(verticalDp = 8f).withContribution(PaddingEdge.TOP, unknown)

        assertEquals(expectedDp, padding.layoutDp(PaddingEdge.TOP).knownValue())
    }
}
