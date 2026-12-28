package alanna.diff.rules

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.GradientOrientation
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.formatDp
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [StyleTokenRule] (Rule 4), covering literal and tokenized colors (light/dark
 * resolution and alpha overrides), typography (`fontSizeSp`, `fontWeight`, `hardcodedFontSizeDp`),
 * icon tinting, uniform/per-corner/circular [CornerRadius] rules, and [BorderStroke] checks
 * (FR-09, FR-13, FR-15, NFR-07).
 */
class StyleTokenRuleTest {

    private val rule = StyleTokenRule()
    private val defaultContext = ValidationContext()

    /**
     * Builds a vertical Figma container with the given style and constraints.
     */
    private fun figmaContainer(
        style: StyleProperties = StyleProperties(),
        constraints: SizingConstraints = SizingConstraints(),
        id: String = "4:1",
        name: String = "SurfaceBox"
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        constraints = constraints,
        style = style,
        id = id,
        name = name
    )

    private fun composeContainer(
        style: StyleProperties = StyleProperties(),
        constraints: SizingConstraints = SizingConstraints(),
        line: Int = 20
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        constraints = constraints,
        style = style,
        sourceLocation = SourceLocation("Card.kt", line, 9)
    )

    /**
     * Builds a Figma text node with the given style values.
     */
    private fun figmaText(
        fontSizeSp: IrValue<Float> = IrValue.Known(16f),
        fontWeight: IrValue<Int> = IrValue.Known(400),
        color: IrValue<ColorValue> = IrValue.Absent,
        id: String = "4:2",
        name: String = "Headline"
    ): TextNode = TextNode(
        text = "Headline",
        fontSizeSp = fontSizeSp,
        fontWeight = fontWeight,
        color = color,
        id = id,
        name = name
    )

    /**
     * Builds a Compose text node with the given style values and a source location.
     */
    private fun composeText(
        fontSizeSp: IrValue<Float> = IrValue.Known(16f),
        fontWeight: IrValue<Int> = IrValue.Known(400),
        color: IrValue<ColorValue> = IrValue.Absent,
        hardcodedFontSizeDp: Float? = null,
        line: Int = 28
    ): TextNode = TextNode(
        text = "Headline",
        fontSizeSp = fontSizeSp,
        fontWeight = fontWeight,
        color = color,
        hardcodedFontSizeDp = hardcodedFontSizeDp,
        sourceLocation = SourceLocation("Card.kt", line, 13)
    )

