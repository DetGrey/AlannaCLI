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
     * Creates a context whose block extractor turns each `Text("...")` call into a [TextNode], with
     * the Material 3 default values of [material3].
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
                        val text = call.valueArguments.firstOrNull()?.getArgumentExpression()?.text?.trim('"') ?: ""
                        TextNode(text = text, fontSizeSp = IrValue.Absent)
                    }
                }
            },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation },
            material3 = material3
        )

    private fun handleButton(
        psi: PsiTestEnvironment,
        code: String,
        material3: Material3Defaults = TEST_MATERIAL3
    ): ContainerNode {
        val call = psi.parseCall(code)
        val nodes = handler.handle(call, dummyLocation, testContext(material3))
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
     * Checks that `OutlinedButton` supplies the 1dp default border of its Material 3 version:
     * `outline` in 1.3 and `outlineVariant` from 1.4.
     */
    @ParameterizedTest(name = "gives OutlinedButton a 1dp {1} border in Material 3 {0}")
    @CsvSource("1.3, outline", "1.4, outlineVariant", "1.5, outlineVariant")
    fun `transforms OutlinedButton with the default border of its Material 3 version`(
        version: String,
        expectedColor: String,
        psi: PsiTestEnvironment
    ) {
        val material3 = Material3Defaults.forVersion(Material3Version.parse(version))

        val button = handleButton(psi, "OutlinedButton(onClick = {}) { Text(\"Cancel\") }", material3)

        assertEquals(IrValue.Known(BorderStroke(1f, ColorValue.TokenRef(expectedColor))), button.style.border)
    }

    /**
     * Checks that outlined icon buttons get a 1dp border whose colour is unknown, because Material 3
     * draws it in the inherited `LocalContentColor`.
     */
    @ParameterizedTest(name = "gives {0} a 1dp border with unknown colour")
    @CsvSource(
        "OutlinedIconButton, onClick = {}",
        "OutlinedIconToggleButton, 'checked = false, onCheckedChange = {}'"
    )
    fun `gives outlined icon buttons a 1dp border with unknown colour`(
        calleeName: String,
        args: String,
        psi: PsiTestEnvironment
    ) {
        val border = assertNotNull(handleButton(psi, "$calleeName($args) { Text(\"Icon\") }").style.border.knownValue())

        assertEquals(IrValue.Known(1f), border.widthDp)
        assertIs<IrValue.Unknown>(border.color)
    }

    /**
     * Checks that a checked `OutlinedIconToggleButton` has no default border.
     */
    @Test
    fun `omits border on checked OutlinedIconToggleButton`(psi: PsiTestEnvironment) {
        val button = handleButton(psi, "OutlinedIconToggleButton(checked = true, onCheckedChange = {}) { Text(\"Icon\") }")

        assertEquals(IrValue.Absent, button.style.border)
    }

    /**
     * Checks that the default border of an `OutlinedIconToggleButton` is unknown when `checked` is a variable.
     */
    @Test
    fun `marks border unknown when OutlinedIconToggleButton checked state is a variable`(psi: PsiTestEnvironment) {
        val button = handleButton(psi, "OutlinedIconToggleButton(checked = isChecked, onCheckedChange = {}) { Text(\"Icon\") }")

        assertIs<IrValue.Unknown>(button.style.border)
    }

    /**
     * Checks the default corner radius of the FAB variants in Material 3 1.4.0.
     */
    @ParameterizedTest(name = "gives {0} a default corner radius of {1}dp")
    @CsvSource(
        "FloatingActionButton, 16.0",
        "SmallFloatingActionButton, 12.0",
        "LargeFloatingActionButton, 28.0",
        "ExtendedFloatingActionButton, 16.0"
    )
    fun `gives FAB variants their default corner radius`(calleeName: String, expectedDp: Float, psi: PsiTestEnvironment) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Add\") }")

        assertEquals(CornerRadius.all(expectedDp), button.style.cornerRadius.knownValue())
    }

    /**
     * Checks that every FAB variant and transparent icon button gets the role the comparison recognises it by,
     * while other buttons get none.
     */
    @ParameterizedTest(name = "{0} has role {1}")
    @CsvSource(
        "FloatingActionButton, FLOATING_ACTION_BUTTON",
        "SmallFloatingActionButton, FLOATING_ACTION_BUTTON",
        "LargeFloatingActionButton, FLOATING_ACTION_BUTTON",
        "ExtendedFloatingActionButton, FLOATING_ACTION_BUTTON",
        "IconButton, ICON_BUTTON",
        "Button,"
    )
    fun `gives buttons their role`(calleeName: String, expected: ContainerRole?, psi: PsiTestEnvironment) {
        assertEquals(expected, handleButton(psi, "$calleeName(onClick = {}) { Text(\"Add\") }").role)
    }

    /**
     * Checks that buttons which centre their content in a fixed or minimum size, such as FABs and
     * icon buttons with a visible container, have an unknown inset on every edge.
     */
    @ParameterizedTest(name = "marks default padding unknown on every edge for {0}")
    @CsvSource(
        "FloatingActionButton, onClick = {}",
        "SmallFloatingActionButton, onClick = {}",
        "LargeFloatingActionButton, onClick = {}",
        "FilledIconButton, onClick = {}",
        "FilledTonalIconButton, onClick = {}",
        "OutlinedIconButton, onClick = {}",
        "FilledIconToggleButton, 'checked = false, onCheckedChange = {}'",
        "FilledTonalIconToggleButton, 'checked = false, onCheckedChange = {}'",
        "OutlinedIconToggleButton, 'checked = false, onCheckedChange = {}'"
    )
    fun `marks default padding unknown on every edge for centred buttons`(
        calleeName: String,
        args: String,
        psi: PsiTestEnvironment
    ) {
        val padding = assertNotNull(handleButton(psi, "$calleeName($args) { Text(\"Icon\") }").padding.knownValue())

        assertEquals(
            List(PaddingEdge.entries.size) { true },
            PaddingEdge.entries.map { padding.effectiveDp(it) is IrValue.Unknown }
        )
    }

    /**
     * Checks the horizontal default padding of `ExtendedFloatingActionButton` for its two overloads
     * and the `expanded` argument.
     */
    @ParameterizedTest(name = "gives ExtendedFloatingActionButton({0}) {1}dp start and {2}dp end padding")
    @CsvSource(
        "'onClick = {}', 20.0, 20.0",
        "'text = { Text(\"Add\") }, icon = { Text(\"+\") }, onClick = {}', 16.0, 20.0",
        "'text = { Text(\"Add\") }, icon = { Text(\"+\") }, onClick = {}, expanded = false', 0.0, 0.0"
    )
    fun `applies default horizontal padding for ExtendedFloatingActionButton`(
        args: String,
        expectedStartDp: Float,
        expectedEndDp: Float,
        psi: PsiTestEnvironment
    ) {
        val padding = assertNotNull(handleButton(psi, "ExtendedFloatingActionButton($args) { Text(\"Add\") }").padding.knownValue())

        assertEquals(
            listOf(IrValue.Known(expectedStartDp), IrValue.Known(expectedEndDp)),
            listOf(padding.effectiveDp(PaddingEdge.START), padding.effectiveDp(PaddingEdge.END))
        )
    }

    /**
     * Checks that the start inset of the text and icon `ExtendedFloatingActionButton` is unknown
     * when `expanded` is a variable.
     */
    @Test
    fun `marks ExtendedFloatingActionButton start padding unknown when expanded is a variable`(psi: PsiTestEnvironment) {
        val button = handleButton(
            psi,
            "ExtendedFloatingActionButton(text = { Text(\"Add\") }, icon = { Text(\"+\") }, onClick = {}, expanded = isExpanded)"
        )

        assertIs<IrValue.Unknown>(assertNotNull(button.padding.knownValue()).effectiveDp(PaddingEdge.START))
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
     * centres the label in a minimum height (40dp, or 56dp for `ExtendedFloatingActionButton`)
     * instead of applying a content padding as is.
     */
    @ParameterizedTest(name = "marks default vertical padding unknown for {0}")
    @ValueSource(strings = ["Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton", "ExtendedFloatingActionButton"])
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
     * Checks the default size of a button with a single `Icon` in Material 3 1.4.0: the 48dp touch
     * target of a transparent icon button, the 40dp container of an icon button with a visible
     * container, and the minimum size of the FAB variants.
     */
    @ParameterizedTest(name = "gives {0} with a single Icon a {2}dp default size")
    @CsvSource(
        "IconButton, onClick = {}, 48.0",
        "IconToggleButton, 'checked = false, onCheckedChange = {}', 48.0",
        "FilledIconButton, onClick = {}, 40.0",
        "FilledTonalIconButton, onClick = {}, 40.0",
        "OutlinedIconButton, onClick = {}, 40.0",
        "FilledIconToggleButton, 'checked = false, onCheckedChange = {}', 40.0",
        "FilledTonalIconToggleButton, 'checked = false, onCheckedChange = {}', 40.0",
        "OutlinedIconToggleButton, 'checked = false, onCheckedChange = {}', 40.0",
        "FloatingActionButton, onClick = {}, 56.0",
        "SmallFloatingActionButton, onClick = {}, 40.0",
        "LargeFloatingActionButton, onClick = {}, 96.0"
    )
    fun `gives single-icon buttons their default size`(
        calleeName: String,
        args: String,
        expectedDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val button = transformButtonScreen(psi, tempDir, "$calleeName($args) { Icon(painter = icon, contentDescription = null) }")

        assertEquals(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(expectedDp)),
                vertical = IrValue.Known(SizingRule.FIXED(expectedDp))
            ),
            button.constraints
        )
    }

    /** Text buttons follow their label but are at least 40dp tall (`ButtonDefaults.MinHeight`). */
    @ParameterizedTest(name = "gives {0} a 40dp minimum height")
    @ValueSource(strings = ["Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton"])
    fun `gives text buttons a 40dp minimum height`(calleeName: String, psi: PsiTestEnvironment) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Save\") }")

        assertEquals(40f, button.constraints.minHeight.knownValue()?.valueDp?.knownValue())
    }

    /** A `heightIn` bound on the call replaces the button's own minimum height. */
    @Test
    fun `replaces the button minimum height with heightIn from the call`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val button = transformButtonScreen(psi, tempDir, "Button(onClick = {}, modifier = Modifier.heightIn(min = 56.dp)) { Text(\"Save\") }")

        assertEquals(56f, button.constraints.minHeight.knownValue()?.valueDp?.knownValue())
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

    /**
     * Text buttons reserve the 48dp Material touch target, and their default padding keeps the 8dp
     * top and bottom of `ButtonDefaults.ContentPadding` in the layout.
     */
    @ParameterizedTest(name = "{0} reserves 48dp and an 8dp layout inset")
    @ValueSource(strings = ["Button", "TextButton"])
    fun `gives text buttons a 48dp touch target and an 8dp layout inset`(calleeName: String, psi: PsiTestEnvironment) {
        val button = handleButton(psi, "$calleeName(onClick = {}) { Text(\"Save\") }")

        val inset = button.padding.knownValue()?.layoutDp(PaddingEdge.TOP)?.knownValue()
        assertEquals(48f to 8f, button.constraints.minimumInteractiveSizeDp.knownValue() to inset)
    }

    /**
     * Verifies that `ExtendedFloatingActionButton` with `text` and `icon` slots extracts the icon
     * followed by the text with Material 3's 12dp gap regardless of argument order.
     */
    @Test
    fun `extracts icon and text slots with 12dp spacing on ExtendedFloatingActionButton`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ExtendedFabScreen.kt",
            """
            package test
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Add
            import androidx.compose.material3.ExtendedFloatingActionButton
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ExtendedFabScreen() {
                ExtendedFloatingActionButton(
                    text = { Text("Create trip") },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    onClick = {}
                )
            }
            """
        )

        val fab = assertIs<ContainerNode>(root)
        assertEquals(2, fab.children.size)
        assertIs<alanna.core.ir.LeafNode>(fab.children[0])
        assertEquals("Create trip", assertIs<TextNode>(fab.children[1]).text)
        assertEquals(IrValue.Known(alanna.core.ir.Spacing.Uniform(12f)), fab.spacing)
    }

    /**
     * Verifies that `TextButton` carries `ContainerRole.TEXT_BUTTON` and omits container background
     * by default, while preserving an explicit containerColor when provided.
     */
    @Test
    fun `marks TextButton with TEXT_BUTTON role and absent default background`(psi: PsiTestEnvironment) {
        val defaultButton = handleButton(psi, "TextButton(onClick = {}) { Text(\"OK\") }")
        val coloredButton = handleButton(
            psi,
            "TextButton(onClick = {}, colors = ButtonDefaults.textButtonColors(containerColor = Color(0xFF112233))) { Text(\"OK\") }"
        )

        assertEquals(ContainerRole.TEXT_BUTTON, defaultButton.role)
        assertEquals(IrValue.Absent, defaultButton.style.background)
        assertEquals(ContainerRole.TEXT_BUTTON, coloredButton.role)
        assertEquals(IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF112233"))), coloredButton.style.background)
    }

    /**
     * Verifies that Material 3 text buttons get their 58dp minimum width and
     * `ExtendedFloatingActionButton` gets its 56dp minimum height.
     */
    @Test
    fun `sets 58dp minWidth on Button and 56dp minHeight on ExtendedFloatingActionButton`(psi: PsiTestEnvironment) {
        val button = handleButton(psi, "Button(onClick = {}) { Text(\"OK\") }")
        val extendedFab = handleButton(psi, "ExtendedFloatingActionButton(onClick = {}) { Text(\"Add\") }")

        assertEquals(IrValue.Known(alanna.core.ir.DimensionValue.Literal(58f)), button.constraints.minWidth)
        assertEquals(IrValue.Known(alanna.core.ir.DimensionValue.Literal(40f)), button.constraints.minHeight)
        assertEquals(IrValue.Known(alanna.core.ir.DimensionValue.Literal(56f)), extendedFab.constraints.minHeight)
    }
}
