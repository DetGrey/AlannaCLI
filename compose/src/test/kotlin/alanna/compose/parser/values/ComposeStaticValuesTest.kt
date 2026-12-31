package alanna.compose.parser.values

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.IrValue
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Verifies that values written in the code choose branches without an Android build. */
@ExtendWith(PsiTestExtension::class)
class ComposeStaticValuesTest {
    /**
     * A value written at a call site, e.g. `Summary(hidden = false)`, is read where an argument expression
     * uses it, `Status(shown = !hidden)`, and selects one branch of the called composable's `when`.
     * The expression is read at its own call site, where `hidden` is known.
     */
    @ParameterizedTest
    @CsvSource("false,Available", "true,Unavailable")
    fun `selects a branch from an argument expression with a known value`(
        hidden: Boolean, label: String, psi: PsiTestEnvironment, @TempDir directory: Path
    ) {
        val node = psi.createAndTransform(directory, "Panel.kt", """
            @Composable
            fun Panel() {
                Summary(hidden = $hidden)
            }

            @Composable
            fun Summary(hidden: Boolean) {
                Status(shown = !hidden)
            }

            @Composable
            fun Status(shown: Boolean) {
                when {
                    shown -> Text("Available")
                    else -> Text("Unavailable")
                }
            }
        """)

        assertEquals(label, assertIs<TextNode>(node).text)
    }

    /**
     * A parameter without a known value keeps both alternatives of the condition.
     */
    @Test
    fun `preserves alternatives when the condition is unknown`(psi: PsiTestEnvironment, @TempDir directory: Path) {
        val node = psi.createAndTransform(directory, "Panel.kt", """
            @Composable
            fun Panel(active: Boolean) {
                if (active) Text("Available") else Text("Unavailable")
            }
        """)

        assertIs<ChoiceNode>(node)
    }

    /**
     * Cross-file expansion reads the private dimension from its declaring file.
     */
    @Test
    fun `uses the callee dimension when caller declares the same name`(
        psi: PsiTestEnvironment, @TempDir directory: Path
    ) {
        Files.writeString(directory.resolve("Tile.kt"), """
            package test
            private val Extent = 32.dp
            @Composable
            fun Tile() { Box(Modifier.width(Extent)) }
        """.trimIndent())
        val parsed = psi.createAndParse(directory, "Panel.kt", """
            package test
            private val Extent = 100.dp
            @Composable
            fun Panel() { Tile() }
        """)
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        val root = transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3)

        assertEquals(SizingRule.FIXED(32f), root.constraints.horizontal.knownValue())
    }

    /**
     * An explicit minimum interactive modifier reserves Material 3's 48dp touch target while
     * leaving the requested width independently readable.
     */
    @Test
    fun `keeps requested size separate from the 48dp interactive minimum`(
        psi: PsiTestEnvironment, @TempDir directory: Path
    ) {
        val node = psi.createAndTransform(directory, "Panel.kt", """
            @Composable
            fun Panel() { Box(Modifier.width(32.dp).minimumInteractiveComponentSize()) }
        """)

        assertEquals(
            SizingRule.FIXED(32f) to IrValue.Known(48f),
            node.constraints.horizontal.knownValue() to node.constraints.minimumInteractiveSizeDp
        )
    }
}
