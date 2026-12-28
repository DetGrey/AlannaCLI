package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownValue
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
 * Tests when the Material 3 default corners of a component are used, across the handlers that have such a default.
 */
@ExtendWith(PsiTestExtension::class)
class DefaultCornerRadiusTest {

    /**
     * Verifies that the default is left out when a project's own modifier, which is not read, may round the component.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Card(modifier = Modifier.rounded()) { Text(\"A\") }",
            "FloatingActionButton(onClick = {}, modifier = Modifier.rounded()) { Text(\"A\") }",
            "AssistChip(onClick = {}, label = { Text(\"A\") }, modifier = Modifier.rounded())",
            "Snackbar(modifier = Modifier.rounded()) { Text(\"A\") }",
            "Badge(modifier = Modifier.rounded()) { Text(\"3\") }",
            "PlainTooltip(modifier = Modifier.rounded()) { Text(\"A\") }",
            "AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text(\"A\") }, modifier = Modifier.rounded())"
        ]
    )
    fun `leaves out default corners behind an unread modifier`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        assertIs<IrValue.Unknown>(transform(call, psi, tempDir).style.cornerRadius)
    }

    /**
     * Verifies that a modifier that was read, and does not round the component, keeps the default.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Card(modifier = Modifier.fillMaxWidth()) { Text(\"A\") }",
            "Badge(modifier = Modifier.fillMaxWidth()) { Text(\"3\") }",
            "AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text(\"A\") }, modifier = Modifier.fillMaxWidth())"
        ]
    )
    fun `keeps default corners behind a modifier that was read`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        assertNotNull(transform(call, psi, tempDir).style.cornerRadius.knownValue())
    }

    /**
     * Verifies that a component without a `shape` argument follows the theme shape it uses in Material 3, and has
     * unknown corners when the theme sets that shape to a value that could not be read.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Card { Text(\"A\") } | medium",
            "OutlinedCard { Text(\"A\") } | medium",
            "FloatingActionButton(onClick = {}) { Text(\"A\") } | large",
            "SmallFloatingActionButton(onClick = {}) { Text(\"A\") } | medium",
            "LargeFloatingActionButton(onClick = {}) { Text(\"A\") } | extraLarge",
            "AssistChip(onClick = {}, label = { Text(\"A\") }) | small",
            "Snackbar { Text(\"A\") } | extraSmall",
            "AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text(\"A\") }) | extraLarge",
            "DatePickerDialog(onDismissRequest = {}, confirmButton = {}) { Text(\"A\") } | extraLarge",
            "RichTooltip { Text(\"A\") } | medium",
            "PlainTooltip { Text(\"A\") } | extraSmall",
            "DockedSearchBar(inputField = { Text(\"A\") }, expanded = false, onExpandedChange = {}) {} | extraLarge"
        ]
    )
    fun `follows the theme shape of the component`(call: String, shapeName: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val ownShape = ThemeTokensMap(shapes = mapOf(shapeName to CornerRadius.all(5f)))
        val unreadableShape = ThemeTokensMap(unreadableShapes = setOf(shapeName))

        val radii = listOf(ownShape, unreadableShape).map { transform(call, psi, tempDir, it).style.cornerRadius.knownValue() }

        assertEquals(listOf(CornerRadius.all(5f), null), radii)
    }

    /**
     * Verifies that a component whose corners are not a theme shape stays the same when the theme sets every shape.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Button(onClick = {}) { Text(\"A\") }",
            "Surface { Text(\"A\") }",
            "SearchBar(inputField = { Text(\"A\") }, expanded = false, onExpandedChange = {}) {}"
        ]
    )
    fun `ignores theme shapes the component does not use`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val ownShapes = ThemeTokensMap(
            shapes = listOf("extraSmall", "small", "medium", "large", "extraLarge").associateWith { CornerRadius.all(5f) }
        )

        assertEquals(transform(call, psi, tempDir).style.cornerRadius, transform(call, psi, tempDir, ownShapes).style.cornerRadius)
    }

    /**
     * Verifies that a written `shape` is used, also when the modifier could not be read.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Card(shape = RoundedCornerShape(6.dp), modifier = Modifier.rounded()) { Text(\"A\") }",
            "AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text(\"A\") }, shape = RoundedCornerShape(6.dp))",
            "DatePickerDialog(onDismissRequest = {}, confirmButton = {}, shape = RoundedCornerShape(6.dp)) { Text(\"A\") }",
            "PlainTooltip(shape = RoundedCornerShape(6.dp)) { Text(\"A\") }",
            "RichTooltip(shape = RoundedCornerShape(6.dp)) { Text(\"A\") }"
        ]
    )
    fun `reads a written shape`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        assertEquals(CornerRadius.all(6f), transform(call, psi, tempDir).style.cornerRadius.knownValue())
    }

    private fun transform(call: String, psi: PsiTestEnvironment, tempDir: Path, theme: ThemeTokensMap? = null): LayoutNode =
        psi.createAndTransform(tempDir, "Component.kt", "@Composable\nfun Component() {\n    $call\n}", theme)
}