    /**
     * Verifies that equivalent literal hex colors pass across case and 6-digit vs 8-digit formats.
     */
    @ParameterizedTest(name = "accepts equivalent literal hex colors: figma={0}, compose={1}")
    @CsvSource(
        "#FF6750A4, #FF6750A4",
        "#ff6750a4, #FF6750A4",
        "#6750a4, #FF6750A4",
        "#FF6750A4, #6750A4"
    )
    fun `accepts matching literal background colors after hex normalization`(
        figmaHex: String,
        composeHex: String
    ) {
        val figma = figmaContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(figmaHex)))))
        val compose = composeContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(composeHex)))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that mismatched literal background colors emit BACKGROUND_COLOR_MISMATCH with normalized hexes.
     */
    @Test
    fun `emits BACKGROUND_COLOR_MISMATCH for differing literal background colors`() {
        val figma = figmaContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#112233")))))
        val compose = composeContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#aabbcc")))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(StyleTokenRule.BACKGROUND_COLOR_MISMATCH, diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
        assertEquals("#FF112233", diagnostic.expected)
        assertEquals("#FFAABBCC", diagnostic.actual)
        assertEquals(compose.sourceLocation, diagnostic.sourceLocation)
        assertEquals("4:1", diagnostic.figmaNodeId)
        assertEquals("SurfaceBox", diagnostic.figmaNodeName)
    }

    /**
     * Verifies that a ColorValue.TokenRef passes when Figma matches either resolvedHex or resolvedDarkHex.
     */
    @ParameterizedTest(name = "accepts TokenRef matching resolved hex {0}")
    @CsvSource(
        "#FF6750A4",
        "#FFD0BCFF"
    )
    fun `accepts background TokenRef matching either light or dark resolved hex`(figmaHex: String) {
        val token = ColorValue.TokenRef(
            name = "MaterialTheme.colorScheme.primary",
            resolvedHex = IrValue.Known("#FF6750A4"),
            resolvedDarkHex = IrValue.Known("#FFD0BCFF")
        )
        val figma = figmaContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(figmaHex)))))
        val compose = composeContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(token))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that a mismatched background TokenRef includes both token name and resolved hexes in actual.
     */
    @Test
    fun `emits BACKGROUND_COLOR_MISMATCH with token name and resolved hex when TokenRef disagrees`() {
        val token = ColorValue.TokenRef(
            name = "primary",
            resolvedHex = IrValue.Known("#ff6750a4")
        )
        val figma = figmaContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF000000")))))
        val compose = composeContainer(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(token))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(StyleTokenRule.BACKGROUND_COLOR_MISMATCH, diagnostic.ruleId)
        assertEquals("#FF000000", diagnostic.expected)
        assertEquals("primary (#FF6750A4)", diagnostic.actual)
    }

    /**
     * Verifies that alphaOverride adjusts the effective alpha byte before comparison.
     */
    @Test
    fun `evaluates background alphaOverride against Figma hex alpha channel`() {
        val matchingFigma = figmaContainer(
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#80FF0000"))))
        )
        val mismatchingFigma = figmaContainer(
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000"))))
        )
        val composeWithAlpha = composeContainer(
            style = StyleProperties(
                background = IrValue.Known(
                    BackgroundStyle.Solid(
                        color = ColorValue.Literal("#FFFF0000"),
                        alphaOverride = IrValue.Known(0.502f)
                    )
                )
            )
        )

        assertTrue(rule.evaluate(matchingFigma, composeWithAlpha, defaultContext).isEmpty())

        val mismatch = rule.evaluate(mismatchingFigma, composeWithAlpha, defaultContext).single()
        assertEquals(StyleTokenRule.BACKGROUND_COLOR_MISMATCH, mismatch.ruleId)
        assertEquals("#FFFF0000", mismatch.expected)
        assertEquals("#80FF0000", mismatch.actual)
    }

    /**
     * Verifies that unresolved color tokens, Unknown alphaOverride and Unknown/Absent backgrounds are
     * skipped cleanly without false positives (NFR-07).
     */
    @Test
    fun `skips unresolved tokens and unknown alphaOverride silently`() {
        val unresolvedTokenBg = BackgroundStyle.Solid(ColorValue.TokenRef(name = "AppColors.dynamic"))
        val unknownAlphaBg = BackgroundStyle.Solid(ColorValue.Literal("#FF000000"), alphaOverride = IrValue.Unknown("Dynamic alpha"))
        val knownBlack = BackgroundStyle.Solid(ColorValue.Literal("#FF000000"))

        assertTrue(rule.evaluate(figmaContainer(style = StyleProperties(background = IrValue.Known(knownBlack))), composeContainer(style = StyleProperties(background = IrValue.Known(unresolvedTokenBg))), defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaContainer(style = StyleProperties(background = IrValue.Known(knownBlack))), composeContainer(style = StyleProperties(background = IrValue.Known(unknownAlphaBg))), defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaContainer(style = StyleProperties(background = IrValue.Unknown("Unreadable"))), composeContainer(style = StyleProperties(background = IrValue.Known(knownBlack))), defaultContext).isEmpty())
    }

    /**
     * Verifies that two linear gradients are compared by direction, colours and stop positions, and
     * that a Compose gradient without stops spreads its colours evenly.
     */
    @ParameterizedTest(name = "{0} -> mismatch={1}")
    @CsvSource("same, false", "other colour, true", "other direction, true", "other stop, true")
    fun `compares linear gradients by direction colours and stops`(case: String, mismatch: Boolean) {
        val colors = listOf(ColorValue.Literal("#FF000000"), ColorValue.Literal("#FFFFFFFF"))
        val design = BackgroundStyle.Gradient(colors, GradientOrientation.VERTICAL, listOf(0f, 1f))
        val code = when (case) {
            "same" -> BackgroundStyle.Gradient(colors, GradientOrientation.VERTICAL)
            "other colour" -> BackgroundStyle.Gradient(listOf(colors[0], ColorValue.Literal("#FFFF0000")), GradientOrientation.VERTICAL)
            "other direction" -> BackgroundStyle.Gradient(colors, GradientOrientation.HORIZONTAL)
            else -> BackgroundStyle.Gradient(colors, GradientOrientation.VERTICAL, listOf(0f, 0.5f))
        }

        val diagnostics = rule.evaluate(
            figmaContainer(style = StyleProperties(background = IrValue.Known(design))),
            composeContainer(style = StyleProperties(background = IrValue.Known(code))),
            defaultContext
        )

        assertEquals(if (mismatch) listOf(StyleTokenRule.BACKGROUND_GRADIENT_MISMATCH) else emptyList(), diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that a gradient on only one side is reported, unless it has the same colour at every stop and so
     * looks like a solid fill.
     */
    @ParameterizedTest(name = "gradient in design={0}, second stop {1} -> mismatch={2}")
    @CsvSource("true, #FFFFFFFF, true", "false, #FFFFFFFF, true", "true, #FF000000, false", "false, #FF000000, false")
    fun `reports a gradient against a solid fill`(gradientInDesign: Boolean, secondStop: String, mismatch: Boolean) {
        val gradient = BackgroundStyle.Gradient(listOf(ColorValue.Literal("#FF000000"), ColorValue.Literal(secondStop)))
        val solid = BackgroundStyle.Solid(ColorValue.Literal("#FF000000"))
        val (design, code) = if (gradientInDesign) gradient to solid else solid to gradient

        val diagnostics = rule.evaluate(
            figmaContainer(style = StyleProperties(background = IrValue.Known(design))),
            composeContainer(style = StyleProperties(background = IrValue.Known(code))),
            defaultContext
        )

        assertEquals(if (mismatch) listOf(StyleTokenRule.BACKGROUND_GRADIENT_MISMATCH) else emptyList(), diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that a gradient is not reported against a solid colour that could not be read, because the token
     * may stand for a gradient itself.
     */
    @Test
    fun `skips a gradient against an unresolved color token`() {
        val gradient = BackgroundStyle.Gradient(listOf(ColorValue.Literal("#FF000000"), ColorValue.Literal("#FFFFFFFF")))
        val token = BackgroundStyle.Solid(ColorValue.TokenRef(name = "AppColors.hero"))

        val diagnostics = rule.evaluate(
            figmaContainer(style = StyleProperties(background = IrValue.Known(gradient))),
            composeContainer(style = StyleProperties(background = IrValue.Known(token))),
            defaultContext
        )

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that a gradient of theme colours matches a design in the light or the dark theme, but not one that
     * takes a colour from each theme.
     */
    @ParameterizedTest(name = "design {0} to {1} -> mismatch={2}")
    @CsvSource("#FF0000AA, #FFAA0000, false", "#FF8888FF, #FFFF8888, false", "#FF0000AA, #FFFF8888, true")
    fun `compares a gradient of theme colours within one theme`(start: String, end: String, mismatch: Boolean) {
        val design = BackgroundStyle.Gradient(listOf(ColorValue.Literal(start), ColorValue.Literal(end)), GradientOrientation.VERTICAL)
        val primary = ColorValue.TokenRef("primary", IrValue.Known("#FF0000AA"), IrValue.Known("#FF8888FF"))
        val error = ColorValue.TokenRef("error", IrValue.Known("#FFAA0000"), IrValue.Known("#FFFF8888"))
        val code = BackgroundStyle.Gradient(listOf(primary, error), GradientOrientation.VERTICAL)

        val diagnostics = rule.evaluate(
            figmaContainer(style = StyleProperties(background = IrValue.Known(design))),
            composeContainer(style = StyleProperties(background = IrValue.Known(code))),
            defaultContext
        )

        assertEquals(if (mismatch) listOf(StyleTokenRule.BACKGROUND_GRADIENT_MISMATCH) else emptyList(), diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that fontSizeSp comparison allows sub-epsilon differences and flags larger discrepancies.
     */
    @ParameterizedTest(name = "fontSizeSp figma={0} vs compose={1} expects mismatch={2}")
    @CsvSource(
        "16.0, 16.0, false",
        "16.0, 16.08, false",
        "16.0, 18.0, true"
    )
    fun `validates TextNode fontSizeSp within tolerance`(
        figmaSp: Float,
        composeSp: Float,
        expectMismatch: Boolean
    ) {
        val figma = figmaText(fontSizeSp = IrValue.Known(figmaSp))
        val compose = composeText(fontSizeSp = IrValue.Known(composeSp))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        if (expectMismatch) {
            val diagnostic = diagnostics.single()
            assertEquals(StyleTokenRule.FONT_SIZE_MISMATCH, diagnostic.ruleId)
            assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
            assertEquals("16sp", diagnostic.expected)
            assertEquals("18sp", diagnostic.actual)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that fontWeight comparisons pass on exact match and fail on distinct weights.
     */
    @ParameterizedTest(name = "fontWeight figma={0} vs compose={1} expects mismatch={2}")
    @CsvSource(
        "600, 600, false",
        "600, 400, true"
    )
    fun `validates TextNode fontWeight equality`(
        figmaWeight: Int,
        composeWeight: Int,
        expectMismatch: Boolean
    ) {
        val figma = figmaText(fontWeight = IrValue.Known(figmaWeight))
        val compose = composeText(fontWeight = IrValue.Known(composeWeight))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        if (expectMismatch) {
            val diagnostic = diagnostics.single()
            assertEquals(StyleTokenRule.FONT_WEIGHT_MISMATCH, diagnostic.ruleId)
            assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
            assertEquals("600", diagnostic.expected)
            assertEquals("400", diagnostic.actual)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /** Reports conditional weights only when none of the possible values matches the design. */
    @ParameterizedTest
    @CsvSource("500, '400 or 700'", "700,", "400,")
    fun `reports only definite font weight mismatches for conditional weights`(expected: Int, actual: String?) {
        val figma = figmaText(fontWeight = IrValue.Known(expected))
        val compose = composeText(fontWeight = IrValue.Unknown()).copy(possibleFontWeights = setOf(700, 400))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        val expectedFindings = if (actual == null) emptyList() else listOf(StyleTokenRule.FONT_WEIGHT_MISMATCH to actual)
        assertEquals(expectedFindings, diagnostics.map { it.ruleId to it.actual })
    }

    /** Reports a conditional text size only when no branch satisfies the design. */
    @ParameterizedTest
    @CsvSource("9, '10sp or 11sp'", "10,", "11,")
    fun `reports only definite font size mismatches for conditional styles`(expected: Float, actual: String?) {
        val figma = figmaText().copy(fontSizeSp = IrValue.Known(expected))
        val compose = composeText().copy(fontSizeSp = IrValue.Unknown(), possibleFontSizesSp = setOf(11f, 10f))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /**
     * Checks that only different known families produce a font family diagnostic.
     */
    @ParameterizedTest
    @CsvSource("Lato, Inter, Inter", "Lato, lato,", "Lato,,", ",Lato,")
    fun `compares known font families ignoring case`(expected: String?, actual: String?, reported: String?) {
        val figma = figmaText().copy(fontFamily = expected?.let { IrValue.Known(it) } ?: IrValue.Absent)
        val compose = composeText().copy(fontFamily = actual?.let { IrValue.Known(it) } ?: IrValue.Absent)

        val findings = rule.evaluate(figma, compose, defaultContext)

        assertEquals(
            reported?.let { listOf(StyleTokenRule.FONT_FAMILY_MISMATCH to it) }.orEmpty(),
            findings.map { it.ruleId to it.actual }
        )
    }

    /**
     * Checks the nominal line height tolerance and skips absent values.
     */
    @ParameterizedTest
    @CsvSource("24,44,44sp", "24,24.05,", "24,,", ",44,")
    fun `compares known line heights with text tolerance`(expected: Float?, actual: Float?, reported: String?) {
        val figma = figmaText().copy(lineHeightSp = expected?.let { IrValue.Known(it) } ?: IrValue.Absent)
        val compose = composeText().copy(lineHeightSp = actual?.let { IrValue.Known(it) } ?: IrValue.Absent)

        val findings = rule.evaluate(figma, compose, defaultContext)

        assertEquals(
            reported?.let { listOf(StyleTokenRule.LINE_HEIGHT_MISMATCH to it) }.orEmpty(),
            findings.map { it.ruleId to it.actual }
        )
    }

    /**
     * Verifies that TextNode color mismatches emit TEXT_COLOR_MISMATCH using token metadata when available.
     */
    @Test
    fun `emits TEXT_COLOR_MISMATCH when text color differs`() {
        val figma = figmaText(color = IrValue.Known(ColorValue.Literal("#FF1C1B1F")))
        val compose = composeText(
            color = IrValue.Known(ColorValue.TokenRef("onBackground", IrValue.Known("#FFFFFFFF")))
        )

        val diagnostic = rule.evaluate(figma, compose, defaultContext).single()

        assertEquals(StyleTokenRule.TEXT_COLOR_MISMATCH, diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
        assertEquals("#FF1C1B1F", diagnostic.expected)
        assertEquals("onBackground (#FFFFFFFF)", diagnostic.actual)
    }

    /**
     * Verifies that TextNode.hardcodedFontSizeDp emits HARDCODED_TEXT_DP_WARNING without duplicate FONT_SIZE_MISMATCH.
     */
    @Test
    fun `emits HARDCODED_TEXT_DP_WARNING without duplicate font size error when text uses dp`() {
        val figma = figmaText(fontSizeSp = IrValue.Known(16f))
        val compose = composeText(
            fontSizeSp = IrValue.Unknown("Font size uses hardcoded dp: 16.dp"),
            hardcodedFontSizeDp = 16f
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(StyleTokenRule.HARDCODED_TEXT_DP_WARNING, diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.WARNING, diagnostic.severity)
        assertEquals("16sp", diagnostic.expected)
        assertEquals("16dp", diagnostic.actual)
        assertEquals(compose.sourceLocation, diagnostic.sourceLocation)
    }

    /**
     * Verifies that LeafKind.ICON tint comparison emits ICON_TINT_MISMATCH on difference and ignores non-icon leaves.
     */
    @Test
    fun `validates icon tint only on ICON leaf nodes`() {
        val figmaIcon = LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal("#FF111111")), id = "4:3", name = "BackIcon")
        val composeIcon = LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal("#FF222222")), sourceLocation = SourceLocation("Card.kt", 33, 9))
        val figmaImage = LeafNode(kind = LeafKind.IMAGE, tint = IrValue.Known(ColorValue.Literal("#FF111111")))
        val composeImage = LeafNode(kind = LeafKind.IMAGE, tint = IrValue.Known(ColorValue.Literal("#FF222222")))

        val iconDiagnostic = rule.evaluate(figmaIcon, composeIcon, defaultContext).single()
        assertEquals(StyleTokenRule.ICON_TINT_MISMATCH, iconDiagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, iconDiagnostic.severity)
        assertEquals("#FF111111", iconDiagnostic.expected)
        assertEquals("#FF222222", iconDiagnostic.actual)
        assertTrue(rule.evaluate(figmaImage, composeImage, defaultContext).isEmpty())
    }

    /**
     * Verifies that matching Circular corner radii on both sides pass without diagnostics.
     */
    @Test
    fun `accepts matching circular corner radii on both sides`() {
        val figma = figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.Circular)))
        val compose = composeContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.Circular)))

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * Verifies pill/circle equivalence when one side is isCircular and the other uses a uniform pill radius.
     */
    @ParameterizedTest(name = "circular vs uniform radius={0}dp with fixedWidth={1}dp expects mismatch={2}")
    @CsvSource(
        "24.0, 48.0, false",
        "999.0, 48.0, false",
        "16.0, 32.0, false",
        "8.0, 48.0, true",
        "24.0, -1.0, false",
        "12.0, -1.0, true"
    )
    fun `evaluates circular vs numeric pill corner radius`(
        figmaRadiusDp: Float,
        fixedWidthDp: Float,
        expectMismatch: Boolean
    ) {
        val constraints = if (fixedWidthDp > 0f) {
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(fixedWidthDp)),
                vertical = IrValue.Known(SizingRule.FIXED(fixedWidthDp))
            )
        } else {
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            )
        }
        val figma = figmaContainer(
            constraints = constraints,
            style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(figmaRadiusDp)))
        )
        val compose = composeContainer(
            constraints = constraints,
            style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.Circular))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        if (expectMismatch) {
            assertEquals(StyleTokenRule.CORNER_RADIUS_MISMATCH, diagnostics.single().ruleId)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that uniform numeric corner radii follow ValidationContext.toleranceDp.
     */
    @ParameterizedTest(name = "uniform corner radius figma={0}dp vs compose={1}dp expects mismatch={2}")
    @CsvSource(
        "12.0, 12.0, false",
        "12.0, 12.5, false",
        "12.0, 13.0, true",
        "12.0, 16.0, true"
    )
    fun `validates uniform corner radius against toleranceDp`(
        figmaDp: Float,
        composeDp: Float,
        expectMismatch: Boolean
    ) {
        val figma = figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(figmaDp))))
        val compose = composeContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(composeDp))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        if (expectMismatch) {
            val diagnostic = diagnostics.single()
            assertEquals(StyleTokenRule.CORNER_RADIUS_MISMATCH, diagnostic.ruleId)
            assertEquals("12dp", diagnostic.expected)
            assertEquals(formatDp(composeDp), diagnostic.actual)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that asymmetric corner radii emit corner-specific rule IDs while skipping Unknown corners.
     */
    @Test
    fun `emits per-corner diagnostics for asymmetric corner radii and skips Unknown corners`() {
        val figma = figmaContainer(
            style = StyleProperties(
                cornerRadius = IrValue.Known(
                    CornerRadius(
                        topStartDp = IrValue.Known(16f),
                        topEndDp = IrValue.Known(16f),
                        bottomEndDp = IrValue.Known(8f),
                        bottomStartDp = IrValue.Known(0f)
                    )
                )
            )
        )
        val compose = composeContainer(
            style = StyleProperties(
                cornerRadius = IrValue.Known(
                    CornerRadius(
                        topStartDp = IrValue.Known(8f),
                        topEndDp = IrValue.Unknown("Dynamic corner"),
                        bottomEndDp = IrValue.Known(8f),
                        bottomStartDp = IrValue.Known(12f)
                    )
                )
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(2, diagnostics.size)
        assertEquals(StyleTokenRule.CORNER_RADIUS_TOP_START_MISMATCH, diagnostics[0].ruleId)
        assertEquals("16dp", diagnostics[0].expected)
        assertEquals("8dp", diagnostics[0].actual)
        assertEquals(StyleTokenRule.CORNER_RADIUS_BOTTOM_START_MISMATCH, diagnostics[1].ruleId)
        assertEquals("0dp", diagnostics[1].expected)
        assertEquals("12dp", diagnostics[1].actual)
    }

    /**
     * Verifies that BorderStroke validates both widthDp within tolerance and border color.
     */
    @Test
    fun `validates BorderStroke widthDp and color`() {
        val figma = figmaContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(1f, ColorValue.Literal("#FFE0E0E0"))))
        )
        val compose = composeContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(3f, ColorValue.Literal("#FF000000"))))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(2, diagnostics.size)
        assertEquals(StyleTokenRule.BORDER_WIDTH_MISMATCH, diagnostics[0].ruleId)
        assertEquals("1dp", diagnostics[0].expected)
        assertEquals("3dp", diagnostics[0].actual)
        assertEquals(StyleTokenRule.BORDER_COLOR_MISMATCH, diagnostics[1].ruleId)
        assertEquals("#FFE0E0E0", diagnostics[1].expected)
        assertEquals("#FF000000", diagnostics[1].actual)
    }

    /**
     * Verifies end-to-end StyleTokenRule execution inside ConformanceDiffEngine with CompositeRuleEngine.
     */
    @Test
    fun `integrates with ConformanceDiffEngine preserving node traceability`() {
        val figmaTree = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF")))),
            id = "4:10",
            name = "RootCard",
            children = listOf(
                figmaText(fontSizeSp = IrValue.Known(20f), id = "4:11", name = "CardTitle"),
                LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal("#FF000000")), id = "4:12", name = "CardIcon")
            )
        )
        val composeTree = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF")))),
            sourceLocation = SourceLocation("ProfileCard.kt", 10, 5),
            children = listOf(
                composeText(fontSizeSp = IrValue.Unknown("dp"), hardcodedFontSizeDp = 20f, line = 14),
                LeafNode(kind = LeafKind.ICON, tint = IrValue.Known(ColorValue.Literal("#FF333333")), sourceLocation = SourceLocation("ProfileCard.kt", 18, 9))
            )
        )

        val engine = ConformanceDiffEngine(CompositeRuleEngine(StyleTokenRule()))
        val diagnostics = engine.diff(figmaTree, composeTree)

        assertEquals(2, diagnostics.size)
        assertEquals(StyleTokenRule.HARDCODED_TEXT_DP_WARNING, diagnostics[0].ruleId)
        assertEquals("4:11", diagnostics[0].figmaNodeId)
        assertEquals(StyleTokenRule.ICON_TINT_MISMATCH, diagnostics[1].ruleId)
        assertEquals("4:12", diagnostics[1].figmaNodeId)
    }

    /**
     * Verifies that Unknown and Absent typography and icon tint properties are skipped silently (NFR-07).
     */
    @Test
    fun `skips Unknown and Absent typography and icon tint properties silently`() {
        val figma = figmaText(
            fontSizeSp = IrValue.Unknown("Dynamic size"),
            fontWeight = IrValue.Unknown("Dynamic weight"),
            color = IrValue.Unknown("Dynamic color")
        )
        val compose = composeText(
            fontSizeSp = IrValue.Known(16f),
            fontWeight = IrValue.Known(700),
            color = IrValue.Known(ColorValue.Literal("#FF000000"))
        )
        val figmaIcon = LeafNode(kind = LeafKind.ICON, tint = IrValue.Absent)
        val composeIcon = LeafNode(kind = LeafKind.ICON, tint = IrValue.Unknown("LocalContentColor.current"))

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaIcon, composeIcon, defaultContext).isEmpty())
    }

    /**
     * Verifies that Circular vs asymmetric corners emit CORNER_RADIUS_MISMATCH while partially Unknown numeric corners skip silently.
     */
    @Test
    fun `handles Circular vs asymmetric and partially Unknown corner radii`() {
        val asymmetric = CornerRadius(
            topStartDp = IrValue.Known(12f),
            topEndDp = IrValue.Known(12f),
            bottomEndDp = IrValue.Known(0f),
            bottomStartDp = IrValue.Known(0f)
        )
        val partialUnknown = CornerRadius(
            topStartDp = IrValue.Known(12f),
            topEndDp = IrValue.Unknown("Dynamic"),
            bottomEndDp = IrValue.Known(12f),
            bottomStartDp = IrValue.Known(12f)
        )
        val circularNode = composeContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.Circular)))

        val mismatch = rule.evaluate(
            figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(asymmetric))),
            circularNode,
            defaultContext
        ).single()
        assertEquals(StyleTokenRule.CORNER_RADIUS_MISMATCH, mismatch.ruleId)

        assertTrue(
            rule.evaluate(
                figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(partialUnknown))),
                circularNode,
                defaultContext
            ).isEmpty()
        )
    }

    /**
     * Verifies that BorderStroke accepts widthDp within tolerance with matching TokenRef colors and skips Unknown border fields.
     */
    @Test
    fun `accepts matching BorderStroke within tolerance and skips Unknown border fields`() {
        val token = ColorValue.TokenRef("outline", IrValue.Known("#FF79747E"))
        val figmaMatching = figmaContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(1f, ColorValue.Literal("#FF79747E"))))
        )
        val composeMatching = composeContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(1.5f, token)))
        )
        val figmaUnknown = figmaContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(IrValue.Unknown("Dynamic"), IrValue.Absent)))
        )
        val composeUnknown = composeContainer(
            style = StyleProperties(border = IrValue.Known(BorderStroke(2f, token)))
        )

        assertTrue(rule.evaluate(figmaMatching, composeMatching, defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaUnknown, composeUnknown, defaultContext).isEmpty())
    }

    /**
     * Verifies that a text colour from a theme token that could not be resolved is recorded as not compared.
     */
    @Test
    fun `records an unresolved theme text colour as not compared`() {
        val context = ValidationContext()
        val figma = figmaText(color = IrValue.Known(ColorValue.Literal("#FF000000")))
        val compose = composeText(color = IrValue.Known(ColorValue.TokenRef(name = "primary")))

        val diagnostics = rule.evaluate(figma, compose, context)

        assertTrue(diagnostics.isEmpty())
        assertEquals(
            listOf("Theme color 'primary' could not be resolved"),
            context.run.notCompared.values().filter { it.property == "text color" }.map { it.reason }
        )
    }

    /**
     * Verifies that a rounded Compose shape against a square Figma frame is reported.
     */
    @Test
    fun `reports a rounded Compose shape against square Figma corners`() {
        val figma = figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(0f))))
        val compose = composeContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(8f))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(listOf("Expected corner radius 0dp, found 8dp."), diagnostics.map { it.message })
    }

    /**
     * Verifies that square Figma corners against a Compose node without a shape give no finding and
     * are not recorded as not compared.
     */
    @Test
    fun `accepts square Figma corners against a Compose node without a shape`() {
        val context = ValidationContext()
        val figma = figmaContainer(style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(0f))))

        val diagnostics = rule.evaluate(figma, composeContainer(), context)

        assertTrue(diagnostics.isEmpty())
        assertTrue(context.run.notCompared.values().none { it.property == "corner radius" })
    }
}
