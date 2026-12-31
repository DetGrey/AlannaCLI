package alanna.compose.parser.modifiers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ComposeModifierParser], verifying extraction of padding, dimensional constraints,
 * styling, additive accumulation, and safe fallback handling from modifier chains.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeModifierParserTest {

    /** Selects a known height or preserves the exhaustive heights of a runtime condition. */
    @ParameterizedTest
    @CsvSource("true, 24", "false, 28", "runtime,")
    fun `reads conditional modifier heights`(condition: String, expected: Float?, psi: PsiTestEnvironment) {
        val call = psi.parseCall("Box(Modifier.height(if ($condition) 24.dp else 28.dp))")
        val sizing = assertIs<SizingRule.FIXED>(
            assertIs<IrValue.Known<SizingRule>>(ComposeModifierParser.parse(call, TEST_MATERIAL3).verticalSizing).value
        )
        val candidates = if (expected == null) setOf(24f, 28f) else emptySet()

        assertEquals(expected to candidates, sizing.measure.knownValue()?.valueDp?.knownValue() to sizing.possibleDp)
    }

    /** Evaluates padding arithmetic only when both token values come from the theme. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `resolves summed padding only with both theme dimensions`(completeTheme: Boolean, psi: PsiTestEnvironment) {
        val call = psi.parseCall("Box(Modifier.padding(top = spacing.small + spacing.xSmall))")
        val dimensions = if (completeTheme) mapOf("small" to 9f, "xSmall" to 4f) else mapOf("small" to 9f)

        val top = ComposeModifierParser.parse(call, TEST_MATERIAL3, themeTokens = ThemeTokensMap(dimensions = dimensions))
            .padding.effectiveDp(PaddingEdge.TOP)

        if (completeTheme) assertEquals(IrValue.Known(13f), top)
        else assertIs<IrValue.Unknown>(top)
    }

    /**
     * Checks that modifier chains distinguish a missing rule, an unreadable rule, and an unreadable measure.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "Modifier | absent",
        "Modifier.width(0.dp) | zero",
        "Modifier.width(getWidth()) | measure",
        "Modifier.then(getSizing()) | rule"
    ])
    fun `preserves the state of a width rule`(
        modifier: String,
        state: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "SizingScreen.kt", """
            @Composable
            fun SizingScreen() {
                Box(modifier = $modifier)
            }
        """)
        val expected = when (state) {
            "absent" -> IrValue.Absent
            "zero" -> IrValue.Known(SizingRule.FIXED(0f))
            "measure" -> IrValue.Known(SizingRule.FIXED(IrValue.Unknown("Fixed measure could not be read")))
            else -> IrValue.Unknown("Modifier chain could not be fully read")
        }
        assertEquals(expected, root.constraints.horizontal)
    }

    /**
     * A container whose modifier chain holds a call that cannot be read, e.g. a project modifier
     * from another module that may draw an image, is marked. A readable chain is not.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = [
        "Modifier.height(40.dp).artworkLayer(R.drawable.bike) | true",
        "Modifier.height(40.dp) | false"
    ])
    fun `marks a container with an unread modifier`(
        modifier: String,
        expected: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "ArtworkScreen.kt", """
            @Composable
            fun ArtworkScreen() {
                Box(modifier = $modifier)
            }
        """)

        assertEquals(expected, assertIs<ContainerNode>(root).hasUnreadModifier)
    }

    /**
     * Checks that a top padding subtotal and token survive alongside an unreadable term.
     */
    @Test
    fun `keeps all directional padding contributions`(psi: PsiTestEnvironment) {
        val box = psi.parseCall(
            "Box(Modifier.padding(top = 4.dp).padding(top = Spacing.medium).padding(top = getExtra())) {}")
        val padding = ComposeModifierParser.parse(box, TEST_MATERIAL3).padding
        val expected = PaddingValues(
            topDp = 4f,
            contributions = mapOf(PaddingEdge.TOP to listOf(
                IrValue.Known(DimensionValue.TokenRef("medium", suggestedDp = 16f)),
                IrValue.Unknown("Padding value could not be read")
            ))
        )
        assertEquals(expected, padding)
    }

    /**
     * Checks that the modifier parser keeps the base background when the alpha is unknown.
     */
    @Test
    fun `keeps the base background when the alpha is unknown`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "PaintScreen.kt", """
            @Composable
            fun PaintScreen(opacity: Float) {
                Box(Modifier.background(Color.Red.copy(alpha = opacity)))
            }
        """)

        val expected = IrValue.Known(
            BackgroundStyle.Solid(
                ColorValue.Literal("#FFFF0000"),
                IrValue.Unknown("Color alpha override could not be evaluated")
            )
        )
        assertEquals(expected, root.style.background)
    }

    /**
     * Checks that the modifier parser extracts solid background literals and visible same-file constants.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = ';',
        value = [
            "Color(0x80FF0000); #80FF0000",
            "badge; #80FF0000",
            "Palette.badge; #FF00FF00",
            "outer; #FF0000FF"
        ]
    )
    fun `extracts solid background literals and visible same-file constants`(
        paint: String,
        hex: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "PaintScreen.kt", """
            private val badge = Color.Black
            private val outer = Color.Blue
            private object Palette { val badge = Color.Green }

            @Composable
            fun PaintScreen() {
                val badge = Color(255, 0, 0, 128)
                Box(Modifier.background($paint))
            }
        """)

        assertEquals(IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(hex))), root.style.background)
    }

    /**
     * Checks that the modifier parser keeps unsupported and competing backgrounds in the IR.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = ';',
        value = [
            "background(brush = Brush.linearGradient(colors)); Brush background is unsupported",
            "background(Brush.linearGradient(colors)); Brush background is unsupported",
            "background(brushPaint); Brush background is unsupported",
            "background(runtimePaint()); Background paint could not be read",
            "background(alias); Background paint could not be read",
            "background(mutablePaint); Background paint could not be read",
            "background(shadowed); Background paint could not be read",
            "background(Color.Red.copy(alpha = 0.5f, red = 0.2f)); Color copy changes channels other than alpha",
            "background(Color.Red).padding(8.dp).background(Color.Blue); Multiple background paints",
            "background(Color.Red).then(Modifier.background(Color.Blue)); Multiple background paints",
            "background(); Background paint is missing"
        ]
    )
    fun `keeps unsupported and competing backgrounds in the IR`(
        modifier: String,
        reason: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "PaintScreen.kt", """
            private val shadowed = Color.Green
            private val base = Color.Red
            private val alias = base

            @Composable
            fun PaintScreen(shadowed: Color) {
                val brushPaint = Brush.linearGradient(colors)
                var mutablePaint = Color.Blue
                Box(Modifier.$modifier)
            }
        """)

        assertEquals(IrValue.Unknown(reason), root.style.background)
    }

    /**
     * Checks that the modifier parser extracts padding from various padding modifier syntaxes.
     */
    @ParameterizedTest(name = "extracts padding from Modifier.{0} -> top={1}, start={2}, bottom={3}, end={4}")
    @CsvSource(
        delimiter = ';',
        value = [
            "padding(16.dp); 16.0; 16.0; 16.0; 16.0",
            "padding(all = 8.dp); 8.0; 8.0; 8.0; 8.0",
            "padding(horizontal = 16.dp, vertical = 8.dp); 8.0; 16.0; 8.0; 16.0",
            "padding(16.dp, 8.dp); 8.0; 16.0; 8.0; 16.0",
            "padding(start = 4.dp, top = 8.dp, end = 12.dp, bottom = 16.dp); 8.0; 4.0; 16.0; 12.0",
            "padding(4.dp, 8.dp, 12.dp, 16.dp); 8.0; 4.0; 16.0; 12.0"
        ]
    )
    fun `extracts padding from various padding modifier syntaxes`(
        paddingCall: String,
        expectedTop: Float,
        expectedStart: Float,
        expectedBottom: Float,
        expectedEnd: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(modifier = Modifier.$paddingCall)
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(
            PaddingValues(topDp = expectedTop, startDp = expectedStart, bottomDp = expectedBottom, endDp = expectedEnd),
            values.padding
        )
    }

    /**
     * Checks that the modifier parser accumulates multiple chained padding modifiers additively.
     */
    @Test
    fun `accumulates multiple chained padding modifiers additively`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier
                        .padding(16.dp)
                        .padding(horizontal = 8.dp)
                        .padding(top = 4.dp)
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        // start: 16 + 8 = 24; end: 16 + 8 = 24; top: 16 + 0 + 4 = 20; bottom: 16 + 0 + 0 = 16
        assertEquals(
            PaddingValues(topDp = 20f, startDp = 24f, bottomDp = 16f, endDp = 24f),
            values.padding
        )
    }

    /**
     * Checks that the modifier parser extracts fixed sizing constraints from size modifier variants.
     */
    @ParameterizedTest(name = "extracts size constraints from Modifier.{0} -> width={1}dp, height={2}dp")
    @CsvSource(
        delimiter = ';',
        value = [
            "size(48.dp); 48.0; 48.0",
            "size(size = 48.dp); 48.0; 48.0",
            "size(100.dp, 50.dp); 100.0; 50.0",
            "size(width = 100.dp, height = 50.dp); 100.0; 50.0",
            "requiredSize(48.dp); 48.0; 48.0"
        ]
    )
    fun `extracts fixed sizing constraints from size modifier variants`(
        sizeCall: String,
        expectedWidthDp: Float,
        expectedHeightDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(modifier = Modifier.$sizeCall)
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(SizingRule.FIXED(expectedWidthDp), values.horizontalSizing.knownValue())
        assertEquals(SizingRule.FIXED(expectedHeightDp), values.verticalSizing.knownValue())
    }

    /**
     * Checks that the modifier parser extracts explicit width and height constraints.
     */
    @ParameterizedTest(name = "extracts explicit {0} constraint {1}dp")
    @CsvSource(
        "width, 120.0",
        "height, 60.0",
        "requiredWidth, 120.0",
        "requiredHeight, 60.0"
    )
    fun `extracts explicit width and height constraints`(
        dimension: String,
        expectedDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.$dimension
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(modifier = Modifier.$dimension(${expectedDp}.dp))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        if (dimension.endsWith("idth")) {
            assertEquals(SizingRule.FIXED(expectedDp), values.horizontalSizing.knownValue())
            assertNull(values.verticalSizing.knownValue())
        } else {
            assertNull(values.horizontalSizing.knownValue())
            assertEquals(SizingRule.FIXED(expectedDp), values.verticalSizing.knownValue())
        }
    }

    /** Marks a horizontal scrolling modifier on the layout that owns it. */
    @Test
    fun `marks a Row with a horizontal scroll modifier as scrollable`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val call = parseFirstCall(psi, tempDir, "fun Screen() { Row(Modifier.horizontalScroll(state)) {} }")
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL))

        val actual = ComposeModifierParser.parse(call, TEST_MATERIAL3).applyTo(row)

        assertTrue(assertIs<ContainerNode>(actual).isScrollable)
    }
    /**
     * Checks that the modifier parser extracts fill sizing rules from fillMax modifiers and from
     * `matchParentSize()`, which takes the size of its `Box`.
     */
    @ParameterizedTest(name = "extracts fill constraints from Modifier.{0} -> horiz={1}, vert={2}")
    @CsvSource(
        "fillMaxWidth(), 1.0, 0.0",
        "fillMaxWidth(0.8f), 0.8, 0.0",
        "fillMaxHeight(), 0.0, 1.0",
        "fillMaxHeight(0.5f), 0.0, 0.5",
        "fillMaxSize(), 1.0, 1.0",
        "fillMaxSize(0.7f), 0.7, 0.7",
        "matchParentSize(), 1.0, 1.0"
    )
    fun `extracts fill sizing rules from fillMax modifiers`(
        modifierCall: String,
        expectedHorizWeight: Float,
        expectedVertWeight: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.fillMaxHeight
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.$modifierCall)
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        val expectedHoriz = if (expectedHorizWeight > 0f) SizingRule.FILL(fraction = IrValue.Known(expectedHorizWeight)) else null
        val expectedVert = if (expectedVertWeight > 0f) SizingRule.FILL(fraction = IrValue.Known(expectedVertWeight)) else null
        assertEquals(expectedHoriz, values.horizontalSizing.knownValue())
        assertEquals(expectedVert, values.verticalSizing.knownValue())
    }

    /**
     * Checks that the modifier parser reads the first weight call without guessing unknown arguments.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "weight(2f) | 2 | true | ",
            "weight(2f, false) | 2 | false | ",
            "weight(fill = false, weight = 2f) | 2 | false | ",
            "weight(0f) | | true | Weight is not positive (0.0)",
            "weight(-2f, fill = false) | | false | Weight is not positive (-2.0)",
            "weight(getShare(), fill = false) | | false | Weight could not be read",
            "weight(2f, fill = getFill()) | 2 | | ",
            "weight(1f).weight(2f, fill = false) | 1 | true | ",
            "then(Modifier.weight(getShare(), fill = false)).weight(2f) | | false | Weight could not be read"
        ]
    )
    fun `reads the first weight call without guessing unknown arguments`(
        modifier: String,
        weight: Float?,
        fill: Boolean?,
        weightReason: String?,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = Modifier.$modifier)")

        assertEquals(expectedWeight(weight, weightReason, fill), ComposeModifierParser.parse(call, TEST_MATERIAL3).weight.knownValue())
    }

    /**
     * Checks that the modifier parser reads the visible local val for weight and fill, also through another val.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "val share = 2f | | weight(share) | 2 | true",
            "val share = 2f; val stretch = false | | weight(share, stretch) | 2 | false",
            "val outside = 2f | | weight(outside) | 2 | true",
            "| val outside = 2f | weight(outside) | 4 | true",
            "var outside = 2f | | weight(outside) | | true",
            "val alias = outside | | weight(alias) | 4 | true",
            "| | weight(globalShare) | | true"
        ]
    )
    fun `reads the visible local val for weight and fill`(
        before: String?,
        after: String?,
        modifier: String,
        weight: Float?,
        fill: Boolean?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val parsed = psi.createAndParse(tempDir, "ModifierTest.kt", """
            val globalShare = 5f
            fun TestScreen() {
                val outside = 4f
                Row {
                    ${before.orEmpty()}
                    Box(modifier = Modifier.$modifier)
                    ${after.orEmpty()}
                }
            }
        """)
        // Read the call inside Row so nearby declarations and their order are part of the test.
        val screen = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>().single()
        val row = screen.bodyBlockExpression!!.statements.filterIsInstance<KtCallExpression>().single()
        val box = PsiExpressionUtils.findLambda(row)!!.bodyExpression!!.statements.filterIsInstance<KtCallExpression>().single()

        assertEquals(expectedWeight(weight, "Weight could not be read", fill), ComposeModifierParser.parse(box, TEST_MATERIAL3).weight.knownValue())
    }

    /**
     * Builds the expected weight, using [weightReason] when the weight is unknown.
     */
    private fun expectedWeight(weight: Float?, weightReason: String?, fill: Boolean?): LayoutWeight =
        LayoutWeight(weight.knownOrUnknown(weightReason), fill.knownOrUnknown("Weight fill flag could not be read"))

    /**
     * Checks that the modifier parser keeps width and height rules independent of weight.
     */
    @Test
    fun `keeps width and height rules independent of weight`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = Modifier.height(48.dp).weight(2f).fillMaxWidth(0.5f))")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        assertEquals(Triple(SizingRule.FILL(fraction = IrValue.Known(0.5f)), SizingRule.FIXED(48f), LayoutWeight(IrValue.Known(2f), IrValue.Known(true))),
            Triple(values.horizontalSizing.knownValue(), values.verticalSizing.knownValue(), values.weight.knownValue()))
    }

    /**
     * `heightIn` keeps the height following the content and stores the bounds it gives.
     */
    @ParameterizedTest(name = "Modifier.{0} -> min={1}, max={2}")
    @CsvSource(
        "'heightIn(min = 48.dp)', 48, ",
        "'heightIn(max = 56.dp)', , 56",
        "'heightIn(40.dp, 56.dp)', 40, 56"
    )
    fun `reads heightIn as a hugging height with bounds`(modifier: String, min: Float?, max: Float?, psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.$modifier)"), TEST_MATERIAL3)

        assertEquals(
            Triple(SizingRule.HUG, min, max),
            Triple(
                values.verticalSizing.knownValue(),
                values.minHeight.knownValue()?.valueDp?.knownValue(),
                values.maxHeight.knownValue()?.valueDp?.knownValue()
            )
        )
    }

    /** A bound that cannot be read stays unknown, so the height is not compared. */
    @Test
    fun `keeps an unreadable heightIn bound unknown`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.heightIn(min = minHeight()))"), TEST_MATERIAL3)

        assertIs<IrValue.Unknown>(values.minHeight)
    }

    /** A theme token bound, e.g. `sizing.touchTarget`, is kept as a token so the theme pass can resolve it. */
    @Test
    fun `keeps a heightIn theme token for the theme pass`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.heightIn(min = sizing.touchTarget))"), TEST_MATERIAL3)

        assertEquals("touchTarget", assertIs<DimensionValue.TokenRef>(values.minHeight.knownValue()).name)
    }

    /** An exact height before `heightIn` wins, as in Compose. */
    @Test
    fun `keeps an earlier exact height over heightIn`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.height(40.dp).heightIn(min = 48.dp))"), TEST_MATERIAL3)

        assertEquals(SizingRule.FIXED(40f) to IrValue.Absent, values.verticalSizing.knownValue() to values.minHeight)
    }

    /**
     * Padding before the first background, border or clip lies outside the painted area and becomes
     * the margin. Padding after it, or in a chain without paint, stays inner padding.
     */
    @ParameterizedTest(name = "Modifier.{0} -> padding={1}, margin={2}")
    @CsvSource(
        "'padding(8.dp).border(1.dp, Color.Gray)', 0, 8",
        "'border(1.dp, Color.Gray).padding(8.dp)', 8, 0",
        "'padding(4.dp).background(Color.White).padding(8.dp)', 8, 4",
        "'padding(8.dp).clip(RoundedCornerShape(4.dp))', 0, 8",
        "'padding(8.dp)', 8, 0"
    )
    fun `splits padding around the first paint into padding and margin`(
        modifier: String,
        paddingDp: Float,
        marginDp: Float,
        psi: PsiTestEnvironment
    ) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.$modifier)"), TEST_MATERIAL3)

        assertEquals(paddingDp to marginDp, values.padding.startDp to values.margin.startDp)
    }

    /**
     * Checks that the modifier parser extracts HUG sizing constraints from wrapContent modifiers.
     */
    @ParameterizedTest(name = "extracts HUG constraint from Modifier.{0}")
    @CsvSource(
        "wrapContentWidth, true, false",
        "wrapContentHeight, false, true",
        "wrapContentSize, true, true"
    )
    fun `extracts HUG sizing constraints from wrapContent modifiers`(
        modifierName: String,
        expectsHorizHug: Boolean,
        expectsVertHug: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.$modifierName
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.$modifierName())
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(if (expectsHorizHug) SizingRule.HUG else null, values.horizontalSizing.knownValue())
        assertEquals(if (expectsVertHug) SizingRule.HUG else null, values.verticalSizing.knownValue())
    }

    /**
     * Checks that the modifier parser extracts background color and shape.
     */
    @Test
    fun `extracts background color and shape`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier.background(
                        color = Color.Red,
                        shape = RoundedCornerShape(12.dp)
                    )
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        val solid = assertIs<BackgroundStyle.Solid>((values.background as IrValue.Known).value)
        assertEquals(ColorValue.Literal("#FFFF0000"), solid.color)
        assertEquals(CornerRadius.all(12f), values.cornerRadius.knownValue())
    }

    /**
     * Checks that the modifier parser extracts border with width, color and cornerRadius.
     */
    @Test
    fun `extracts border with width, color and cornerRadius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.border
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier.border(
                        width = 2.dp,
                        color = Color.Blue,
                        shape = RoundedCornerShape(8.dp)
                    )
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        val border = values.border.knownValue()
        assertNotNull(border)
        assertEquals(2f, border.widthDp.knownValue())
        assertEquals(ColorValue.Literal("#FF0000FF"), border.color.knownValue())
        assertEquals(CornerRadius.all(8f), values.cornerRadius.knownValue())
    }

    /**
     * Checks that the modifier parser extracts clip shape into cornerRadius.
     */
    @Test
    fun `extracts clip shape into cornerRadius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.shape.CircleShape
            import androidx.compose.ui.draw.clip
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.clip(CircleShape))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(CornerRadius.Circular, values.cornerRadius.knownValue())
    }

    /**
     * Checks that the modifier parser extracts clip shape with MaterialTheme shapes token into cornerRadius.
     */
    @Test
    fun `extracts clip with MaterialTheme shapes token into cornerRadius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.ui.draw.clip
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.clip(MaterialTheme.shapes.large))
            }
            """
        )

        val customTokens = ThemeTokensMap(
            shapes = mapOf("large" to CornerRadius.all(20f))
        )
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3, themeTokens = customTokens)
        assertEquals(CornerRadius.all(20f), values.cornerRadius.knownValue())

        val defaultValues = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(CornerRadius.all(16f), defaultValues.cornerRadius.knownValue())
    }

    /**
     * Checks that the modifier parser safely skips non-layout modifiers without error.
     */
    @Test
    fun `safely skips non-layout modifiers without error`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.clickable
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier
                        .clickable {}
                        .padding(16.dp)
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(PaddingValues.all(16f), values.padding)
    }

    /**
     * Checks that the modifier parser handles positional Modifier without named parameter in call.
     */
    @Test
    fun `handles positional Modifier without named parameter in call`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.foundation.layout.height
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Spacer(Modifier.height(24.dp))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(SizingRule.FIXED(24f), values.verticalSizing.knownValue())
    }

    /**
     * Checks that the modifier parser resolves standard spacing design token with suggested value and TokenRef.
     */
    @Test
    fun `resolves standard spacing design token with suggested value and TokenRef`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.padding(Spacing.medium))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(0f, values.padding.topDp)
        assertEquals(0f, values.padding.startDp)
        val token = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.TOP).single().knownValue())
        assertEquals("medium", token.name)
        assertEquals(IrValue.Unknown(), token.resolvedDp)
        assertEquals(IrValue.Unknown(), token.valueDp)
        assertEquals(16f, token.suggestedDp)
        assertTrue(token.isSuggested)
    }

    /**
     * Checks that the modifier parser handles unknown design token safely with null suggestion and 0f fallback.
     */
    @Test
    fun `handles unknown design token safely with null suggestion and 0f fallback`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.padding(Spacing.customUnknown))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(0f, values.padding.topDp)
        val token = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.TOP).single().knownValue())
        assertEquals("customUnknown", token.name)
        assertEquals(IrValue.Unknown(), token.resolvedDp)
        assertEquals(IrValue.Unknown(), token.valueDp)
        assertNull(token.suggestedDp)
        assertFalse(token.isSuggested)
    }

    /** The first size fixes the space the rest of the chain is measured in, e.g. `size(100.dp).size(60.dp)`. */
    @ParameterizedTest(name = "{0} -> {1}dp x {2}dp")
    @CsvSource(
        delimiter = ';',
        value = [
            "width(100.dp).height(50.dp).size(60.dp); 100; 50",
            "size(100.dp).size(60.dp); 100; 100",
            "size(100.dp).fillMaxSize(); 100; 100",
            "size(100.dp).width(60.dp); 100; 100",
            "size(100.dp).fillMaxRowHeight(); 100; 100",
            "requiredSize(100.dp).size(60.dp); 100; 100"
        ]
    )
    fun `keeps the first size in a chain`(chain: String, widthDp: Float, heightDp: Float, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val values = parseChain(psi, tempDir, chain)

        assertEquals(
            listOf(SizingRule.FIXED(widthDp), SizingRule.FIXED(heightDp)),
            listOf(values.horizontalSizing.knownValue(), values.verticalSizing.knownValue())
        )
    }

    /** `fillMaxSize()` also fixes the size, so a smaller size after it has no effect. */
    @Test
    fun `keeps a fill before a fixed size`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val values = parseChain(psi, tempDir, "fillMaxWidth().width(60.dp)")

        assertEquals(SizingRule.FILL(IrValue.Known(1f)), values.horizontalSizing.knownValue())
    }

    /** A later size counts when it ignores the size before it, or when nothing before it fixed the size. */
    @ParameterizedTest(name = "{0} -> 60dp")
    @ValueSource(
        strings = [
            "size(100.dp).requiredSize(60.dp)",
            "size(100.dp).requiredWidth(60.dp).requiredHeight(60.dp)",
            "wrapContentSize().size(60.dp)",
            "sizeIn(minWidth = 20.dp, minHeight = 20.dp).size(60.dp)"
        ]
    )
    fun `uses a later size that can still change the element`(chain: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val values = parseChain(psi, tempDir, chain)

        assertEquals(
            listOf(SizingRule.FIXED(60f), SizingRule.FIXED(60f)),
            listOf(values.horizontalSizing.knownValue(), values.verticalSizing.knownValue())
        )
    }

    /** A `Box` decides the size of a child with `matchParentSize()`, whatever size the chain sets. */
    @ParameterizedTest
    @ValueSource(strings = ["size(60.dp).matchParentSize()", "matchParentSize().size(60.dp)"])
    fun `lets matchParentSize replace any size`(chain: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val values = parseChain(psi, tempDir, chain)

        val fill = SizingRule.FILL(IrValue.Known(1f))
        assertEquals(listOf<SizingRule?>(fill, fill), listOf(values.horizontalSizing.knownValue(), values.verticalSizing.knownValue()))
    }

    /** The first size counts although it cannot be read, so the second one is not used instead. */
    @Test
    fun `does not replace a first size that cannot be read`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val values = parseChain(psi, tempDir, "width(measured()).width(60.dp)")

        assertIs<IrValue.Unknown>(assertIs<SizingRule.FIXED>(values.horizontalSizing.knownValue()).measure)
    }

    /** Parses `Box(modifier = Modifier.<chain>)`. */
    private fun parseChain(psi: PsiTestEnvironment, tempDir: Path, chain: String): ModifierValues {
        val call = parseFirstCall(psi, tempDir, """
            package test
            import androidx.compose.foundation.layout.*
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(modifier = Modifier.$chain)
            }
        """)
        return ComposeModifierParser.parse(call, TEST_MATERIAL3)
    }

    /**
     * Checks that the modifier parser detects offset modifier safely without crash.
     */
    @Test
    fun `detects offset modifier safely without crash`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.offset
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier
                        .offset(x = 10.dp, y = 20.dp)
                        .padding(16.dp)
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(PaddingValues.all(16f), values.padding)
    }

    /**
     * Checks that the modifier parser extracts modifier from positional argument across naming conventions and fallback mechanisms.
     */
    @ParameterizedTest(name = "extracts padding from positional modifier: {0}")
    @CsvSource(
        delimiter = ';',
        value = [
            "modifier.padding(24.dp); 24.0",
            "boxModifier.padding(12.dp); 12.0",
            "customModifier.padding(16.dp); 16.0",
            "m.padding(8.dp); 8.0",
            "Modifier.myCustomExtension().padding(10.dp); 10.0"
        ]
    )
    fun `extracts modifier from positional argument across naming conventions and fallback mechanisms`(
        modifierExpression: String,
        expectedPaddingDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen(
                modifier: Modifier = Modifier,
                boxModifier: Modifier = Modifier,
                customModifier: Modifier = Modifier,
                m: Modifier = Modifier
            ) {
                Box($modifierExpression)
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(expectedPaddingDp, values.padding.topDp)
        if (modifierExpression.contains("myCustomExtension")) {
            assertTrue(values.padding.effectiveDp(PaddingEdge.TOP) is IrValue.Unknown)
        } else {
            assertEquals(IrValue.Known(expectedPaddingDp), values.padding.effectiveDp(PaddingEdge.TOP))
        }
    }

    /**
     * Parses [sourceCode] and returns the first call in the body of its first function.
     */
    private fun parseFirstCall(
        psi: PsiTestEnvironment,
        tempDir: Path,
        sourceCode: String
    ): KtCallExpression {
        val parsed = psi.createAndParse(tempDir, "ModifierTest.kt", sourceCode)
        val function = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>().first()
        val body = function.bodyBlockExpression ?: error("Missing body block")
        val statement = body.statements.first()
        return PsiExpressionUtils.extractCallExpression(statement) ?: error("Expected call expression")
    }

    /**
     * Checks that the modifier parser extracts padding when PaddingValues constructor is passed directly to Modifier padding.
     */
    @Test
    fun `extracts padding when PaddingValues constructor is passed directly to Modifier padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier.padding(
                        PaddingValues(start = 8.dp, top = 4.dp, end = 16.dp, bottom = 20.dp)
                    )
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(
            PaddingValues(startDp = 8f, topDp = 4f, endDp = 16f, bottomDp = 20f),
            values.padding
        )
    }

    /**
     * Checks that the modifier parser keeps forwarded scaffold padding unknown.
     */
    @ParameterizedTest(name = "keeps the {0} inset unknown")
    @ValueSource(strings = ["padding", "innerPadding", "contentPadding"])
    fun `keeps forwarded scaffold padding unknown`(
        insetName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.padding($insetName))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertTrue(values.padding.effectiveDp(PaddingEdge.TOP) is IrValue.Unknown)
    }

    /**
     * Checks that the modifier parser evaluates binary arithmetic expressions on dp literals in padding.
     */
    @Test
    fun `evaluates binary arithmetic expressions on dp literals in padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier.padding(
                        start = 16.dp + 8.dp,
                        top = 24.dp - 4.dp,
                        end = 8.dp * 2,
                        bottom = 10.dp
                    )
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(
            PaddingValues(startDp = 24f, topDp = 20f, endDp = 16f, bottomDp = 10f),
            values.padding
        )
    }

    /**
     * Checks that the modifier parser resolves local val declarations for dimensions and base modifier chains.
     */
    @Test
    fun `resolves local val declarations for dimensions and base modifier chains`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val (call, decls) = parseCallWithDeclarations(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                val horizontalPadding = 16.dp
                val base = Modifier.fillMaxWidth()
                Box(modifier = base.padding(horizontal = horizontalPadding, vertical = 8.dp))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3, decls)
        assertEquals(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 8f), values.padding)
        assertEquals(SizingRule.FILL(fraction = IrValue.Known(1f)), values.horizontalSizing.knownValue())
    }

    /**
     * Checks that the modifier parser extracts symmetric token padding into start and end or top and bottom edges.
     */
    @ParameterizedTest(name = "extracts symmetric token padding from {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "vertical = LifeTogetherTokens.spacing.xLarge   | TOP    | BOTTOM | xLarge | 32.0",
            "horizontal = LifeTogetherTokens.spacing.small  | START  | END    | small  | 8.0"
        ]
    )
    fun `extracts symmetric token padding into corresponding edge contributions`(
        paddingParam: String,
        firstEdge: PaddingEdge,
        secondEdge: PaddingEdge,
        expectedTokenName: String,
        expectedSuggestedDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(modifier = Modifier.padding($paddingParam))
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        val firstToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(firstEdge).single().knownValue())
        val secondToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(secondEdge).single().knownValue())

        assertEquals(expectedTokenName, firstToken.name)
        assertEquals(expectedSuggestedDp, firstToken.suggestedDp)
        assertEquals(expectedTokenName, secondToken.name)
        assertEquals(expectedSuggestedDp, secondToken.suggestedDp)
    }

    /**
     * Checks that chained directional padding calls preserve independent tokens and subtotals across edges.
     */
    @Test
    fun `preserves tokens and subtotals across chained directional padding calls`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            fun TestScreen() {
                Box(
                    modifier = Modifier
                        .padding(horizontal = Spacing.small)
                        .padding(top = Spacing.medium)
                        .padding(top = 4.dp)
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        assertEquals(4f, values.padding.topDp)
        assertEquals(0f, values.padding.startDp)
        assertEquals(0f, values.padding.endDp)
        assertEquals(0f, values.padding.bottomDp)

        val topToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.TOP).single().knownValue())
        assertEquals("medium", topToken.name)

        val startToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.START).single().knownValue())
        assertEquals("small", startToken.name)

        val endToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.END).single().knownValue())
        assertEquals("small", endToken.name)
    }

    /**
     * Checks that PaddingValues constructor with token arguments extracts directional edge contributions.
     */
    @Test
    fun `extracts directional edge contributions from PaddingValues constructor with tokens`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = parseFirstCall(
            psi,
            tempDir,
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier

            fun TestScreen() {
                Box(
                    modifier = Modifier.padding(
                        PaddingValues(bottom = LifeTogetherTokens.spacing.bottomInsetMedium)
                    )
                )
            }
            """
        )

        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)
        val bottomToken = assertIs<DimensionValue.TokenRef>(
            values.padding.contributions.getValue(PaddingEdge.BOTTOM).single().knownValue())
        assertEquals("bottomInsetMedium", bottomToken.name)
    }

    /**
     * Checks that aspectRatio is extracted and statically derives a fixed vertical dimension
     * when a fixed horizontal dimension is provided.
     */
    @Test
    fun `extracts aspectRatio and derives fixed vertical dimension when width is fixed`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "CoverScreen.kt", """
            @Composable
            fun CoverScreen() {
                Box(
                    modifier = Modifier
                        .width(100.dp)
                        .aspectRatio(2f / 3f)
                )
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FIXED(100f)), root.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(150f)), root.constraints.vertical)
        val ratio = assertIs<IrValue.Known<*>>(root.constraints.aspectRatio)
        assertEquals(2f / 3f, ratio.value as Float, 0.0001f)
    }

    /**
     * Checks that aspectRatio derives a fixed horizontal dimension when height is fixed
     * and matchHeightConstraintsFirst is set to true.
     */
    @Test
    fun `derives fixed horizontal dimension when height is fixed and matchHeightConstraintsFirst is true`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "CoverScreen.kt", """
            @Composable
            fun CoverScreen() {
                Box(
                    modifier = Modifier
                        .height(150.dp)
                        .aspectRatio(2f / 3f, matchHeightConstraintsFirst = true)
                )
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FIXED(100f)), root.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(150f)), root.constraints.vertical)
        val ratio = assertIs<IrValue.Known<*>>(root.constraints.aspectRatio)
        assertEquals(2f / 3f, ratio.value as Float, 0.0001f)
    }

    /**
     * Checks that adaptive sizing like fillMaxWidth preserves its rule and records aspectRatio
     * without attempting to derive a fixed opposite dimension.
     */
    @Test
    fun `preserves adaptive width and records aspectRatio without deriving fixed height`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "AdaptiveScreen.kt", """
            @Composable
            fun AdaptiveScreen() {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                )
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.horizontal)
        assertEquals(IrValue.Absent, root.constraints.vertical)
        val ratio = assertIs<IrValue.Known<*>>(root.constraints.aspectRatio)
        assertEquals(16f / 9f, ratio.value as Float, 0.0001f)
    }

    /**
     * Checks that an unreadable aspect ratio argument does not invalidate valid width constraints
     * and records an unknown aspectRatio value.
     */
    @Test
    fun `handles unreadable aspect ratio argument safely without invalidating known width`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "DynamicScreen.kt", """
            @Composable
            fun DynamicScreen() {
                Box(
                    modifier = Modifier
                        .width(100.dp)
                        .aspectRatio(getDynamicRatio())
                )
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FIXED(100f)), root.constraints.horizontal)
        assertEquals(IrValue.Absent, root.constraints.vertical)
        assertIs<IrValue.Unknown>(root.constraints.aspectRatio)
    }

    /**
     * Checks that standard window insets (imePadding) and scroll modifiers (verticalScroll)
     * are treated as layout-neutral without invalidating sizing constraints or polluting padding.
     */
    @Test
    fun `preserves fillMaxSize and design padding across imePadding and verticalScroll`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "ScrollScreen.kt", """
            @Composable
            fun ScrollScreen() {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                ) {
                    Box(modifier = Modifier.size(10.dp))
                }
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.vertical)
        assertEquals(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 16f), (root as ContainerNode).padding.knownValue())
    }

    /**
     * Checks that standard window insets, scroll, interaction, callback, shadow and transition
     * modifiers do not trigger unreadable modifier chains when paired with sizing rules.
     */
    @ParameterizedTest(name = "recognizes {0} as layout-neutral modifier")
    @ValueSource(strings = [
        "imePadding()",
        "systemBarsPadding()",
        "navigationBarsPadding()",
        "statusBarsPadding()",
        "safeDrawingPadding()",
        "consumeWindowInsets(PaddingValues(0.dp))",
        "verticalScroll(rememberScrollState())",
        "horizontalScroll(rememberScrollState())",
        "scrollable(rememberScrollableState { 0f }, Orientation.Vertical)",
        "focusable()",
        "pointerInput(Unit) {}",
        "selectableGroup()",
        "clearAndSetSemantics {}",
        "graphicsLayer { alpha = 0.5f }",
        "rotate(45f)",
        "scale(1.2f)",
        "drawBehind {}",
        "drawWithCache { onDrawBehind {} }",
        "drawWithContent { drawContent() }",
        "blur(4.dp)",
        "onFocusChanged {}",
        "animateContentSize()",
        "hoverable(interactionSource)",
        "indication(interactionSource, ripple())",
        "draggable(dragState, Orientation.Horizontal)",
        "anchoredDraggable(anchoredState, Orientation.Horizontal)",
        "transformable(transformState)",
        "nestedScroll(scrollBehavior.nestedScrollConnection)",
        "pullToRefresh(isRefreshing = false, state = refreshState) {}",
        "onKeyEvent { false }",
        "onPreviewKeyEvent { false }",
        "focusProperties { canFocus = false }",
        "bringIntoViewRequester(requester)",
        "progressSemantics(0.5f)",
        "onSizeChanged {}",
        "onGloballyPositioned {}",
        "onPlaced {}",
        "layoutId(\"title\")",
        "keepScreenOn()",
        "dropShadow(CircleShape, Shadow(4.dp))",
        "innerShadow(CircleShape, Shadow(4.dp))",
        "animateItem()",
        "animateItemPlacement()",
        "animateEnterExit()",
        "sharedElement(contentState, visibilityScope)",
        "sharedBounds(contentState, visibilityScope)"
    ])
    fun `recognizes standard modifiers that keep the layout as layout neutral`(
        modifierCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "NeutralModifierScreen.kt", """
            @Composable
            fun NeutralModifierScreen() {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .$modifierCall
                )
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.horizontal)
        assertEquals(IrValue.Absent, root.constraints.vertical)
    }

    /**
     * Checks that composable helper functions with modifier parameters (modifier: Modifier = Modifier)
     * preserve their internal styling, corner radius, and padding without being marked as unreadable.
     */
    @Test
    fun `preserves internal component modifiers when receiver is a modifier parameter`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "BadgeScreen.kt", """
            @Composable
            fun BadgeScreen() {
                InfoBadge(label = "Fiction")
            }

            @Composable
            private fun InfoBadge(label: String, modifier: Modifier = Modifier) {
                Box(
                    modifier = modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Red)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(label)
                }
            }
        """)

        val box = root as ContainerNode
        assertEquals(IrValue.Known(CornerRadius.all(999f)), box.style.cornerRadius)
        assertEquals(IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000"))), box.style.background)
        assertEquals(PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 3f), box.padding.knownValue())
    }

    /**
     * Checks that a function that passes through its modifier parameter directly does not produce an unreadable chain.
     */
    @Test
    fun `does not mark bare modifier parameter as unreadable`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "PassThroughScreen.kt", """
            @Composable
            fun PassThroughScreen() {
                Wrapper(modifier = Modifier.fillMaxWidth())
            }

            @Composable
            private fun Wrapper(modifier: Modifier = Modifier) {
                Box(modifier = modifier)
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.horizontal)
    }

    /**
     * Checks that custom parameter names typed as Modifier are recognized as valid modifier receivers.
     */
    @Test
    fun `recognizes custom parameter name typed as Modifier as valid receiver`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "CustomParamScreen.kt", """
            @Composable
            fun CustomParamScreen() {
                CustomBadge()
            }

            @Composable
            private fun CustomBadge(badgeModifier: Modifier = Modifier) {
                Box(modifier = badgeModifier.fillMaxWidth())
            }
        """)

        assertEquals(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))), root.constraints.horizontal)
    }

    /**
     * Checks that declared sizing constraints and padding are preserved when conditional modifier
     * branches (.then(if (...) ... else ...)) consist exclusively of layout-neutral modifiers.
     */
    @ParameterizedTest
    @ValueSource(strings = [
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.clickable { } else Modifier)",
        "Modifier.fillMaxWidth().then(if (isEditing) { Modifier.clickable { } } else { Modifier })",
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.testTag(\"edit\") else Modifier)",
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.semantics { } else Modifier)",
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.nestedScroll(connection) else Modifier)",
        "Modifier.fillMaxWidth().then(if (c1) Modifier.clickable { } else if (c2) Modifier.testTag(\"t\") else Modifier)",
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.clickable { }.testTag(\"btn\") else Modifier)"
    ])
    fun `preserves declared width when conditional modifier branches are layout-neutral`(
        modifier: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "ConditionalModifierScreen.kt", """
            @Composable
            fun ConditionalModifierScreen(isEditing: Boolean, c1: Boolean, c2: Boolean) {
                Box(modifier = $modifier)
            }
        """)

        val container = assertIs<ContainerNode>(root)
        assertEquals(
            IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))),
            container.constraints.horizontal
        )
        assertEquals(IrValue.Known(PaddingValues()), container.padding)
    }

    /**
     * Checks that layout-neutral conditional modifiers assigned to a local variable preserve sizing rules.
     */
    @Test
    fun `preserves declared width when conditional modifier is referenced via local variable`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "LocalConditionalModifierScreen.kt", """
            @Composable
            fun LocalConditionalModifierScreen(isEditing: Boolean) {
                val clickModifier = if (isEditing) {
                    Modifier.clickable { }
                } else {
                    Modifier
                }
                Box(modifier = Modifier.fillMaxWidth().then(clickModifier))
            }
        """)

        val container = assertIs<ContainerNode>(root)
        assertEquals(
            IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))),
            container.constraints.horizontal
        )
        assertEquals(IrValue.Known(PaddingValues()), container.padding)
    }

    /**
     * Checks that a branch that cannot be read marks the whole chain as unreadable.
     */
    @ParameterizedTest
    @ValueSource(strings = [
        "Modifier.fillMaxWidth().then(if (isEditing) getUnknownModifier() else Modifier)",
        "Modifier.fillMaxWidth().then(if (isEditing) Modifier.unknownModifier() else Modifier.padding(8.dp))",
        "Modifier.fillMaxWidth().then(when { isEditing -> Modifier.unknownModifier(); else -> Modifier })"
    ])
    fun `marks sizing as unreadable when a conditional modifier branch cannot be read`(
        modifier: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "UnreadableConditionalScreen.kt", """
            @Composable
            fun UnreadableConditionalScreen(isEditing: Boolean) {
                Box(modifier = $modifier)
            }
        """)

        assertEquals(
            IrValue.Unknown("Modifier chain could not be fully read"),
            root.constraints.horizontal
        )
    }

    /**
     * Checks that an incomplete conditional modifier without an else branch is treated as unreadable.
     */
    @Test
    fun `marks sizing as unreadable when conditional modifier lacks else branch`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "MissingElseScreen.kt", """
            @Composable
            fun MissingElseScreen(isEditing: Boolean) {
                Box(modifier = Modifier.fillMaxWidth().then(if (isEditing) Modifier.clickable { }))
            }
        """)

        assertEquals(
            IrValue.Unknown("Modifier chain could not be fully read"),
            root.constraints.horizontal
        )
    }

    /**
     * Checks that `Modifier.offset` and `Modifier.absoluteOffset` extract static coordinate values
     * including named/positional arguments, default zero axes, negative values, and chained accumulation.
     */
    @ParameterizedTest(name = "{0} -> x={1}dp, y={2}dp")
    @CsvSource(
        delimiter = '|',
        value = [
            "Modifier.offset(x = 12.dp, y = (-4).dp) | 12.0 | -4.0",
            "Modifier.offset(x = 12.dp, y = -4.dp) | 12.0 | -4.0",
            "Modifier.offset(8.dp, 16.dp) | 8.0 | 16.0",
            "Modifier.offset(x = 10.dp) | 10.0 | 0.0",
            "Modifier.offset(y = 6.dp) | 0.0 | 6.0",
            "Modifier.absoluteOffset(x = 4.dp, y = 2.dp) | 4.0 | 2.0",
            "Modifier.offset(x = 4.dp).offset(x = 6.dp, y = (-2).dp) | 10.0 | -2.0"
        ]
    )
    fun `extracts static coordinate offsets from offset and absoluteOffset modifiers`(
        modifierCode: String,
        expectedX: Float,
        expectedY: Float,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = $modifierCode)")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        assertEquals(
            IrValue.Known(
                LayoutOffset(
                    x = IrValue.Known(DimensionValue.Literal(expectedX)),
                    y = IrValue.Known(DimensionValue.Literal(expectedY))
                )
            ),
            values.offset
        )
    }

    /**
     * Checks that dynamic lambda overloads of `Modifier.offset` are distinguished from hardcoded dp offsets
     * via an explicit [IrValue.Unknown] reason.
     */
    @ParameterizedTest(name = "{0} produces Unknown dynamic lambda offset")
    @ValueSource(
        strings = [
            "Modifier.offset { IntOffset(10, 20) }",
            "Modifier.offset(offset = { IntOffset(x, y) })",
            "Modifier.offset(offset = dynamicOffset)",
            "Modifier.absoluteOffset { IntOffset(0, 8) }"
        ]
    )
    fun `marks lambda offset overloads as Unknown dynamic lambda offset`(
        modifierCode: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = $modifierCode)")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        assertEquals(IrValue.Unknown("Dynamic lambda offset"), values.offset)
    }

    /**
     * Checks that `Modifier.offset` preserves unresolved dimension tokens with their suggestedDp approximation
     * and marks unreadable expressions as Unknown without dropping the sibling axis.
     */
    @Test
    fun `preserves token and unknown axes independently on Modifier offset`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = Modifier.offset(x = Spacing.medium, y = computeY()))")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        val offset = assertIs<LayoutOffset>(values.offset.knownValue())
        val xToken = assertIs<DimensionValue.TokenRef>(offset.x.knownValue())
        assertEquals("medium", xToken.name)
        assertEquals(16f, xToken.suggestedDp)
        assertEquals(IrValue.Unknown("Offset value could not be read"), offset.y)
    }

    /**
     * Checks that `Modifier.align(...)` sets `hasSelfAlignment = true` so `RedundantBoxFlatteningPass`
     * preserves intentional alignment wrappers without warning.
     */
    @Test
    fun `marks hasSelfAlignment true when Modifier align is present`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(modifier = Modifier.align(Alignment.CenterEnd)) {}")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        assertTrue(values.hasSelfAlignment)
        val applied = values.applyTo(ContainerNode(direction = IrValue.Known(LayoutDirection.STACK)))
        assertTrue(applied.constraints.hasSelfAlignment)
    }

    /** An alignment on one axis is kept. In a `Box` the alignment has two axes, and a runtime value has no known place. */
    @ParameterizedTest(name = "align({0}) -> {1}")
    @CsvSource(
        "Alignment.End, END", "Alignment.CenterHorizontally, CENTER", "Alignment.Top, START", "Alignment.Bottom, END",
        "Alignment.CenterEnd, ", "alignment, "
    )
    fun `keeps the place of a one-axis align`(argument: String, place: CounterAlignment?, psi: PsiTestEnvironment) {
        val call = psi.parseCall("Row(modifier = Modifier.align($argument)) {}")

        assertEquals(place, ComposeModifierParser.parse(call, TEST_MATERIAL3).selfAlignment.knownValue())
    }

    /** `IntrinsicSize` takes the size from the content. */
    @ParameterizedTest(name = "Modifier.{0}")
    @ValueSource(strings = ["height(IntrinsicSize.Min)", "height(IntrinsicSize.Max)", "requiredHeight(height = IntrinsicSize.Min)"])
    fun `reads an intrinsic height as HUG`(modifier: String, psi: PsiTestEnvironment) {
        val call = psi.parseCall("Row(modifier = Modifier.$modifier) {}")

        assertEquals(IrValue.Known(SizingRule.HUG), ComposeModifierParser.parse(call, TEST_MATERIAL3).verticalSizing)
    }

    /** `IntrinsicSize` on the width hugs the width and leaves the height unset. */
    @Test
    fun `reads an intrinsic width as HUG`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Row(modifier = Modifier.width(IntrinsicSize.Max)) {}"), TEST_MATERIAL3)

        assertEquals(IrValue.Known(SizingRule.HUG) to IrValue.Absent, values.horizontalSizing to values.verticalSizing)
    }

    /**
     * Parses [sourceCode] and returns the first call in the first function together with the
     * local `val` declarations of that function, keyed by name.
     */
    private fun parseCallWithDeclarations(
        psi: PsiTestEnvironment,
        tempDir: Path,
        sourceCode: String
    ): Pair<KtCallExpression, Map<String, KtExpression>> {
        val parsed = psi.createAndParse(tempDir, "ModifierDeclTest.kt", sourceCode)
        val function = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>().first()
        val body = function.bodyBlockExpression ?: error("Missing body block")
        val decls = body.statements.filterIsInstance<KtProperty>().mapNotNull { prop ->
            val name = prop.name ?: return@mapNotNull null
            val init = prop.initializer ?: return@mapNotNull null
            name to init
        }.toMap()
        val call = body.statements.firstNotNullOf { PsiExpressionUtils.extractCallExpression(it) }
        return call to decls
    }

    /**
     * `widthIn`, `sizeIn` and `defaultMinSize` keep the size following the content and store the
     * width bounds they give.
     */
    @ParameterizedTest(name = "Modifier.{0} -> min={1}, max={2}")
    @CsvSource(
        "'widthIn(max = 80.dp)', , 80",
        "'widthIn(112.dp, 280.dp)', 112, 280",
        "'sizeIn(minWidth = 112.dp, maxWidth = 280.dp)', 112, 280",
        "'defaultMinSize(minWidth = 64.dp)', 64, "
    )
    fun `reads width bounds as a hugging width`(modifier: String, min: Float?, max: Float?, psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.$modifier)"), TEST_MATERIAL3)

        assertEquals(
            Triple(SizingRule.HUG, min, max),
            Triple(
                values.horizontalSizing.knownValue(),
                values.minWidth.knownValue()?.valueDp?.knownValue(),
                values.maxWidth.knownValue()?.valueDp?.knownValue()
            )
        )
    }

    /** `sizeIn` also gives height bounds, e.g. `sizeIn(minHeight = 48.dp, maxHeight = 96.dp)`. */
    @Test
    fun `reads sizeIn height bounds`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.sizeIn(minHeight = 48.dp, maxHeight = 96.dp))"), TEST_MATERIAL3)

        assertEquals(48f to 96f, values.minHeight.knownValue()?.valueDp?.knownValue() to values.maxHeight.knownValue()?.valueDp?.knownValue())
    }

    /** `windowInsetsTopHeight` makes only the height unknown, so the width stays readable. */
    @Test
    fun `keeps the width readable next to a window insets height`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(
            psi.parseCall("Box(modifier = Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars))")
        , TEST_MATERIAL3)

        assertEquals(
            SizingRule.FILL(fraction = IrValue.Known(1f)) to true,
            values.horizontalSizing.knownValue() to (values.verticalSizing is IrValue.Unknown)
        )
    }

    /** Some modifiers decide one size at runtime, so only that size is unknown, also when a size follows. */
    @ParameterizedTest(name = "{0}: width known={1}, height known={2}")
    @CsvSource(
        "fillMaxRowHeight(), true, false",
        "exposedDropdownSize(), false, true",
        "paddingFromBaseline(top = 24.dp), true, false"
    )
    fun `makes only the size a modifier decides at runtime unknown`(
        modifier: String,
        widthKnown: Boolean,
        heightKnown: Boolean,
        psi: PsiTestEnvironment
    ) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.$modifier.size(40.dp))"), TEST_MATERIAL3)

        assertEquals(
            widthKnown to heightKnown,
            (values.horizontalSizing is IrValue.Known) to (values.verticalSizing is IrValue.Known)
        )
    }

    /** `paddingFromBaseline` is measured from the text, so the top and bottom padding are unknown and the sides are not. */
    @Test
    fun `makes only the vertical padding unknown for paddingFromBaseline`(psi: PsiTestEnvironment) {
        val padding = ComposeModifierParser.parse(
            psi.parseCall("Text(\"A\", modifier = Modifier.padding(horizontal = 8.dp).paddingFromBaseline(top = 24.dp))"), TEST_MATERIAL3
        ).padding

        assertEquals(
            listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM),
            PaddingEdge.entries.filter { padding.effectiveDp(it) is IrValue.Unknown }
        )
    }

    /** `alignByBaseline` places the element itself, like `align`. */
    @Test
    fun `reads alignByBaseline as the element's own alignment`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Text(\"A\", modifier = Modifier.alignByBaseline())"), TEST_MATERIAL3)

        assertTrue(values.hasSelfAlignment)
    }

    /** Content inside a marquee can be wider than the element, so only a `fillMaxWidth()` after it is unknown. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "fillMaxWidth().basicMarquee(), true",
        "basicMarquee().fillMaxWidth(), false",
        "basicMarquee().fillMaxSize(), false"
    )
    fun `reads a filled width only when it is written before basicMarquee`(modifier: String, known: Boolean, psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Text(\"A\", modifier = Modifier.$modifier)"), TEST_MATERIAL3)

        assertEquals(known, values.horizontalSizing is IrValue.Known)
    }

    /** A painted picture can give the element its own size, so only a size written in the code is known. */
    @ParameterizedTest(name = "{0}: width known={1}, height known={2}")
    @CsvSource(
        "paint(painter), false, false",
        "fillMaxWidth().paint(painter), true, false",
        "paint(painter).size(40.dp), true, true"
    )
    fun `keeps the sizes written next to paint`(modifier: String, widthKnown: Boolean, heightKnown: Boolean, psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.$modifier)"), TEST_MATERIAL3)

        assertEquals(
            widthKnown to heightKnown,
            (values.horizontalSizing is IrValue.Known) to (values.verticalSizing is IrValue.Known)
        )
    }

    /** `paint` draws a picture that is not read, so the background is unknown and the container is marked. */
    @Test
    fun `marks a painted container as possibly drawing a picture`(psi: PsiTestEnvironment) {
        val values = ComposeModifierParser.parse(psi.parseCall("Box(modifier = Modifier.paint(painter))"), TEST_MATERIAL3)

        assertEquals(true to true, (values.background is IrValue.Unknown) to values.mayDrawPicture)
    }

    /**
     * Each finding can point at the line of the modifier or argument that sets the value, even when
     * the call spans several lines.
     */
    @ParameterizedTest(name = "{0} is located on line {1}")
    @CsvSource("padding, 6", "height, 7", "width, 5", "spacing, 9")
    fun `records the line of each modifier in a multi-line call`(property: String, expectedLine: Int, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "LocatedScreen.kt", """
                @Composable
                fun LocatedScreen() {
                    Column(
                        modifier = Modifier
                            .width(200.dp)
                            .padding(top = 8.dp)
                            .height(40.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp)
                    ) {}
                }
            """)
        )

        val location = when (property) {
            "padding" -> root.paddingLocations[PaddingEdge.TOP]?.singleOrNull()
            "height" -> root.constraints.heightLocation
            "width" -> root.constraints.widthLocation
            else -> root.spacingLocations.singleOrNull()
        }

        assertEquals(expectedLine, location?.line)
    }

    /**
     * Verifies that a direct `drawBehind { drawImage(...) }` modifier prepends an image leaf with
     * unknown size behind the container's children without flagging an unreadable modifier.
     */
    @Test
    fun `extracts image leaf from direct drawBehind drawImage modifier`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "BackdropScreen.kt",
                """
                package test
                import androidx.compose.foundation.layout.Box
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.draw.drawBehind

                @Composable
                fun BackdropScreen() {
                    Box(modifier = Modifier.drawBehind { drawImage(image = bitmap) }) {
                        Text("Title")
                    }
                }
                """
            )
        )

        assertFalse(root.hasUnreadModifier)
        assertEquals(2, root.children.size)
        val image = assertIs<LeafNode>(root.children.first())
        assertEquals(LeafKind.IMAGE, image.kind)
        assertTrue(image.isFreeDrawing)
        assertIs<IrValue.Unknown>(image.constraints.horizontal)
        assertIs<IrValue.Unknown>(image.constraints.vertical)
    }

    /**
     * Verifies that an imported project `Modifier` extension returning `drawBehind { drawImage(...) }`
     * prepends an image leaf behind the container's children without flagging an unreadable modifier.
     */
    @Test
    fun `extracts image leaf from imported project drawBehind modifier extension`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("settings.gradle.kts"), """include(":feature", ":core")""")
        val coreDir = Files.createDirectories(tempDir.resolve("core/src/main/kotlin/com/example/core"))
        Files.writeString(tempDir.resolve("core/build.gradle.kts"), "// core")
        Files.writeString(
            coreDir.resolve("Backdrop.kt"),
            """
            package com.example.core
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.draw.drawBehind

            @Composable
            fun Modifier.backdropLayer(resId: Int): Modifier {
                val bitmap = load(resId)
                return drawBehind {
                    drawImage(image = bitmap)
                }
            }
            """.trimIndent()
        )
        val featureDir = Files.createDirectories(tempDir.resolve("feature/src/main/kotlin/com/example/feature"))
        Files.writeString(tempDir.resolve("feature/build.gradle.kts"), "// feature")

        val parsed = psi.createAndParse(
            featureDir,
            "DiscoverScreen.kt",
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Box
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import com.example.core.backdropLayer

            @Composable
            fun DiscoverScreen() {
                Box(modifier = Modifier.backdropLayer(1)) {
                    Text("Bikes")
                }
            }
            """
        )
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        val root = assertIs<ContainerNode>(
            transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3)
        )

        assertFalse(root.hasUnreadModifier)
        assertEquals(2, root.children.size)
        val image = assertIs<LeafNode>(root.children.first())
        assertEquals(LeafKind.IMAGE, image.kind)
        assertEquals(10, image.sourceLocation?.line)
    }

    /**
     * Verifies that an unrecognized project `Modifier` extension still marks `hasUnreadModifier`
     * and does not emit a backdrop image leaf.
     */
    @Test
    fun `keeps hasUnreadModifier for unrecognized project modifier extension`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "CustomModifierScreen.kt",
                """
                package test
                import androidx.compose.foundation.layout.Box
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.ui.Modifier

                fun Modifier.unknownEffect(): Modifier = this

                @Composable
                fun CustomModifierScreen() {
                    Box(modifier = Modifier.unknownEffect()) {
                        Text("Title")
                    }
                }
                """
            )
        )

        assertTrue(root.hasUnreadModifier)
        assertEquals(1, root.children.size)
    }

    /**
     * Verifies that `Modifier.constrainAs` preserves padding and explicit sizes when the constraint
     * block only links edges, and marks width unknown when the block assigns `width = ...`.
     */
    @Test
    fun `keeps chain readable for constrainAs and marks constraint-driven axes unknown`(
        psi: PsiTestEnvironment
    ) {
        val linkedCall = psi.parseCall(
            "Box(Modifier.constrainAs(title) { top.linkTo(parent.top) }.width(100.dp).padding(8.dp)) {}"
        )
        val linked = ComposeModifierParser.parse(linkedCall, TEST_MATERIAL3)
        assertEquals(IrValue.Known(SizingRule.FIXED(100f)), linked.horizontalSizing)
        assertEquals(PaddingValues(8f, 8f, 8f, 8f), linked.padding)
        assertTrue(linked.hasSelfAlignment)

        val sizedCall = psi.parseCall(
            "Box(Modifier.constrainAs(title) { width = Dimension.fillToConstraints }.padding(8.dp)) {}"
        )
        val sized = ComposeModifierParser.parse(sizedCall, TEST_MATERIAL3)
        assertIs<IrValue.Unknown>(sized.horizontalSizing)
        assertEquals(PaddingValues(8f, 8f, 8f, 8f), sized.padding)
    }

    /**
     * Verifies that Reorderable gesture modifiers (`longPressDraggableHandle`, `draggableHandle`)
     * do not invalidate the layout size or padding of the modifier chain.
     */
    @ParameterizedTest(name = "{0} keeps modifier chain readable")
    @ValueSource(strings = ["longPressDraggableHandle()", "draggableHandle()"])
    fun `treats Reorderable drag handle modifiers as layout-neutral`(
        modifierCall: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Box(Modifier.$modifierCall.width(60.dp).padding(4.dp)) {}")
        val values = ComposeModifierParser.parse(call, TEST_MATERIAL3)

        assertEquals(IrValue.Known(SizingRule.FIXED(60f)), values.horizontalSizing)
        assertEquals(PaddingValues(4f, 4f, 4f, 4f), values.padding)
    }
}
