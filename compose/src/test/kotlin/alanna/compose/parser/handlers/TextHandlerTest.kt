package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeTextStyle
import alanna.compose.parser.TransformContext
import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ColorValue
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.TextOverflow
import alanna.core.ir.TextSourceKind
import alanna.core.ir.ThemeTokensMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [TextHandler], verifying argument resolution and callee guards.
 */
@ExtendWith(PsiTestExtension::class)
class TextHandlerTest {

    private val handler = TextHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val text = extractText(callCode, psi, tempDir)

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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val text = extractText(callCode, psi, tempDir)

        assertEquals(Triple(role, size.knownOrUnknown(), weight.knownOrUnknown()), Triple(text.typographyRole, text.fontSizeSp, text.fontWeight))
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val text = extractText(callCode, psi, tempDir)

        assertEquals(name?.let { ColorValue.TokenRef(it, resolvedHex = hex.knownOrUnknown()) }.knownOrUnknown(), text.color)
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val text = extractText(callCode, psi, tempDir)

        val expected = if (callCode == "Text(title)") IrValue.Absent to IrValue.Absent
        else maxLines.knownOrUnknown() to overflow.knownOrUnknown()
        assertEquals(expected, text.maxLines to text.overflow)
    }

    /**
     * Checks that the handler returns empty list when callee is not Text.
     */
    @Test
    fun `returns empty list when callee is not Text`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "Button {}")
        val nodes = handler.handle(call, dummyLocation, context(tempDir))
        assertTrue(nodes.isEmpty())
    }

    private fun extractText(callCode: String, psi: PsiTestEnvironment, tempDir: Path): TextNode {
        val nodes = handler.handle(psi.parseCall(tempDir, callCode), dummyLocation, context(tempDir))
        return assertInstanceOf(TextNode::class.java, nodes.single())
    }

    /**
     * Creates the text handler context with the theme colors and typography used by the tests.
     */
    private fun context(tempDir: Path): TransformContext =
        TransformContext(
            filePath = tempDir.resolve("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation },
            // Give the tests a known size, weight, and color so changes are easy to spot.
            themeTokens = ThemeTokensMap(light = mapOf("primary" to "#FF1E293B")),
            typographyStyles = mapOf("bodyMedium" to ComposeTextStyle(fontSizeSp = 14f, fontWeight = 400))
        )
}
