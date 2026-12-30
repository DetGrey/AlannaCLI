package alanna.compose.parser.modifiers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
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
import kotlin.test.assertTrue

/**
 * Tests for [ModifierChainReader]: chains with an `if` or `when`, and chains that call the project's own
 * modifier functions.
 */
@ExtendWith(PsiTestExtension::class)
class ModifierChainReaderTest {

    private val unknownCondition = IrValue.Unknown("Value depends on a condition")
    private val unreadChain = IrValue.Unknown("Modifier chain could not be fully read")

    /**
     * Transforms a screen whose root is `Box(modifier = [modifier])`.
     *
     * @param statements Code before the `Box`, e.g. a local `val`.
     * @param functions Top-level declarations in the same file, e.g. a modifier function.
     */
    private fun transformBox(
        psi: PsiTestEnvironment,
        directory: Path,
        modifier: String,
        statements: String = "",
        functions: String = ""
    ): ContainerNode {
        val parsed = psi.createAndParse(directory, "BoxScreen.kt", """
package test
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun BoxScreen(active: Boolean, mode: Mode) {
    $statements
    Box(modifier = $modifier) { Text("A") }
}

$functions
""")
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        return assertIs<ContainerNode>(transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3))
    }

    /** The width does not depend on the condition, so it is read in every form a condition can be written in. */
    @ParameterizedTest
    @ValueSource(strings = [
        "Modifier.width(80.dp).then(if (active) Modifier.background(Color.Red) else Modifier)",
        "Modifier.width(80.dp).then(when (mode) { Mode.A -> Modifier.background(Color.Red); else -> Modifier })",
        "Modifier.width(80.dp).then(paint)",
        "if (active) Modifier.width(80.dp).background(Color.Red) else Modifier.width(80.dp)"
    ])
    fun `keeps the width next to a conditional background`(modifier: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val paint = "val paint = if (active) Modifier.background(Color.Red) else Modifier"

        val box = transformBox(psi, tempDir, modifier, statements = paint)

        assertEquals<Pair<Any, Any>>(
            IrValue.Known(SizingRule.FIXED(80f)) to unknownCondition,
            box.constraints.horizontal to box.style.background
        )
    }

    /** A width that only one branch sets, or that differs between the branches, is not known. */
    @ParameterizedTest
    @ValueSource(strings = [
        "Modifier.then(if (active) Modifier.width(80.dp) else Modifier)",
        "Modifier.then(if (active) Modifier.width(80.dp) else Modifier.width(90.dp))",
        "Modifier.then(if (active) Modifier.width(80.dp) else Modifier).fillMaxWidth()"
    ])
    fun `makes a width that depends on the condition unknown`(modifier: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        assertEquals(unknownCondition, transformBox(psi, tempDir, modifier).constraints.horizontal)
    }

    /** Padding that only one branch sets is unknown on its own edges and keeps the others. */
    @Test
    fun `makes only the conditional padding edges unknown`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(
            psi, tempDir, "Modifier.padding(16.dp).then(if (active) Modifier.padding(top = 8.dp) else Modifier)"
        )

        val padding = box.padding.knownValue() ?: PaddingValues()
        assertEquals(
            listOf(IrValue.Unknown("Value depends on a condition"), IrValue.Known(16f)),
            listOf(PaddingEdge.TOP, PaddingEdge.START).map(padding::effectiveDp)
        )
    }

    /** A condition whose value is written in the code runs one branch, so nothing is unknown. */
    @ParameterizedTest(name = "wide = {0} -> {1}dp")
    @CsvSource("true, 80", "false, 90")
    fun `reads only the branch that runs when the condition is known`(
        wide: Boolean,
        width: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val box = transformBox(
            psi, tempDir, "if (wide) Modifier.width(80.dp) else Modifier.width(90.dp)", statements = "val wide = $wide"
        )

        assertEquals(IrValue.Known(SizingRule.FIXED(width)), box.constraints.horizontal)
    }

    /** A positional modifier argument can also be an `if`, whichever branch holds the calls. */
    @Test
    fun `finds a conditional modifier passed by position`(psi: PsiTestEnvironment) {
        val call = psi.parseCall("Icon(painter, null, if (active) Modifier else Modifier.width(80.dp))")

        assertEquals<IrValue<SizingRule>>(unknownCondition, ComposeModifierParser.parse(call, TEST_MATERIAL3).horizontalSizing)
    }

    /**
     * A picture drawn in one branch may be there or not, so no picture is added and the container is marked,
     * which keeps a design picture from being reported as missing.
     */
    @Test
    fun `marks a container that may draw a picture`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(
            psi, tempDir, "Modifier.then(if (active) Modifier.drawBehind { drawImage(photo) } else Modifier)"
        )

        assertEquals(1 to true, box.children.size to box.hasUnreadModifier)
    }

    /** Six independent conditions give 64 variants, which is more than are read. */
    @Test
    fun `leaves a chain with too many conditions unread`(psi: PsiTestEnvironment) {
        val conditions = (1..6).joinToString("") { ".then(if (c$it) Modifier.padding($it.dp) else Modifier)" }
        val call = psi.parseCall("Box(modifier = Modifier.width(80.dp)$conditions)")

        assertEquals(unreadChain, ComposeModifierParser.parse(call, TEST_MATERIAL3).unreadableChain)
    }

    /** The project's own function is read in place of its call, in each form it can be written in. */
    @ParameterizedTest
    @ValueSource(strings = [
        "private fun Modifier.card(): Modifier = width(80.dp)",
        "private fun Modifier.card() = this.width(80.dp)",
        "private fun Modifier.card() = this.then(Modifier.width(80.dp))",
        "private fun Modifier.card(): Modifier { return width(80.dp) }",
        "private fun Modifier.card(): Modifier { val size = 80.dp\n return width(size) }",
        "private val CardWidth = 80.dp\nprivate fun Modifier.card() = width(CardWidth)",
        "private fun Modifier.card() = inner()\nprivate fun Modifier.inner() = width(80.dp)",
        "private fun Modifier.card() = composed { val size = 80.dp\n width(size) }"
    ])
    fun `reads the project's own modifier function`(function: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(psi, tempDir, "Modifier.card()", functions = function)

        assertEquals(IrValue.Known(SizingRule.FIXED(80f)), box.constraints.horizontal)
    }

    /** A function that cannot be read leaves the whole chain unread. */
    @ParameterizedTest
    @ValueSource(strings = [
        "private fun Modifier.card() = layout { measurable, constraints -> place(measurable) }",
        "private fun Modifier.card(): Modifier = card()",
        "private fun Modifier.card() = width(80.dp)\nprivate fun Modifier.card(size: Int) = width(90.dp)",
        "private fun Modifier.card(): Modifier { if (narrow()) return width(40.dp)\n return width(80.dp) }",
        "private fun Modifier.card() = composed { if (narrow()) return@composed width(40.dp)\n width(80.dp) }",
        "private fun Card.card() = width(80.dp)"
    ])
    fun `leaves a modifier function that cannot be read unread`(function: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(psi, tempDir, "Modifier.width(80.dp).card()", functions = function)

        assertEquals(unreadChain, box.constraints.horizontal)
    }

    /** A parameter has the value of the argument, or its default when the call leaves it out. */
    @ParameterizedTest(name = "{0} -> {1}dp")
    @CsvSource("card(large = true), 90", "card(large = false), 80", "card(), 80")
    fun `follows an if in a modifier function with the arguments of the call`(
        call: String,
        width: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val box = transformBox(
            psi, tempDir, "Modifier.$call",
            functions = "private fun Modifier.card(large: Boolean = false) = if (large) width(90.dp) else width(80.dp)"
        )

        assertEquals(IrValue.Known(SizingRule.FIXED(width)), box.constraints.horizontal)
    }

    /** With an argument that is only known at runtime, both branches of the function count. */
    @Test
    fun `makes a value in a modifier function unknown when the argument is unknown`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(
            psi, tempDir, "Modifier.card(active)",
            functions = "private fun Modifier.card(large: Boolean) = if (large) height(90.dp) else height(80.dp)"
        )

        assertEquals(unknownCondition, box.constraints.vertical)
    }

    /** A shape or colour passed to the function is read with the caller's value. */
    @Test
    fun `binds the arguments of the call in a modifier function`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(
            psi, tempDir, "Modifier.card(RoundedCornerShape(12.dp), Color.Red)",
            functions = "private fun Modifier.card(shape: Shape, color: Color) = clip(shape).background(color)"
        )

        assertEquals<Pair<Any, Any>>(
            IrValue.Known(CornerRadius.all(12f)) to IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000"))),
            box.style.cornerRadius to box.style.background
        )
    }

    /** A finding points at the call in the screen and not at a line in the function's own file. */
    @Test
    fun `reports a modifier function on the line of its call`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("Card.kt"),
            "package test\nimport androidx.compose.ui.Modifier\n\nprivate val W = 80.dp\nfun Modifier.card() = this\n    .width(W)\n"
        )

        val box = transformBox(psi, tempDir, "Modifier.card()")

        assertEquals(8, box.constraints.widthLocation?.line)
    }

    /** A function that only returns its receiver changes nothing and is not marked as unread. */
    @Test
    fun `reads a modifier function that returns its receiver`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(psi, tempDir, "Modifier.card()", functions = "private fun Modifier.card(): Modifier = this")

        assertFalse(box.hasUnreadModifier)
    }

    /** A modifier passed into the function could set anything, and its value is not known there. */
    @Test
    fun `leaves a function with a modifier parameter unread`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val box = transformBox(
            psi, tempDir, "Modifier.card(Modifier.width(90.dp))",
            functions = "private fun Modifier.card(modifier: Modifier) = then(modifier)"
        )

        assertTrue(box.hasUnreadModifier)
    }
}
