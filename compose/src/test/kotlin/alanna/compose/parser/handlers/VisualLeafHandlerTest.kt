package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [VisualLeafHandler], verifying transformation of visual leaf composables,
 * selection controls, and `Icon` foreground `tint` extraction.
 */
@ExtendWith(PsiTestExtension::class)
class VisualLeafHandlerTest {

    private val handler = VisualLeafHandler()

    /** Theme with only the `error` color, used to check tint resolution. */
    private val errorTheme = ThemeTokensMap(
        light = mapOf("error" to "#FFB00020"),
        dark = mapOf("error" to "#FFCF6679")
    )

    /**
     * Verifies that visual leaf composables transform into a LeafNode with the expected LeafKind.
     */
    @ParameterizedTest(name = "transforms {0} into LeafNode with LeafKind {1}")
    @CsvSource(
        "Icon, ICON",
        "Image, IMAGE",
        "Spacer, SPACER",
        "Divider, DIVIDER",
        "HorizontalDivider, DIVIDER",
        "VerticalDivider, DIVIDER",
        "Canvas, GENERIC"
    )
    fun `transforms visual leaf composables into LeafNode with corresponding kind`(
        calleeName: String,
        expectedKind: LeafKind,
        psi: PsiTestEnvironment
    ) {
        val nodes = psi.handleCall(handler, "$calleeName()", errorTheme)
        val leaf = assertIs<LeafNode>(nodes.single())

        assertEquals(expectedKind, leaf.kind)
        assertEquals(calleeName, leaf.name)
    }

