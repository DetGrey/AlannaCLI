package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.theme.ComposeTextStyle
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [TextHandler], verifying argument resolution and callee guards.
 */
@ExtendWith(PsiTestExtension::class)
class TextHandlerTest {

    private val handler = TextHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Verifies line-height override, inheritance and conservative handling of unsupported expressions.
     */
    @ParameterizedTest
    @CsvSource("lineHeight = 16.sp, 16", "lineHeight = TextUnit.Unspecified, 14", "lineHeight = 1.5.em,", "lineHeight = -2.sp,")
    fun `extracts known line heights from text and its style`(
        argument: String,
        expected: Float?,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Text(value, style = TextStyle(lineHeight = 14.sp), $argument)")

        val text = assertIs<TextNode>(handler.handle(call, dummyLocation, context()).single())

        assertEquals(expected?.let { IrValue.Known(it) } ?: IrValue.Absent, text.lineHeightSp)
    }

    /** Preserves both sizes when the choice is dynamic and selects the bound branch when known. */
    @ParameterizedTest
    @CsvSource("false, 11", "true, 10", "runtime,")
    fun `reads conditional text style sizes`(condition: String, expected: Float?, psi: PsiTestEnvironment) {
        val argument = psi.parseCall("argument($condition)").valueArguments.single().getArgumentExpression()
        val scope = context(boundParameters = mapOf("compact" to requireNotNull(argument)))
        val call = psi.parseCall("Text(value, style = if (compact) TextStyle(fontSize = 10.sp) else TextStyle(fontSize = 11.sp))")
        val text = assertIs<TextNode>(handler.handle(call, dummyLocation, scope).single())

        assertEquals(expected.knownOrUnknown("Font size could not be read") to if (expected == null) setOf(10f, 11f) else emptySet(),
            text.fontSizeSp to text.possibleFontSizesSp)
    }

    /** Reads known conditions and keeps complete alternatives for runtime font weights. */
    @ParameterizedTest
    @CsvSource("false, 400", "true, 700", "runtime,", "unreadable,")
    fun `extracts the reachable font weights for a conditional style`(
        condition: String,
        expectedWeight: Int?,
        psi: PsiTestEnvironment
    ) {
        val binding = psi.parseCall("argument($condition)").valueArguments.single().getArgumentExpression()
        val runtimeBranch = if (condition == "unreadable") "readWeight()" else "FontWeight.Bold"
        val call = psi.parseCall("Text(value, fontWeight = if (selected) $runtimeBranch else FontWeight.Normal)")
        val scope = context(boundParameters = mapOf("selected" to requireNotNull(binding)))
        val text = assertIs<TextNode>(handler.handle(call, dummyLocation, scope).single())
        val alternatives = if (condition == "runtime") setOf(400, 700) else emptySet()

        assertEquals(expectedWeight.knownOrUnknown("Font weight could not be read") to alternatives, text.fontWeight to text.possibleFontWeights)
    }

