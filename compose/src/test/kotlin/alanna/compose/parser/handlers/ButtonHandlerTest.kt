package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Unit tests for [ButtonHandler], verifying button transformation, alignment, styling, and child extraction.
 */
@ExtendWith(PsiTestExtension::class)
class ButtonHandlerTest {

    private val handler = ButtonHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Creates a context whose block extractor turns each `Text("...")` call into a [TextNode].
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
                        val text = call.valueArguments.firstOrNull()?.getArgumentExpression()?.text?.trim('"') ?: ""
                        TextNode(text = text, fontSizeSp = IrValue.Absent)
                    }
                }
            },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

    private fun handleButton(psi: PsiTestEnvironment, code: String): ContainerNode {
        val call = psi.parseCall(code)
        val nodes = handler.handle(call, dummyLocation, testContext())
        return assertIs<ContainerNode>(nodes.single())
    }

    /**
     * Checks that the handler transforms all button variants into horizontal container with centered alignment.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and CENTER alignment")
    @ValueSource(
        strings = [
            "Button",
            "ElevatedButton",
            "FilledTonalButton",
            "OutlinedButton",
            "TextButton",
            "IconButton",
            "IconToggleButton",
            "FilledIconButton",
            "FilledTonalIconButton",
            "OutlinedIconButton",
            "FilledIconToggleButton",
            "FilledTonalIconToggleButton",
            "OutlinedIconToggleButton",
            "FloatingActionButton",
            "SmallFloatingActionButton",
            "LargeFloatingActionButton",
            "ExtendedFloatingActionButton"
        ]
    )
    fun `transforms all button variants into horizontal container with centered alignment`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val callArgs = if (calleeName.contains("ToggleButton")) {
            "checked = true, onCheckedChange = {}"
        } else {
            "onClick = {}"
        }
        val button = handleButton(psi, "$calleeName($callArgs) { Text(\"Action\") }")

        assertEquals(calleeName, button.name)
        assertEquals(LayoutDirection.HORIZONTAL, button.direction.knownValue())
        assertEquals(
            Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            button.alignment
        )
        assertEquals(1, button.children.size)
        val text = assertIs<TextNode>(button.children.first())
        assertEquals("Action", text.text)
    }

    /**
     * Checks that Outlined button variants supply default 1dp outline border.
     */
    @ParameterizedTest(name = "transforms {0} with default 1dp outline border")
    @ValueSource(strings = ["OutlinedButton", "OutlinedIconButton", "OutlinedIconToggleButton"])
    fun `transforms OutlinedButton with default 1dp outline border`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val args = if (calleeName.contains("ToggleButton")) "checked = true, onCheckedChange = {}" else "onClick = {}"
        val button = handleButton(psi, "$calleeName($args) { Text(\"Cancel\") }")

        val border = button.style.border.knownValue()
        assertNotNull(border)
        assertEquals(1f, border.widthDp.knownValue())
        assertEquals(ColorValue.TokenRef("outline"), border.color.knownValue())
    }

    /**
     * Checks that transparent icon buttons emit Absent background when colors are omitted while
     * extracting explicit containerColor when supplied.
     */
    @ParameterizedTest(name = "{0} omits default background unless colors provided")
    @ValueSource(strings = ["IconButton", "IconToggleButton"])
    fun `transparent icon buttons emit Absent background when colors omitted`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val args = if (calleeName.contains("ToggleButton")) "checked = false, onCheckedChange = {}" else "onClick = {}"
        val defaultBtn = handleButton(psi, "$calleeName($args) { Text(\"Action\") }")
        assertEquals(IrValue.Absent, defaultBtn.style.background)

        val coloredBtn = handleButton(
            psi,
            "$calleeName($args, colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Blue)) { Text(\"Action\") }"
        )
        assertIs<BackgroundStyle.Solid>((coloredBtn.style.background as IrValue.Known).value)
    }

    /**
     * Checks that painted icon button variants emit Unknown default background when colors are omitted.
     */
    @ParameterizedTest(name = "{0} emits Unknown background when colors omitted")
    @ValueSource(strings = ["FilledIconButton", "FilledTonalIconButton"])
    fun `filled icon buttons keep Unknown default background when colors omitted`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Action\") }")
        assertIs<IrValue.Unknown>(button.style.background)
    }

    /**
     * Checks that the handler extracts custom shape parameter into cornerRadius.
     */
    @Test
    fun `extracts custom shape parameter into cornerRadius`(psi: PsiTestEnvironment) {
        val button = handleButton(psi, "Button(onClick = {}, shape = RoundedCornerShape(16.dp)) { Text(\"Rounded\") }")

        assertEquals(CornerRadius.all(16f), button.style.cornerRadius.knownValue())
    }

    /**
     * Checks that the handler extracts containerColor from buttonColors into BackgroundStyle Solid.
     */
    @Test
    fun `extracts containerColor from buttonColors into BackgroundStyle Solid`(psi: PsiTestEnvironment) {
        val button = handleButton(
            psi,
            "Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = Color.Blue)) { Text(\"Colored\") }"
        )

        val solid = assertIs<BackgroundStyle.Solid>((button.style.background as IrValue.Known).value)
        assertNotNull(solid.color)
    }

    /**
     * Checks that the handler applies the default horizontal padding for text button variants.
     */
    @ParameterizedTest(name = "applies default horizontal padding for {0} ({1}dp)")
    @CsvSource(
        "Button, 24.0",
        "TextButton, 12.0"
    )
    fun `applies default horizontal padding for button variants`(
        calleeName: String,
        expectedHorizontalDp: Float,
        psi: PsiTestEnvironment
    ) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Standard\") }")
        val padding = assertNotNull(button.padding.knownValue())

        assertEquals(
            listOf(IrValue.Known(expectedHorizontalDp), IrValue.Known(expectedHorizontalDp)),
            listOf(padding.effectiveDp(PaddingEdge.START), padding.effectiveDp(PaddingEdge.END))
        )
    }

    /**
     * Checks that the default vertical padding of text button variants is unknown, because Material
     * centres the label in a 40dp minimum height instead of applying the 8dp content padding as is.
     */
    @ParameterizedTest(name = "marks default vertical padding unknown for {0}")
    @ValueSource(strings = ["Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton"])
    fun `marks default vertical padding unknown for button variants`(calleeName: String, psi: PsiTestEnvironment) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Standard\") }")
        val padding = assertNotNull(button.padding.knownValue())

        assertEquals(
            listOf(true, true),
            listOf(padding.effectiveDp(PaddingEdge.TOP), padding.effectiveDp(PaddingEdge.BOTTOM)).map { it is IrValue.Unknown }
        )
    }

    /**
     * Checks that the handler extracts explicit contentPadding on Button.
     */
    @Test
    fun `extracts explicit contentPadding on Button`(psi: PsiTestEnvironment) {
        val button = handleButton(
            psi,
            "Button(onClick = {}, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) { Text(\"Custom\") }"
        )

        assertEquals(
            PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 4f),
            button.padding.knownValue()
        )
    }

    /**
     * Transforms a one-call screen through the full Compose pipeline, so the button's content slot is
     * parsed by the real handlers (for example `Icon` as an icon leaf).
     */
    private fun transformButtonScreen(psi: PsiTestEnvironment, tempDir: Path, body: String): ContainerNode {
        val root = psi.createAndTransform(
            tempDir,
            "IconButtonScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.material3.*
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun IconButtonScreen() {
                $body
            }
            """
        )
        return assertIs<ContainerNode>(root)
    }

    /**
     * Checks that a standard icon button with a single `Icon` reserves the 48dp x 48dp touch target.
     */
    @ParameterizedTest(name = "reserves 48dp touch target for {0} with a single Icon")
    @ValueSource(strings = ["IconButton", "FilledIconButton", "FilledTonalIconButton", "OutlinedIconButton"])
    fun `reserves 48dp touch target for icon buttons with a single Icon`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val button = transformButtonScreen(psi, tempDir, "$calleeName(onClick = {}) { Icon(painter = icon, contentDescription = null) }")

        assertEquals(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(48f)),
                vertical = IrValue.Known(SizingRule.FIXED(48f))
            ),
            button.constraints
        )
    }

    /**
     * Checks that an icon button with custom content, such as a sized `Box`, gets no default size,
     * so the visible content keeps deciding the size during matching.
     */
    @Test
    fun `leaves icon button size open when content is not a single Icon`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val button = transformButtonScreen(
            psi,
            tempDir,
            "IconButton(onClick = {}) { Box(modifier = Modifier.size(40.dp)) { Icon(painter = icon, contentDescription = null) } }"
        )

        assertEquals(SizingConstraints(), button.constraints)
    }

    /**
     * Checks that only icon buttons without their own container colour get the icon button role.
     */
    @ParameterizedTest
    @CsvSource(
        "IconButton, ICON_BUTTON",
        "IconToggleButton, ICON_BUTTON",
        "FilledIconButton, ",
        "Button, "
    )
    fun `gives only transparent icon buttons the ICON_BUTTON role`(
        calleeName: String,
        expected: ContainerRole?,
        psi: PsiTestEnvironment
    ) {
        val container = assertIs<ContainerNode>(psi.handleCall(handler, "$calleeName(onClick = {}) {}").single())

        assertEquals(expected, container.role)
    }
}