    /**
     * Verifies that only a leaf whose content the code draws itself is marked as a free drawing.
     */
    @ParameterizedTest(name = "{0} is a free drawing: {1}")
    @CsvSource("Canvas, true", "Image, false")
    fun `marks a canvas as a free drawing`(calleeName: String, expected: Boolean, psi: PsiTestEnvironment) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "$calleeName()", errorTheme).single())

        assertEquals(expected, leaf.isFreeDrawing)
    }

    /**
     * Verifies that each selection control gets its Material 3 size without a size modifier.
     */
    @ParameterizedTest(name = "{0} is {1}dp x {2}dp")
    @CsvSource(
        "'Checkbox(checked, {})', 24, 24",
        "'TriStateCheckbox(state, {})', 24, 24",
        "'RadioButton(selected, {})', 24, 24",
        "'Switch(checked, {})', 52, 32"
    )
    fun `gives selection controls their Material 3 size`(
        callCode: String,
        widthDp: Float,
        heightDp: Float,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, callCode, errorTheme).single())

        assertEquals(IrValue.Known(SizingRule.FIXED(widthDp)), leaf.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(heightDp)), leaf.constraints.vertical)
    }

    /**
     * Verifies that a selection control gets a 48dp touch target only when its click handler is not
     * `null`, and an unknown one when the handler cannot be followed.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "'Checkbox(checked, onCheckedChange = { on = it })', known",
        "'RadioButton(selected, ::select)', known",
        "'Switch(checked, onCheckedChange = null)', absent",
        "'TriStateCheckbox(state, onClick = handler)', unknown",
        "'Checkbox()', unknown"
    )
    fun `gives clickable selection controls a touch target`(
        callCode: String,
        expected: String,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, callCode, errorTheme).single())

        val touchTarget = leaf.constraints.minimumInteractiveSizeDp
        when (expected) {
            "known" -> assertEquals(IrValue.Known(48f), touchTarget)
            "absent" -> assertEquals(IrValue.Absent, touchTarget)
            else -> assertIs<IrValue.Unknown>(touchTarget)
        }
    }

    /**
     * Verifies that `Icon` extracts `tint` across literals, alpha copies, MaterialTheme tokens,
     * custom color references, explicit `Color.Unspecified`, omitted defaults, and unreadable expressions.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("iconTintCases")
    fun `extracts Icon tint into LeafNode tint`(
        description: String,
        callCode: String,
        expectedTint: IrValue<ColorValue>,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, callCode, errorTheme).single())

        assertEquals(expectedTint, leaf.tint)
    }

    /**
     * Verifies that non-Icon leaf composables keep `tint` as [IrValue.Absent].
     */
    @Test
    fun `keeps tint Absent on non-Icon leaf composables`(
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "Image(painter = iconPainter, contentDescription = null)", errorTheme).single())

        assertEquals(IrValue.Absent, leaf.tint)
    }

    /**
     * Verifies that `HorizontalDivider` defaults to full-width horizontal sizing (`FILL`)
     * while an explicit width modifier overrides it (`FIXED`). `VerticalDivider` gets its 1dp thickness as width.
     */
    @Test
    fun `HorizontalDivider defaults to FILL width and allows explicit width override`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "DividerSizingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.HorizontalDivider
            import androidx.compose.material3.VerticalDivider
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun DividerSizingScreen() {
                Column {
                    HorizontalDivider()
                    HorizontalDivider(modifier = Modifier.width(120.dp))
                    VerticalDivider()
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val defaultHorizontal = assertIs<LeafNode>(column.children[0])
        val fixedHorizontal = assertIs<LeafNode>(column.children[1])
        val vertical = assertIs<LeafNode>(column.children[2])
        assertEquals(IrValue.Known(SizingRule.FILL()), defaultHorizontal.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(120f)), fixedHorizontal.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(1f)), vertical.constraints.horizontal)
    }

    /**
     * Verifies that `Icon` resolves `tint` through a local `val colors = MaterialTheme.colorScheme`
     * alias and `.copy(alpha = ...)`.
     */
    @Test
    fun `extracts Icon tint via local colorScheme alias and copy alpha`(
        psi: PsiTestEnvironment
    ) {
        val colorSchemeInit = psi.parseCall("Holder(MaterialTheme.colorScheme)").valueArguments.single().getArgumentExpression()!!
        val leaf = assertIs<LeafNode>(
            psi.handleCall(
                handler,
                "Icon(Icons.Default.Delete, null, tint = colors.error.copy(alpha = 0.5f))",
                errorTheme,
                localDeclarations = mapOf("colors" to colorSchemeInit)
            ).single()
        )
        assertEquals(
            IrValue.Known(
                ColorValue.TokenRef(
                    name = "error",
                    resolvedHex = IrValue.Known("#80B00020"),
                    resolvedDarkHex = IrValue.Known("#80CF6679")
                )
            ),
            leaf.tint
        )
    }

    companion object {
        /**
         * Provides `Icon` call variations and their expected [LeafNode.tint] values.
         */
        @JvmStatic
        fun iconTintCases(): List<Arguments> = listOf(
            Arguments.of(
                "omitted tint defaults to inherited LocalContentColor",
                "Icon(imageVector = Icons.Default.Delete, contentDescription = \"Delete\")",
                IrValue.Unknown("Icon tint is inherited from LocalContentColor")
            ),
            Arguments.of(
                "explicit LocalContentColor.current stays unknown",
                "Icon(Icons.Default.Delete, null, tint = LocalContentColor.current)",
                IrValue.Unknown("Icon tint is inherited from LocalContentColor")
            ),
            Arguments.of(
                "Color.Unspecified disables tinting (Absent)",
                "Icon(Icons.Default.Delete, null, tint = Color.Unspecified)",
                IrValue.Absent
            ),
            Arguments.of(
                "standard Color literal",
                "Icon(Icons.Default.Delete, null, tint = Color.Red)",
                IrValue.Known(ColorValue.Literal("#FFFF0000"))
            ),
            Arguments.of(
                "hex Color literal",
                "Icon(Icons.Default.Delete, null, tint = Color(0xFF1E88E5))",
                IrValue.Known(ColorValue.Literal("#FF1E88E5"))
            ),
            Arguments.of(
                "literal Color.copy(alpha) folds alpha into ARGB hex",
                "Icon(Icons.Default.Delete, null, tint = Color.White.copy(alpha = 0.5f))",
                IrValue.Known(ColorValue.Literal("#80FFFFFF"))
            ),
            Arguments.of(
                "MaterialTheme.colorScheme token resolves light and dark hex",
                "Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)",
                IrValue.Known(
                    ColorValue.TokenRef(
                        name = "error",
                        resolvedHex = IrValue.Known("#FFB00020"),
                        resolvedDarkHex = IrValue.Known("#FFCF6679")
                    )
                )
            ),
            Arguments.of(
                "custom Palette token preserves name without guessing theme hex",
                "Icon(Icons.Default.Delete, null, tint = Palette.error)",
                IrValue.Known(ColorValue.TokenRef(name = "error"))
            ),
            Arguments.of(
                "positional 4th tint argument",
                "Icon(Icons.Default.Delete, null, Modifier, Color.Blue)",
                IrValue.Known(ColorValue.Literal("#FF0000FF"))
            ),
            Arguments.of(
                "unreadable function call expression",
                "Icon(Icons.Default.Delete, null, tint = resolveTint())",
                IrValue.Unknown("Icon tint could not be read")
            )
        )
    }

    /**
     * Verifies that `HorizontalDivider` reads its thickness as fixed height: the Material default
     * (`DividerDefaults.Thickness`, 1dp) when omitted, or the given `thickness` argument.
     */
    @ParameterizedTest(name = "HorizontalDivider({0}) has height {1}dp")
    @CsvSource(
        "'', 1.0",
        "'thickness = DividerDefaults.Thickness', 1.0",
        "'thickness = 2.dp', 2.0",
        "'Modifier, 0.5.dp', 0.5"
    )
    fun `reads HorizontalDivider thickness as fixed height`(args: String, expectedDp: Float, psi: PsiTestEnvironment) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "HorizontalDivider($args)", errorTheme).single())
        assertEquals(IrValue.Known(SizingRule.FIXED(expectedDp)), leaf.constraints.vertical)
    }

    /**
     * Verifies that `Icon` gets Material's 24dp icon box when no size is given,
     * and that a size modifier overrides it.
     */
    @ParameterizedTest(name = "Icon({0}) has size {1}dp")
    @CsvSource(
        "'', 24.0",
        "'modifier = Modifier.size(20.dp)', 20.0"
    )
    fun `uses the 24dp Material icon box unless a size is given`(
        args: String,
        expectedDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val separator = if (args.isEmpty()) "" else ", "
        val root = psi.createAndTransform(
            tempDir,
            "IconSizingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.size
            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Info
            import androidx.compose.material3.Icon
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun IconSizingScreen() {
                Column {
                    Icon(Icons.Filled.Info, null$separator$args)
                }
            }
            """
        )

        val icon = assertIs<LeafNode>(assertIs<ContainerNode>(root).children.single())
        val expected = IrValue.Known(SizingRule.FIXED(expectedDp))
        assertEquals(expected to expected, icon.constraints.horizontal to icon.constraints.vertical)
    }

    /** Verifies that `Divider`, the old name of `HorizontalDivider`, gets the same width and thickness. */
    @ParameterizedTest(name = "Divider({0})")
    @ValueSource(strings = ["", "thickness = 2.dp", "modifier = Modifier.width(120.dp)"])
    fun `reads Divider like HorizontalDivider`(args: String, psi: PsiTestEnvironment) {
        val divider = assertIs<LeafNode>(psi.handleCall(handler, "Divider($args)", errorTheme).single())
        val horizontalDivider = assertIs<LeafNode>(psi.handleCall(handler, "HorizontalDivider($args)", errorTheme).single())

        assertEquals(horizontalDivider.constraints, divider.constraints)
    }

    /**
     * Verifies that an unreadable divider thickness stays unknown instead of falling back to 1dp.
     */
    @Test
    fun `keeps unreadable HorizontalDivider thickness unknown`(psi: PsiTestEnvironment) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "HorizontalDivider(thickness = computeThickness())", errorTheme).single())
        assertIs<IrValue.Unknown>(leaf.constraints.vertical)
    }

    /**
     * Verifies that `VerticalDivider` defaults to full height (`FILL`) and 1dp width.
     */
    @Test
    fun `gives VerticalDivider FILL height and default 1dp width`(psi: PsiTestEnvironment) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "VerticalDivider()", errorTheme).single())
        assertEquals(IrValue.Known(SizingRule.FIXED(1f)), leaf.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FILL()), leaf.constraints.vertical)
    }

    /**
     * Verifies that `Icon(painter = ...)` with an unresolvable painter keeps its size unknown
     * instead of assuming 24dp.
     */
    @Test
    fun `keeps unresolvable painterResource Icon size unknown instead of 24dp`(psi: PsiTestEnvironment) {
        val leaf = assertIs<LeafNode>(
            psi.handleCall(handler, "Icon(painter = painterResource(id = iconRes), contentDescription = null)", errorTheme).single()
        )
        assertIs<IrValue.Unknown>(leaf.constraints.horizontal)
        assertIs<IrValue.Unknown>(leaf.constraints.vertical)
    }

    /**
     * Verifies that selection controls are emitted as `LeafKind.CONTROL` with unknown visual style
     * so they can pair against Figma component frames on outer size alone.
     */
    @ParameterizedTest(name = "{0} emits LeafKind.CONTROL")
    @ValueSource(
        strings = [
            "Checkbox(checked = true, onCheckedChange = {})",
            "TriStateCheckbox(state = ToggleableState.On, onClick = {})",
            "RadioButton(selected = true, onClick = {})",
            "Switch(checked = false, onCheckedChange = {})"
        ]
    )
    fun `emits LeafKind CONTROL with unknown visual style for selection controls`(
        code: String,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, code, errorTheme).single())

        assertEquals(LeafKind.CONTROL, leaf.kind)
        assertIs<IrValue.Unknown>(leaf.style.background)
        assertIs<IrValue.Unknown>(leaf.style.border)
        assertIs<IrValue.Unknown>(leaf.style.cornerRadius)
    }

    /**
     * Verifies that progress indicators and sliders emit `LeafKind.CONTROL` with unknown dimensions
     * and unknown visual styling so they pair against composite Figma component frames.
     */
    @ParameterizedTest(name = "{0} emits opaque LeafKind.CONTROL")
    @ValueSource(
        strings = [
            "LinearProgressIndicator(progress = { 0.5f })",
            "CircularProgressIndicator()",
            "Slider(value = 0.5f, onValueChange = {})",
            "RangeSlider(value = 0f..1f, onValueChange = {})"
        ]
    )
    fun `emits opaque LeafKind CONTROL for progress indicators and sliders`(
        code: String,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, code, errorTheme).single())

        assertEquals(LeafKind.CONTROL, leaf.kind)
        assertIs<IrValue.Unknown>(leaf.constraints.horizontal)
        assertIs<IrValue.Unknown>(leaf.constraints.vertical)
        assertIs<IrValue.Unknown>(leaf.style.background)
    }

    /** `ExposedDropdownMenuDefaults.TrailingIcon(expanded)` draws the default 24dp Material icon. */
    @Test
    fun `reads the exposed dropdown trailing icon as a 24dp icon`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "ArrowScreen.kt", """
            @Composable
            fun ArrowScreen() {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = false)
            }
        """)

        val icon = assertIs<LeafNode>(root)
        val size = IrValue.Known(SizingRule.FIXED(24f))
        assertEquals(
            Triple(LeafKind.ICON, size, size),
            Triple(icon.kind, icon.constraints.horizontal, icon.constraints.vertical)
        )
    }

    /** A project's own `TrailingIcon()` is inlined and not read as the Material dropdown arrow. */
    @Test
    fun `keeps a project composable named TrailingIcon`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "OwnIconScreen.kt", """
            @Composable
            fun OwnIconScreen() {
                TrailingIcon()
            }

            @Composable
            private fun TrailingIcon() {
                Text("Own")
            }
        """)

        assertEquals("Own", assertIs<TextNode>(root).text)
    }

    /**
     * Verifies that multi-section picker controls set `isCompositeControl = true`, while single-element
     * opaque controls keep `isCompositeControl = false`.
     */
    @ParameterizedTest(name = "{0} sets isCompositeControl={1}")
    @CsvSource(
        "DatePicker, true",
        "DateRangePicker, true",
        "TimePicker, true",
        "TimeInput, true",
        "Slider, false",
        "LinearProgressIndicator, false"
    )
    fun `marks only picker controls as composite controls`(
        calleeName: String,
        expectedComposite: Boolean,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, "$calleeName(state = state)", errorTheme).single())

        assertEquals(expectedComposite, leaf.isCompositeControl)
    }

    /**
     * Verifies that `Divider`, `HorizontalDivider`, and `VerticalDivider` default to Material 3's
     * `outlineVariant` color, honor an explicit `color` argument, and mark unreadable colors unknown.
     */
    @ParameterizedTest(name = "{0} extracts default and explicit divider color")
    @ValueSource(strings = ["Divider", "HorizontalDivider", "VerticalDivider"])
    fun `extracts default outlineVariant and explicit color on dividers`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val defaultLeaf = assertIs<LeafNode>(psi.handleCall(handler, "$calleeName()", errorTheme).single())
        assertEquals(
            IrValue.Known(alanna.core.ir.BackgroundStyle.Solid(ColorValue.TokenRef("outlineVariant"))),
            defaultLeaf.style.background
        )

        val explicitLeaf = assertIs<LeafNode>(
            psi.handleCall(handler, "$calleeName(color = Color(0xFF112233))", errorTheme).single()
        )
        assertEquals(
            IrValue.Known(alanna.core.ir.BackgroundStyle.Solid(ColorValue.Literal("#FF112233"))),
            explicitLeaf.style.background
        )

        val unknownLeaf = assertIs<LeafNode>(
            psi.handleCall(handler, "$calleeName(color = computeDividerColor())", errorTheme).single()
        )
        assertIs<IrValue.Unknown>(unknownLeaf.style.background)
    }

    /**
     * Verifies that third-party image and animation composables emit `LeafKind.IMAGE`, including
     * when `LottieAnimation` carries a `progress` lambda.
     */
    @ParameterizedTest(name = "{0} emits LeafKind.IMAGE")
    @ValueSource(
        strings = [
            "AsyncImage(model = url, contentDescription = null)",
            "SubcomposeAsyncImage(model = url, contentDescription = null)",
            "GlideImage(model = url, contentDescription = null)",
            "LottieAnimation(composition = comp, progress = { 0.5f })"
        ]
    )
    fun `emits LeafKind IMAGE for third-party image and animation composables`(
        code: String,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, code, errorTheme).single())

        assertEquals(LeafKind.IMAGE, leaf.kind)
    }

    /**
     * Verifies that embedded view and third-party composite UI components emit `LeafKind.CONTROL`
     * with `isCompositeControl = true`, even when carrying a trailing lambda (such as `GoogleMap`
     * markers or `AndroidView` factories).
     */
    @ParameterizedTest(name = "{0} emits composite LeafKind.CONTROL")
    @ValueSource(
        strings = [
            "GoogleMap(cameraPositionState = state) { Marker(state = m) }",
            "AndroidView(factory = { ctx -> WebView(ctx).apply { loadUrl(url) } })",
            "AndroidViewBinding(factory = LayoutBinding::inflate)",
            "PlayerSurface(player = player)",
            "CameraXViewfinder(surfaceRequest = request)",
            "CartesianChartHost(chart = chart, modelProducer = producer)"
        ]
    )
    fun `emits composite LeafKind CONTROL for AndroidView and third-party composite components`(
        code: String,
        psi: PsiTestEnvironment
    ) {
        val leaf = assertIs<LeafNode>(psi.handleCall(handler, code, errorTheme).single())

        assertEquals(LeafKind.CONTROL, leaf.kind)
        assertTrue(leaf.isCompositeControl)
        assertIs<IrValue.Unknown>(leaf.constraints.horizontal)
        assertIs<IrValue.Unknown>(leaf.constraints.vertical)
    }
}
