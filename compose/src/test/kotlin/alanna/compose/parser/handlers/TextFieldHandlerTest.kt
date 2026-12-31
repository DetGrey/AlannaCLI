package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [TextFieldHandler], verifying placeholder/label extraction, leading/trailing icons,
 * and outline styling across `TextField` and `OutlinedTextField`.
 */
@ExtendWith(PsiTestExtension::class)
class TextFieldHandlerTest {

    private val handler = TextFieldHandler()

    /**
     * Checks that the handler transforms text field variants into horizontal container.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with HORIZONTAL direction and START alignment")
    @ValueSource(strings = ["TextField", "OutlinedTextField"])
    fun `transforms text field variants into horizontal container`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    value = "",
                    onValueChange = {},
                    placeholder = { Text("Enter text...") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(calleeName, field.name)
        assertEquals(LayoutDirection.HORIZONTAL, field.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)), field.alignment)
        assertEquals(1, field.children.size)
        val text = assertIs<TextNode>(field.children.first())
        assertEquals("Enter text...", text.text)
    }

    /**
     * Checks that the handler extracts label slot when placeholder is absent.
     */
    @Test
    fun `extracts label slot when placeholder is absent`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LabelScreen.kt",
            """
            package test
            import androidx.compose.material3.TextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LabelScreen() {
                TextField(
                    value = "",
                    onValueChange = {},
                    label = { Text("Email Address") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(1, field.children.size)
        val text = assertIs<TextNode>(field.children.first())
        assertEquals("Email Address", text.text)
    }

    /**
     * Checks that the handler extracts leading and trailing icons in sequential order around placeholder.
     */
    @Test
    fun `extracts leading and trailing icons in sequential order around placeholder`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "IconFieldScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun IconFieldScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    leadingIcon = { Icon() },
                    placeholder = { Text("Search...") },
                    trailingIcon = { Icon() }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(3, field.children.size)
        val leadingIcon = assertIs<LeafNode>(field.children[0])
        val placeholderText = assertIs<TextNode>(field.children[1])
        val trailingIcon = assertIs<LeafNode>(field.children[2])

        assertEquals("Icon", leadingIcon.name)
        assertEquals("Search...", placeholderText.text)
        assertEquals("Icon", trailingIcon.name)
    }

    /**
     * Checks that the focus dependent border of an `OutlinedTextField` stays unknown.
     */
    @Test
    fun `OutlinedTextField keeps focus dependent border unknown`(
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, """OutlinedTextField(value = "", onValueChange = {}, placeholder = { Text("Input") })""").single()

        val field = assertIs<ContainerNode>(root)
        assertIs<IrValue.Unknown>(field.style.border)
    }

    /**
     * Verifies that a text field without a `shape` argument gets the `extraSmall` corners of Material 3, or of
     * the project's theme. The filled variants are only rounded at the top.
     */
    @ParameterizedTest(name = "{0} with theme radius {1} -> top {2}dp, bottom {3}dp")
    @CsvSource(
        "OutlinedTextField, , 4, 4",
        "OutlinedSecureTextField, , 4, 4",
        "TextField, , 4, 0",
        "SecureTextField, , 4, 0",
        "OutlinedTextField, 10, 10, 10",
        "TextField, 10, 10, 0"
    )
    fun `uses extraSmall theme shape as default corner radius`(
        calleeName: String,
        themeRadiusDp: Float?,
        topDp: Float,
        bottomDp: Float,
        psi: PsiTestEnvironment
    ) {
        val themeTokens = ThemeTokensMap(shapes = themeRadiusDp?.let { mapOf("extraSmall" to CornerRadius.all(it)) }.orEmpty())

        val field = psi.handleCall(handler, "$calleeName(value = \"\", onValueChange = {})", themeTokens).single()

        val top = IrValue.Known(topDp)
        val bottom = IrValue.Known(bottomDp)
        assertEquals(CornerRadius(top, top, bottom, bottom), field.style.cornerRadius.knownValue())
    }

    /**
     * Verifies that the default corners are not used when a project's own modifier, which is not read, may round
     * the field, or when `colors` may make the field transparent.
     */
    @ParameterizedTest
    @CsvSource(
        "TextField, modifier = Modifier.inputField()",
        "OutlinedTextField, modifier = Modifier.inputField()",
        "TextField, colors = transparentColors()",
        "OutlinedTextField, colors = transparentColors()"
    )
    fun `field with unread modifier or own colors has unknown corner radius`(
        calleeName: String,
        argument: String,
        psi: PsiTestEnvironment
    ) {
        val field = psi.handleCall(handler, "$calleeName(value = \"\", onValueChange = {}, $argument)").single()

        assertIs<IrValue.Unknown>(field.style.cornerRadius)
    }

    /**
     * Verifies that the Material 3 corners are not used when the theme sets its own `extraSmall`, which could not
     * be read.
     */
    @Test
    fun `field with unreadable theme shape has unknown corner radius`(psi: PsiTestEnvironment) {
        val themeTokens = ThemeTokensMap(unreadableShapes = setOf("extraSmall"))

        val field = psi.handleCall(handler, """OutlinedTextField(value = "", onValueChange = {})""", themeTokens).single()

        assertIs<IrValue.Unknown>(field.style.cornerRadius)
    }

    /**
     * Verifies that a written `shape` replaces the default corners.
     */
    @Test
    fun `written shape replaces default corner radius`(psi: PsiTestEnvironment) {
        val field = psi.handleCall(
            handler, """TextField(value = "", onValueChange = {}, shape = RoundedCornerShape(12.dp))"""
        ).single()

        assertEquals(CornerRadius.all(12f), field.style.cornerRadius.knownValue())
    }

    /**
     * Verifies that a filled field stays unknown when the theme sets `extraSmall` to `CircleShape`, because a
     * shape that is only round at the top has no dp value.
     */
    @Test
    fun `filled field with circular theme shape has unknown corner radius`(psi: PsiTestEnvironment) {
        val themeTokens = ThemeTokensMap(shapes = mapOf("extraSmall" to CornerRadius.Circular))

        val field = psi.handleCall(handler, """TextField(value = "", onValueChange = {})""", themeTokens).single()

        assertIs<IrValue.Unknown>(field.style.cornerRadius)
    }

    /**
     * Verifies that a filled OutlinedTextField with a static value and label emits a vertical
     * container with the label above the value text and unknown internal spacing.
     */
    @Test
    fun `emits vertical label and value stack for filled text field without icons`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FilledTextFieldScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FilledTextFieldScreen() {
                OutlinedTextField(
                    value = "alex@example.com",
                    onValueChange = {},
                    label = { Text("Email") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, field.direction.knownValue())
        assertIs<IrValue.Unknown>(field.spacing)
        assertEquals(2, field.children.size)
        assertEquals("Email", assertIs<TextNode>(field.children[0]).text)
        assertEquals("alex@example.com", assertIs<TextNode>(field.children[1]).text)
    }

    /**
     * Verifies that a dynamic-value text field with a conditional label emits a ChoiceNode with
     * both the filled vertical layout and the empty single-text layout.
     */
    @Test
    fun `emits filled and empty choice for dynamic value with conditional label`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ConditionalLabelScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ConditionalLabelScreen(email: String, showLabel: Boolean) {
                OutlinedTextField(
                    value = email,
                    onValueChange = {},
                    label = if (showLabel) { { Text("Email") } } else null
                )
            }
            """
        )

        val choice = assertIs<ChoiceNode>(root)
        assertEquals(2, choice.branches.size)
        val filled = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        assertEquals(LayoutDirection.VERTICAL, filled.direction.knownValue())
        assertEquals(2, filled.children.size)
        assertEquals("Email", assertIs<TextNode>(filled.children[0]).text)
        val empty = assertIs<ContainerNode>(choice.branches[1].nodes.single())
        assertEquals(LayoutDirection.HORIZONTAL, empty.direction.knownValue())
        assertEquals(1, empty.children.size)
    }

    /**
     * Verifies that `prefix` and `suffix` slots are included around the text in single-text layout.
     */
    @Test
    fun `includes prefix and suffix around text in single-text layout`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PrefixSuffixScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun PrefixSuffixScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    prefix = { Text("kr") },
                    placeholder = { Text("0") },
                    suffix = { Text(".00") }
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(listOf("kr", "0", ".00"), field.children.map { assertIs<TextNode>(it).text })
    }

    /**
     * Verifies that `supportingText` wraps the input box and supporting text in an undecorated
     * outer vertical container while keeping the field's style on the inner input box.
     */
    @Test
    fun `wraps field and supportingText in outer vertical container while keeping style on input box`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SupportingTextScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun SupportingTextScreen() {
                OutlinedTextField(
                    value = "42",
                    onValueChange = {},
                    label = { Text("Amount") },
                    prefix = { Text("$") },
                    supportingText = { Text("Required") }
                )
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, wrapper.direction.knownValue())
        assertEquals(IrValue.Absent, wrapper.style.background)
        assertEquals(IrValue.Absent, wrapper.style.border)
        assertEquals(2, wrapper.children.size)

        val inputBox = assertIs<ContainerNode>(wrapper.children[0])
        assertEquals(IrValue.Known(alanna.core.ir.SizingRule.FILL()), inputBox.constraints.horizontal)
        assertIs<IrValue.Unknown>(inputBox.style.border)
        assertEquals("Amount", assertIs<TextNode>(inputBox.children[0]).text)
        val valueRow = assertIs<ContainerNode>(inputBox.children[1])
        assertEquals(listOf("$", "42"), valueRow.children.map { assertIs<TextNode>(it).text })

        val supporting = assertIs<TextNode>(wrapper.children[1])
        assertEquals("Required", supporting.text)
    }

    /** Transforms a screen whose root is [call]. */
    private fun transform(psi: PsiTestEnvironment, tempDir: Path, call: String): LayoutNode =
        psi.createAndTransform(tempDir, "FieldScreen.kt", """
            @Composable
            fun FieldScreen() {
                $call
            }
        """)

    /** Reads the minimum width and height of [node] in dp. */
    private fun minimumSize(node: LayoutNode): Pair<Float?, Float?> =
        node.constraints.minWidth.knownValue()?.valueDp?.knownValue() to node.constraints.minHeight.knownValue()?.valueDp?.knownValue()

    /** A field is at least 280dp x 56dp, so a 48dp tall design field is still reported. */
    @ParameterizedTest(name = "{0} is at least 280dp x 56dp")
    @ValueSource(strings = ["TextField", "OutlinedTextField"])
    fun `gives the field the Material minimum size`(calleeName: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val field = transform(psi, tempDir, "$calleeName(value = \"A\", onValueChange = {}, label = { Text(\"L\") })")

        assertEquals(280f to 56f, minimumSize(field))
    }

    /** Both the filled and the empty state of a field with a dynamic value get the minimum size. */
    @Test
    fun `gives both states of a dynamic field the minimum size`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val choice = assertIs<ChoiceNode>(
            transform(psi, tempDir, "TextField(value = name, onValueChange = {}, label = { Text(\"L\") })")
        )

        assertEquals(listOf(280f to 56f, 280f to 56f), choice.branches.map { minimumSize(it.nodes.single()) })
    }

    /** The minimum size belongs to the input box and not to the layer that also holds `supportingText`. */
    @Test
    fun `keeps the minimum size off the supportingText wrapper`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val wrapper = assertIs<ContainerNode>(
            transform(psi, tempDir, "TextField(value = \"A\", onValueChange = {}, supportingText = { Text(\"Help\") })")
        )

        assertEquals(
            listOf(null to null, 280f to 56f),
            listOf(minimumSize(wrapper), minimumSize(wrapper.children.first()))
        )
    }

    /** `Modifier.heightIn(min = 40.dp)` replaces the 56dp default. */
    @Test
    fun `lets a modifier replace the minimum height`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val field = transform(psi, tempDir, "TextField(value = \"A\", onValueChange = {}, modifier = Modifier.heightIn(min = 40.dp))")

        assertEquals(280f to 40f, minimumSize(field))
    }

    /** The gap between text and icons of an empty field is set by Material and is not read as 0dp. */
    @Test
    fun `keeps the spacing of an empty field unknown`(psi: PsiTestEnvironment) {
        val field = assertIs<ContainerNode>(psi.handleCall(handler, "TextField(value = \"\", onValueChange = {})").single())

        assertIs<IrValue.Unknown>(field.spacing)
    }

    /**
     * The text takes the free width only when a trailing icon follows it, in the empty state (text
     * directly in the row) and in the filled state (label and value in a column).
     */
    @ParameterizedTest(name = "value={0}, {1} -> fills {2}")
    @CsvSource(
        "'', trailingIcon, true",
        "A, trailingIcon, true",
        "'', leadingIcon, false",
        "A, leadingIcon, false"
    )
    fun `lets the text fill the free width only before a trailing icon`(
        value: String,
        iconSlot: String,
        fills: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val field = assertIs<ContainerNode>(
            transform(psi, tempDir, "TextField(value = \"$value\", onValueChange = {}, label = { Text(\"L\") }, $iconSlot = { Icon() })")
        )

        val text = field.children.single { it !is LeafNode }
        assertEquals(fills, text.constraints.weight is IrValue.Known)
    }

    /** Returns the texts in [node] from top to bottom. */
    private fun textsIn(node: LayoutNode): List<String?> = when (node) {
        is TextNode -> listOf(node.text)
        is ContainerNode -> node.children.flatMap(::textsIn)
        else -> emptyList()
    }

    /** A label written in a local value, or chosen by a condition whose result is known, is read like a direct one. */
    @ParameterizedTest(name = "{0} -> {2}")
    @CsvSource(
        delimiter = ';',
        value = [
            "local value; val slot: (@Composable () -> Unit)? = if (isNamed()) { { Text(\"L\") } } else null; L|A",
            "true condition; val slot = if (true) { { Text(\"L\") } } else { { Text(\"Other\") } }; L|A",
            "false condition; val slot = if (false) { { Text(\"L\") } } else null; A"
        ]
    )
    fun `reads a label from a local value`(case: String, declaration: String, texts: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val field = transform(psi, tempDir, """
            $declaration
            TextField(value = "A", onValueChange = {}, label = slot)
        """)

        assertEquals(texts.split("|"), textsIn(field), case)
    }

    /** Without a label, a changing value is shown instead of the placeholder, and the filled field comes first. */
    @Test
    fun `gives a field without a label a filled and an empty state`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val field = assertIs<ChoiceNode>(
            transform(psi, tempDir, "TextField(value = title, onValueChange = {}, placeholder = { Text(\"Title\") })")
        )

        assertEquals(listOf(listOf("title"), listOf("Title")), field.branches.map { branch -> branch.nodes.flatMap(::textsIn) })
    }

    /** The value can be empty, and then the field shows nothing. */
    @Test
    fun `keeps the value of a field without a label and a placeholder as optional`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val field = assertIs<ContainerNode>(transform(psi, tempDir, "TextField(value = title, onValueChange = {})"))

        assertEquals(listOf("title" to true), field.children.map { (it as TextNode).text to it.isOptional })
    }

    /** `:diff` recognises a text field on its role, so every state of the input box has it. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = [
        "TextField(value = \"\", onValueChange = {}, label = { Text(\"L\") })",
        "TextField(value = \"A\", onValueChange = {}, label = { Text(\"L\") })",
        "OutlinedTextField(value = \"A\", onValueChange = {}, label = { Text(\"L\") }, leadingIcon = { Icon() })"
    ])
    fun `marks the input box as a text field`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        assertEquals(ContainerRole.TEXT_FIELD, assertIs<ContainerNode>(transform(psi, tempDir, call)).role)
    }
}
