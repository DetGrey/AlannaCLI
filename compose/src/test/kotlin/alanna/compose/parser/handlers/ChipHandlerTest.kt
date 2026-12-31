package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.material3.Material3Version
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Unit tests for [ChipHandler], verifying label extraction, leading/trailing icons,
 * 8dp corner radius, and the default border across Material 3 chips.
 */
@ExtendWith(PsiTestExtension::class)
class ChipHandlerTest {

    private val handler = ChipHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Creates a context whose block extractor turns `Text` calls into [TextNode]s and `Icon` calls
     * into icon leaves. Other calls are ignored.
     */
    /**
     * Creates a context whose block extractor reads `Text("...")` and `Icon(...)` children, with the
     * Material 3 default values of [material3].
     */
    private fun testContext(material3: Material3Defaults = TEST_MATERIAL3): TransformContext =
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
            extractSourceLocation = { _, _ -> dummyLocation },
            material3 = material3
        )

    private fun handleChip(
        psi: PsiTestEnvironment,
        code: String,
        material3: Material3Defaults = TEST_MATERIAL3
    ): ContainerNode {
        val call = psi.parseCall(code)
        val nodes = handler.handle(call, dummyLocation, testContext(material3))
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

    /** `leadingIcon = if (selected) { { Icon(...) } } else null` shows the icon only when the chip is selected. */
    @ParameterizedTest(name = "if ({0}) -> optional={1}")
    @CsvSource("isSelected, true", "true, false")
    fun `makes an icon optional when an unknown condition shows it`(condition: String, isOptional: Boolean, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, chipWithConditionalSlot("leadingIcon", condition))

        assertEquals(isOptional, chip.children.first().isOptional)
    }

    /** Material 3 uses less padding beside an icon, so the padding follows the condition. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource("leadingIcon, START", "trailingIcon, END")
    fun `leaves the padding beside a conditional icon unknown`(slot: String, edge: PaddingEdge, psi: PsiTestEnvironment) {
        val padding = handleChip(psi, chipWithConditionalSlot(slot, "isSelected")).padding.knownValue()

        assertIs<IrValue.Unknown>(padding?.effectiveDp(edge))
    }

    /** The chip is drawn 32dp high but takes up 48dp in its parent. */
    @Test
    fun `reads the touch target`(psi: PsiTestEnvironment) {
        val chip = handleChip(psi, "FilterChip(selected = true, onClick = {}, label = { Text(\"Fruit\") })")

        assertEquals(IrValue.Known(48f), chip.constraints.minimumInteractiveSizeDp)
    }

    private fun chipWithConditionalSlot(slot: String, condition: String): String =
        "InputChip(selected = true, onClick = {}, label = { Text(\"Fruit\") }, $slot = if ($condition) { { Icon(\"check\") } } else null)"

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
     * Material 3 places the label 8dp from an icon beside it. A chip with only a label has no gap.
     */
    @Test
    fun `applies the default gap between label and icon`(psi: PsiTestEnvironment) {
        val withIcon = handleChip(psi, """AssistChip(onClick = {}, label = { Text("Dates") }, leadingIcon = { Icon() })""")
        val labelOnly = handleChip(psi, """AssistChip(onClick = {}, label = { Text("Dates") })""")

        assertEquals(IrValue.Known(Spacing.Uniform(8f)) to IrValue.Absent, withIcon.spacing to labelOnly.spacing)
    }

    /**
     * The gap inside a slot differs from the gap between slots, so the spacing is not compared.
     */
    @Test
    fun `marks the gap unknown when a slot holds several elements`(psi: PsiTestEnvironment) {
        val chip = handleChip(
            psi,
            """AssistChip(onClick = {}, label = { Text("Dates"); Icon() }, leadingIcon = { Icon() })"""
        )

        assertIs<IrValue.Unknown>(chip.spacing)
    }

    /**
     * Checks that the handler applies the default 8dp corner radius.
     */
    @Test
    fun `applies default 8dp corner radius`(psi: PsiTestEnvironment) {
        val chip = handleChip(psi, "AssistChip(onClick = {}, label = { Text(\"Assist\") })")

        assertEquals(CornerRadius.all(8f), chip.style.cornerRadius.knownValue())
    }

    /**
     * Checks that unselected chips get the 1dp default border of their Material 3 version:
     * `outline` in 1.3 and `outlineVariant` from 1.4.
     */
    @ParameterizedTest(name = "applies a 1dp {2} border in Material 3 {1} to {0}")
    @MethodSource("unselectedChipBorders")
    fun `applies the default border of the Material 3 version to unselected chips`(
        code: String,
        version: String,
        expectedColor: String,
        psi: PsiTestEnvironment
    ) {
        val material3 = Material3Defaults.forVersion(Material3Version.parse(version))

        val chip = handleChip(psi, code, material3)

        assertEquals(IrValue.Known(BorderStroke(1f, ColorValue.TokenRef(expectedColor))), chip.style.border)
    }

    /**
     * Checks that a selected `FilterChip` or `InputChip` has no default border.
     */
    @ParameterizedTest(name = "omits default border on selected {0}")
    @ValueSource(strings = ["FilterChip", "InputChip"])
    fun `omits default border on selected chips`(calleeName: String, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, "$calleeName(selected = true, onClick = {}, label = { Text(\"Chip\") })")

        assertEquals(IrValue.Absent, chip.style.border)
    }

    /**
     * Checks that the default border is unknown when the selected state is a variable.
     */
    @ParameterizedTest(name = "marks default border unknown when {0} selected state is a variable")
    @ValueSource(strings = ["FilterChip", "InputChip"])
    fun `marks default border unknown when selected state is a variable`(calleeName: String, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, "$calleeName(selected = isSelected, onClick = {}, label = { Text(\"Chip\") })")

        assertIs<IrValue.Unknown>(chip.style.border)
    }

    /** A selected chip draws `selectedContainerColor`. Only chips that can be selected read the state. */
    @ParameterizedTest(name = "{0}({1}) draws {2}")
    @CsvSource(
        "FilterChip, selected = true, #FF0000FF",
        "FilterChip, selected = false, #FFFF0000",
        "ElevatedFilterChip, selected = true, #FF0000FF",
        "AssistChip, enabled = true, #FFFF0000"
    )
    fun `reads the background of the selected state`(name: String, state: String, expected: String, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, chipWithColors(name, state))

        assertEquals(IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(expected))), chip.style.background)
    }

    /** The code draws one of two colours, and the design shows only one state. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["FilterChip", "ElevatedFilterChip", "InputChip"])
    fun `marks the background unknown when selected state is a variable`(name: String, psi: PsiTestEnvironment) {
        assertIs<IrValue.Unknown>(handleChip(psi, chipWithColors(name, "selected = isSelected")).style.background)
    }

    private fun chipWithColors(name: String, state: String): String =
        "$name($state, onClick = {}, label = { Text(\"Chip\") }, " +
            "colors = chipColors(containerColor = Color.Red, selectedContainerColor = Color.Blue))"

    /**
     * Checks that the handler applies the default horizontal padding according to leading icon presence.
     */
    @ParameterizedTest(name = "applies default horizontal padding when hasLeadingIcon={0}")
    @CsvSource(
        "false, 16.0, 16.0",
        "true, 8.0, 16.0"
    )
    fun `applies default horizontal padding according to leading icon presence`(
        hasLeadingIcon: Boolean,
        expectedStart: Float,
        expectedEnd: Float,
        psi: PsiTestEnvironment
    ) {
        val callCode = if (hasLeadingIcon) {
            "AssistChip(onClick = {}, leadingIcon = { Icon() }, label = { Text(\"Icon\") })"
        } else {
            "AssistChip(onClick = {}, label = { Text(\"No Icon\") })"
        }
        val padding = assertNotNull(handleChip(psi, callCode).padding.knownValue())

        assertEquals(
            listOf(IrValue.Known(expectedStart), IrValue.Known(expectedEnd)),
            listOf(padding.effectiveDp(PaddingEdge.START), padding.effectiveDp(PaddingEdge.END))
        )
    }

    /**
     * Checks that the default top and bottom padding is unknown, because Material 3 centres the
     * chip content in a 32dp minimum height.
     */
    @Test
    fun `marks default vertical padding unknown`(psi: PsiTestEnvironment) {
        val padding = assertNotNull(handleChip(psi, "AssistChip(onClick = {}, label = { Text(\"Chip\") })").padding.knownValue())

        assertEquals(
            listOf(true, true),
            listOf(padding.effectiveDp(PaddingEdge.TOP), padding.effectiveDp(PaddingEdge.BOTTOM)).map { it is IrValue.Unknown }
        )
    }

    /**
     * Verifies that elevated chip variants are extracted with no default outline border.
     */
    @ParameterizedTest(name = "{0} emits Absent default border")
    @ValueSource(
        strings = [
            "ElevatedAssistChip(onClick = {}, label = { Text(\"Pick dates\") })",
            "ElevatedFilterChip(selected = false, onClick = {}, label = { Text(\"Flights\") })",
            "ElevatedSuggestionChip(onClick = {}, label = { Text(\"Hotel\") })"
        ]
    )
    fun `omits default outline border on elevated chips`(code: String, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, code)

        assertEquals(IrValue.Absent, chip.style.border)
    }

    /**
     * Verifies that chips carry Material 3's default 32dp minimum height.
     */
    @ParameterizedTest(name = "{0} sets 32dp minHeight")
    @ValueSource(
        strings = [
            "AssistChip(onClick = {}, label = { Text(\"Pick dates\") })",
            "FilterChip(selected = false, onClick = {}, label = { Text(\"Flights\") })",
            "InputChip(selected = false, onClick = {}, label = { Text(\"Tag\") })",
            "SuggestionChip(onClick = {}, label = { Text(\"Hotel\") })"
        ]
    )
    fun `sets default 32dp minimum height on chips`(code: String, psi: PsiTestEnvironment) {
        val chip = handleChip(psi, code)

        assertEquals(IrValue.Known(alanna.core.ir.DimensionValue.Literal(32f)), chip.constraints.minHeight)
    }

    /**
     * Verifies that `InputChip` applies Material 3's `inputChipPadding` combined with label
     * padding depending on whether `avatar`, `leadingIcon`, and `trailingIcon` are present.
     */
    @ParameterizedTest(name = "InputChip({0}) -> start={1}dp, end={2}dp")
    @CsvSource(
        delimiter = '|',
        value = [
            "selected = false, onClick = {}, label = { Text(\"Tag\") }                                                        | 12.0 | 12.0",
            "selected = false, onClick = {}, label = { Text(\"Tag\") }, avatar = { Icon() }                                  | 4.0  | 12.0",
            "selected = false, onClick = {}, label = { Text(\"Tag\") }, leadingIcon = { Icon() }                             | 8.0  | 12.0",
            "selected = false, onClick = {}, label = { Text(\"Tag\") }, trailingIcon = { Icon() }                            | 12.0 | 8.0",
            "selected = false, onClick = {}, label = { Text(\"Tag\") }, avatar = { Icon() }, trailingIcon = { Icon() }       | 4.0  | 8.0"
        ]
    )
    fun `applies InputChip horizontal padding according to avatar and icons`(
        args: String,
        expectedStart: Float,
        expectedEnd: Float,
        psi: PsiTestEnvironment
    ) {
        val padding = assertNotNull(handleChip(psi, "InputChip($args)").padding.knownValue())

        assertEquals(
            listOf(IrValue.Known(expectedStart), IrValue.Known(expectedEnd)),
            listOf(padding.effectiveDp(PaddingEdge.START), padding.effectiveDp(PaddingEdge.END))
        )
    }

    companion object {
        private val UNSELECTED_CHIPS = listOf(
            "AssistChip(onClick = {}, label = { Text(\"Chip\") })",
            "SuggestionChip(onClick = {}, label = { Text(\"Chip\") })",
            "FilterChip(selected = false, onClick = {}, label = { Text(\"Chip\") })",
            "InputChip(selected = false, onClick = {}, label = { Text(\"Chip\") })"
        )

        // Default outline colour of unselected chips per Material 3 version.
        private val OUTLINE_COLORS = listOf("1.3" to "outline", "1.4" to "outlineVariant", "1.5" to "outlineVariant")

        /**
         * Gives each unselected chip with each Material 3 version and its expected outline colour.
         */
        @JvmStatic
        fun unselectedChipBorders(): List<Arguments> = UNSELECTED_CHIPS.flatMap { code ->
            OUTLINE_COLORS.map { (version, color) -> Arguments.of(code, version, color) }
        }
    }
}