    /**
     * Checks that the handler extracts text preview and source kind.
     */
    @ParameterizedTest(name = "extracts text from {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(\"Hello Positional\") | Hello Positional | LITERAL",
            "Text(text = \"Hello Named\") | Hello Named | LITERAL",
            "Text(book.title) | book.title | EXPRESSION",
            "Text(book?.title ?: \"\") | book?.title | EXPRESSION",
            "Text(stringResource(R.string.action_cancel)) | R.string.action_cancel | RESOURCE_REFERENCE",
            "Text(stringResource(dynamicId)) | stringResource(dynamicId) | EXPRESSION",
            "Text() | '' | "
        ]
    )
    fun `extracts text preview and source kind`(
        callCode: String,
        expectedText: String,
        expectedKind: TextSourceKind?,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        assertEquals(expectedText to expectedKind, text.text to text.textSourceKind)
    }

    // Check which value wins and whether an unknown size still lets us keep a known weight.
    /**
     * Checks that the handler applies role and overrides independently to size and weight.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(saveChanges) | | | ",
            "Text(value, style = MaterialTheme.typography.bodyMedium) | bodyMedium | 14 | 400",
            "Text(value, style = MaterialTheme.typography.noSuchRole) | noSuchRole | | ",
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)) | bodyMedium | 14 | 700",
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold), fontSize = 18.sp) | bodyMedium | 18 | 700",
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontSize = getSize()), fontWeight = FontWeight.W600) | bodyMedium | | 600",
            "Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = resolveWeight()) | bodyMedium | 14 | ",
            "Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = null, fontSize = TextUnit.Unspecified) | bodyMedium | 14 | 400"
        ]
    )
    fun `applies role and overrides independently to size and weight`(
        callCode: String,
        role: String?,
        size: Float?,
        weight: Int?,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        assertEquals(Triple(role, size.knownOrUnknown("Font size could not be read"), weight.knownOrUnknown("Font weight could not be read")), Triple(text.typographyRole, text.fontSizeSp, text.fontWeight))
    }

    // Palette.primary and MaterialTheme.colorScheme.primary can point to different colors.
    /**
     * Checks that the handler resolves theme colors and preserves custom references without guessing hex.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary)) | primary | #FF1E293B",
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary), color = Palette.primary) | primary | ",
            "Text(value, color = Palette.accent) | accent | ",
            "Text(value, style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary), color = resolveColor()) | | "
        ]
    )
    fun `resolves theme colors and preserves custom references without guessing hex`(
        callCode: String,
        name: String?,
        hex: String?,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        assertEquals(name?.let { ColorValue.TokenRef(it, resolvedHex = hex.knownOrUnknown()) }.knownOrUnknown("Text color could not be read"), text.color)
    }

    /**
     * Checks that the handler records only declared and recognized line settings.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) | 1 | Ellipsis",
            "Text(url, maxLines = 2, overflow = TextOverflow.StartEllipsis) | 2 | StartEllipsis",
            "Text(title, maxLines = 0, overflow = calculateOverflow()) | | ",
            "Text(title) | | "
        ]
    )
    fun `records only declared and recognized line settings`(
        callCode: String,
        maxLines: Int?,
        overflow: TextOverflow?,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        val expected = if (callCode == "Text(title)") IrValue.Absent to IrValue.Absent
        else maxLines.knownOrUnknown("maxLines is not positive (0)") to overflow.knownOrUnknown("Text overflow could not be read")
        assertEquals(expected, text.maxLines to text.overflow)
    }

    /**
     * Checks that hardcoded `.dp` font sizes (including `.dp.toSp()`, `.dp.value.sp`, and `with(LocalDensity.current)`)
     * record `hardcodedFontSizeDp` and set an explicit Unknown reason on `fontSizeSp` (FR-13).
     */
    @ParameterizedTest(name = "{0} -> hardcodedFontSizeDp={1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(\"Price\", fontSize = 16.dp) | 16.0",
            "Text(\"Price\", fontSize = 14.5.dp) | 14.5",
            "Text(\"Price\", fontSize = 16.dp.toSp()) | 16.0",
            "Text(\"Price\", fontSize = 16.dp.value.sp) | 16.0",
            "Text(\"Price\", fontSize = with(LocalDensity.current) { 18.dp.toSp() }) | 18.0",
            "Text(\"Price\", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 20.dp)) | 20.0"
        ]
    )
    fun `records hardcodedFontSizeDp for hardcoded dp font size patterns`(
        callCode: String,
        expectedDp: Float,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        assertEquals(expectedDp, text.hardcodedFontSizeDp)
        val unknown = assertIs<IrValue.Unknown>(text.fontSizeSp)
        assertTrue(unknown.reason.orEmpty().contains("hardcoded dp"))
    }

    /**
     * Checks that normal `.sp` font sizes and non-dp unknown expressions leave `hardcodedFontSizeDp` null,
     * and that an explicit `.sp` override clears an inherited `.dp` code-smell.
     */
    @ParameterizedTest(name = "{0} leaves hardcodedFontSizeDp null")
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(\"Title\", fontSize = 16.sp) | 16.0",
            "Text(\"Title\", fontSize = getDynamicSize()) | ",
            "Text(\"Title\", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.dp), fontSize = 18.sp) | 18.0"
        ]
    )
    fun `does not set hardcodedFontSizeDp for valid sp or non-dp unknown expressions`(
        callCode: String,
        expectedSp: Float?,
        psi: PsiTestEnvironment
    ) {
        val text = extractText(callCode, psi)

        assertEquals(null, text.hardcodedFontSizeDp)
        assertEquals(expectedSp.knownOrUnknown("Font size could not be read"), text.fontSizeSp)
    }

    private fun extractText(callCode: String, psi: PsiTestEnvironment): TextNode {
        val nodes = handler.handle(psi.parseCall(callCode), dummyLocation, context())
        return assertIs<TextNode>(nodes.single())
    }

    /**
     * Checks that static string resources (`R.string.*` and aliased `CoreR.string.*`) and
     * single-hop local `val` initializers resolve to `LITERAL` when available in `stringResources`,
     * while format-argument calls and missing keys stay `RESOURCE_REFERENCE`. A call without
     * arguments gives the text as written, also when it holds a `%` such as `30% Off`.
     */
    @ParameterizedTest(name = "resolves resource text for {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Text(stringResource(R.string.checkout_title)) | Checkout | LITERAL",
            "Text(stringResource(CoreR.string.core_continue)) | Continue | LITERAL",
            "Text(localLabel) | Checkout | LITERAL",
            "Text(localLiteral) | Inline Literal | LITERAL",
            "Text(stringResource(R.string.formatted_price, price)) | R.string.formatted_price | RESOURCE_REFERENCE",
            "Text(stringResource(R.string.missing_key)) | R.string.missing_key | RESOURCE_REFERENCE",
            "Text(stringResource(R.string.promotion)) | 30% Off | LITERAL"
        ]
    )
    fun `resolves static string resources and local val bindings into preview text`(
        callCode: String,
        expectedText: String,
        expectedKind: TextSourceKind,
        psi: PsiTestEnvironment
    ) {
        val localLabelExpr = psi.parseCall("Text(stringResource(R.string.checkout_title))").valueArguments.single().getArgumentExpression()!!
        val localLiteralExpr = psi.parseCall("Text(\"Inline Literal\")").valueArguments.single().getArgumentExpression()!!
        val ctx = context(
            stringResources = mapOf(
                "checkout_title" to "Checkout",
                "core_continue" to "Continue",
                "formatted_price" to "%1\$s total",
                "promotion" to "30% Off"
            ),
            localDeclarations = mapOf(
                "localLabel" to localLabelExpr,
                "localLiteral" to localLiteralExpr
            )
        )

        val nodes = handler.handle(psi.parseCall(callCode), dummyLocation, ctx)
        val text = assertIs<TextNode>(nodes.single())
        assertEquals(expectedText to expectedKind, text.text to text.textSourceKind)
    }

    /**
     * Checks that conditional `if` and `when` text expressions (inline or bound via parameter/local val)
     * with static literal or resource alternatives emit a ChoiceNode preserving typography styling,
     * while purely dynamic conditionals remain a single EXPRESSION TextNode.
     */
    @Test
    fun `maps conditional if and when static text arguments into ChoiceNode preserving style`(
        psi: PsiTestEnvironment
    ) {
        val ifCall = psi.parseCall(
            "Text(if (isPlanning) \"Grocery List\" else \"Shopping Mode\", style = MaterialTheme.typography.bodyMedium)"
        )
        val ifCtx = context()
        val ifChoice = assertIs<ChoiceNode>(handler.handle(ifCall, dummyLocation, ifCtx).single())
        assertEquals(2, ifChoice.branches.size)
        val planNode = assertIs<TextNode>(ifChoice.branches[0].nodes.single())
        val shopNode = assertIs<TextNode>(ifChoice.branches[1].nodes.single())
        assertEquals("Grocery List", planNode.text)
        assertEquals("Shopping Mode", shopNode.text)
        assertEquals(IrValue.Known(14f), planNode.fontSizeSp)
        assertEquals(IrValue.Known(14f), shopNode.fontSizeSp)

        val whenArgExpr = psi.parseCall(
            "Text(when (mode) { 0 -> stringResource(R.string.plan_title) else -> \"Shopping Mode\" })"
        ).valueArguments.single().getArgumentExpression()!!
        val boundCtx = context(
            stringResources = mapOf("plan_title" to "Grocery List"),
            boundParameters = mapOf("title" to whenArgExpr)
        )
        val boundChoice = assertIs<ChoiceNode>(handler.handle(psi.parseCall("Text(title)"), dummyLocation, boundCtx).single())
        assertEquals(
            listOf("Grocery List", "Shopping Mode"),
            boundChoice.branches.map { assertIs<TextNode>(it.nodes.single()).text }
        )
    }

    /**
     * Checks that a conditional text expression with only dynamic non-literal branches stays a single
     * TextNode marked EXPRESSION rather than producing an unmatchable ChoiceNode.
     */
    @Test
    fun `keeps conditional text with only dynamic expressions as single EXPRESSION TextNode`(
        psi: PsiTestEnvironment
    ) {
        val dynamicCall = psi.parseCall("Text(if (hasUser) user.name else fallback.label)")
        val node = assertIs<TextNode>(handler.handle(dynamicCall, dummyLocation, context()).single())
        assertEquals(TextSourceKind.EXPRESSION, node.textSourceKind)
    }

    /**
     * Creates the text handler context with the theme colors and typography used by the tests.
     */
    private fun context(
        stringResources: Map<String, String> = emptyMap(),
        localDeclarations: Map<String, org.jetbrains.kotlin.psi.KtExpression> = emptyMap(),
        boundParameters: Map<String, org.jetbrains.kotlin.psi.KtExpression> = emptyMap()
    ): TransformContext =
        TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation },
            // Give the tests a known size, weight, and color so changes are easy to spot.
            themeTokens = ThemeTokensMap(light = mapOf("primary" to "#FF1E293B")),
            typographyStyles = mapOf("bodyMedium" to ComposeTextStyle(fontSizeSp = 14f, fontWeight = 400)),
            localDeclarations = localDeclarations,
            boundParameters = boundParameters,
            stringResources = stringResources,
            material3 = TEST_MATERIAL3
        )

    /** `BasicText` takes the same text and style arguments as `Text`. */
    @Test
    fun `reads BasicText like Text`(psi: PsiTestEnvironment) {
        val text = extractText("BasicText(\"Label\", style = MaterialTheme.typography.bodyMedium)", psi)

        assertEquals(Triple("Label", "bodyMedium", IrValue.Known(14f)), Triple(text.text, text.typographyRole, text.fontSizeSp))
    }

    /** A style kept in a local `val` is read from its declaration. A name without a declaration stays unread. */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "labelStyle, bodyMedium, 700",
        "labelStyle.copy(fontWeight = FontWeight.Normal), bodyMedium, 400",
        "'labelStyle.copy(fontSize = 20.sp)', bodyMedium, 700",
        "unknownStyle, , "
    )
    fun `reads a style kept in a local val`(style: String, role: String?, weight: Int?, psi: PsiTestEnvironment) {
        val declaration = psi.parseCall("argument(MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))")
            .valueArguments.single().getArgumentExpression()!!
        val call = psi.parseCall("Text(value, style = $style)")

        val text = assertIs<TextNode>(
            handler.handle(call, dummyLocation, context(localDeclarations = mapOf("labelStyle" to declaration))).single()
        )

        assertEquals(role to weight, text.typographyRole to (text.fontWeight as? IrValue.Known)?.value)
    }

    /** A `val` that shadows the name it reads, e.g. `val style = style.copy(...)`, is followed only once. */
    @Test
    fun `stops when a style val leads back to itself`(psi: PsiTestEnvironment) {
        val declaration = psi.parseCall("argument(style.copy(fontWeight = FontWeight.Bold))").valueArguments.single().getArgumentExpression()!!

        val text = assertIs<TextNode>(
            handler.handle(psi.parseCall("Text(value, style = style)"), dummyLocation, context(localDeclarations = mapOf("style" to declaration))).single()
        )

        assertEquals(IrValue.Known(700), text.fontWeight)
    }
}
