package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Unit tests for [ChipHandler], verifying label extraction, leading/trailing icons,
 * 8dp corner radius, and outline border across Material 3 chips.
 */
@ExtendWith(PsiTestExtension::class)
class ChipHandlerTest {

    private val handler = ChipHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Creates a context whose block extractor turns `Text` calls into [TextNode]s and `Icon` calls
     * into icon leaves. Other calls are ignored.
     */
    private fun testContext(): TransformContext =
        TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { block, _ ->
                block.statements.mapNotNull { stmt ->
                    (stmt as? KtCallExpression)?.let { call ->
                        when (call.calleeExpression?.text) {
                            "Text" -> TextNode(text = call.valueArguments.firstOrNull()?.getArgumentExpression()?.text?.trim('"') ?: "", fontSizeSp = IrValue.Absent)
                            "Icon" -> LeafNode(kind = LeafKind.ICON, name = "Icon")
                            else -> null
                        }
                    }
                }
            },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

    private fun handleChip(psi: PsiTestEnvironment, code: String): ContainerNode {
        val call = psi.parseCall(code)
        val nodes = handler.handle(call, dummyLocation, testContext())
        return assertIs<ContainerNode>(nodes.single())
    }

    /**
     * Checks that the handler transforms chip variants into horizontal container with centered alignment.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and CENTER alignment")
    @ValueSource(
        strings = [
            "AssistChip",
            "FilterChip",
            "InputChip",
            "SuggestionChip"
        ]
    )
    fun `transforms chip variants into horizontal container with centered alignment`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val chip = handleChip(psi, "$calleeName(onClick = {}, label = { Text(\"Trending\") })")

        assertEquals(calleeName, chip.name)
        assertEquals(LayoutDirection.HORIZONTAL, chip.direction.knownValue())
        assertEquals(
            Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            chip.alignment
        )
        assertEquals(1, chip.children.size)
        val label = assertIs<TextNode>(chip.children.first())
        assertEquals("Trending", label.text)
    }

    /**
     * Checks that the handler extracts leading and trailing icons sequentially around label.
     */
    @Test
    fun `extracts leading and trailing icons sequentially around label`(psi: PsiTestEnvironment) {
        val chip = handleChip(
            psi,
            """
            FilterChip(
                selected = true,
                onClick = {},
                leadingIcon = { Icon() },
                label = { Text("Active Filter") },
                trailingIcon = { Icon() }
            )
            """.trimIndent()
        )

        assertEquals(3, chip.children.size)

        val leading = assertIs<LeafNode>(chip.children[0])
        val label = assertIs<TextNode>(chip.children[1])
        val trailing = assertIs<LeafNode>(chip.children[2])

        assertEquals("Icon", leading.name)
        assertEquals("Active Filter", label.text)
        assertEquals("Icon", trailing.name)
    }

    /**
     * Checks that the handler applies default 8dp corner radius and 1dp outline border.
     */
    @Test
    fun `applies default 8dp corner radius and 1dp outline border`(psi: PsiTestEnvironment) {
        val chip = handleChip(psi, "AssistChip(onClick = {}, label = { Text(\"Assist\") })")

        assertEquals(CornerRadius.all(8f), chip.style.cornerRadius.knownValue())
        assertNotNull(chip.style.border.knownValue())
        assertEquals(1f, chip.style.border.knownValue()?.widthDp?.knownValue())
        assertEquals(ColorValue.TokenRef("outline"), chip.style.border.knownValue()?.color?.knownValue())
    }

    /**
     * Checks that the handler applies default padding according to leading icon presence.
     */
    @ParameterizedTest(name = "applies default padding when hasLeadingIcon={0}")
    @CsvSource(
        "false, 16.0, 8.0, 16.0, 8.0",
        "true, 8.0, 8.0, 16.0, 8.0"
    )
    fun `applies default padding according to leading icon presence`(
        hasLeadingIcon: Boolean,
        expectedStart: Float,
        expectedTop: Float,
        expectedEnd: Float,
        expectedBottom: Float,
        psi: PsiTestEnvironment
    ) {
        val callCode = if (hasLeadingIcon) {
            "AssistChip(onClick = {}, leadingIcon = { Icon() }, label = { Text(\"Icon\") })"
        } else {
            "AssistChip(onClick = {}, label = { Text(\"No Icon\") })"
        }
        val chip = handleChip(psi, callCode)

        assertEquals(
            PaddingValues(startDp = expectedStart, topDp = expectedTop, endDp = expectedEnd, bottomDp = expectedBottom),
            chip.padding.knownValue()
        )
    }
}
