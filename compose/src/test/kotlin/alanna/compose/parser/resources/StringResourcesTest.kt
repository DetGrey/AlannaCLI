package alanna.compose.parser.resources

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.TextNode
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Verifies string resource lookup and formatting at the pipeline boundary. */
@ExtendWith(PsiTestExtension::class)
class StringResourcesTest {
    /**
     * Strings come from the default `values/` folder, also when they are split over files such as
     * `labels.xml`. A language folder such as `values-fr/` is not read. A format value written at the
     * call site, e.g. `Counter(showItems = true, count = 3)`, fills the placeholder.
     */
    @ParameterizedTest
    @CsvSource("true,Items 3", "false,Empty")
    fun `resolves default string resources with known format values`(
        showItems: Boolean, expected: String, psi: PsiTestEnvironment, @TempDir project: Path
    ) {
        val base = Files.createDirectories(project.resolve("app/src/main/res/values"))
        val french = Files.createDirectories(project.resolve("app/src/main/res/values-fr"))
        Files.writeString(base.resolve("labels.xml"),
            "<resources><string name=\"count\">Items %1\$d</string><string name=\"empty\">Empty</string></resources>")
        Files.writeString(french.resolve("labels.xml"),
            "<resources><string name=\"count\">Articles %1\$d</string></resources>")
        val sources = Files.createDirectories(project.resolve("app/src/main/java"))
        val parsed = psi.createAndParse(sources, "Panel.kt", """
            @Composable
            fun Panel() {
                Counter(showItems = $showItems, count = 3)
            }

            @Composable
            fun Counter(showItems: Boolean, count: Int) {
                if (showItems) Text(stringResource(R.string.count, count)) else Text(stringResource(R.string.empty))
            }
        """)

        val node = ComposeIrTransformer().transform(parsed, psi.resolver.resolve(parsed), projectRoot = project, material3 = TEST_MATERIAL3)

        assertEquals(expected, assertIs<TextNode>(node).text)
    }
}
