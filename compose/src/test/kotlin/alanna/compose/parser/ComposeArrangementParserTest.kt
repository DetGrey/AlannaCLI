package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.PsiEnvironmentManager
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ComposeArrangementParserTest {

    private lateinit var envManager: PsiEnvironmentManager
    private lateinit var parser: KotlinFileParser

    @BeforeAll
    fun setUp() {
        envManager = PsiEnvironmentManager()
        parser = KotlinFileParser(envManager)
    }

    @AfterAll
    fun tearDown() {
        envManager.close()
    }

    private fun parseCall(tempDir: Path, code: String): KtCallExpression {
        val file = tempDir.resolve("Test.kt")
        Files.writeString(
            file,
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.unit.dp

            fun Wrapper() {
                $code
            }
            """.trimIndent()
        )
        val parsed = parser.parseFile(file)
        val fn = parsed.ktFile.declarations.first() as org.jetbrains.kotlin.psi.KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as KtCallExpression
    }

    @Test
    fun `extracts spacedBy dp value into Uniform Spacing`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing)
        assertEquals(PrimaryAlignment.START, result.alignment)
    }

    @Test
    fun `extracts Arrangement Center into PrimaryAlignment CENTER`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.Center) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(PrimaryAlignment.CENTER, result.alignment)
        assertEquals(Spacing.Uniform(0f), result.spacing)
    }

    @Test
    fun `extracts Arrangement SpaceBetween into PrimaryAlignment SPACE_BETWEEN`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.SpaceBetween) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(PrimaryAlignment.SPACE_BETWEEN, result.alignment)
    }

    @Test
    fun `returns default values when arrangement argument is missing`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(0f), result.spacing)
        assertEquals(PrimaryAlignment.START, result.alignment)
    }

    @Test
    fun `extracts spacedBy with positional alignment argument`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(16f), result.spacing)
        assertEquals(PrimaryAlignment.CENTER, result.alignment)
    }

    @Test
    fun `extracts spacedBy with reversed named arguments`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(verticalArrangement = Arrangement.spacedBy(alignment = Alignment.Bottom, space = 24.dp)) {}"
        )

        val result = ComposeArrangementParser.parse(call, "verticalArrangement")

        assertEquals(Spacing.Uniform(24f), result.spacing)
        assertEquals(PrimaryAlignment.END, result.alignment)
    }
}
