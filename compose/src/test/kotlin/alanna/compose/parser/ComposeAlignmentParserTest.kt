package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.PsiEnvironmentManager
import alanna.core.ir.CounterAlignment
import alanna.core.ir.PrimaryAlignment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ComposeAlignmentParserTest {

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
        val file = tempDir.resolve("AlignmentTest.kt")
        Files.writeString(
            file,
            """
            package test
            import androidx.compose.ui.Alignment
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Box

            fun Wrapper() {
                $code
            }
            """.trimIndent()
        )
        val parsed = parser.parseFile(file)
        val fn = parsed.ktFile.declarations.first() as KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as KtCallExpression
    }

    @Test
    fun `extracts CenterHorizontally into CounterAlignment CENTER`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(horizontalAlignment = Alignment.CenterHorizontally) {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(CounterAlignment.CENTER, result)
    }

    @Test
    fun `extracts End into CounterAlignment END`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column(horizontalAlignment = Alignment.End) {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(CounterAlignment.END, result)
    }

    @Test
    fun `extracts Box contentAlignment Center into Primary and Counter CENTER`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Box(contentAlignment = Alignment.Center) {}"
        )

        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)

        assertEquals(PrimaryAlignment.CENTER, alignment.primary)
        assertEquals(CounterAlignment.CENTER, alignment.counter)
    }

    @Test
    fun `returns CounterAlignment START as fallback when parameter is omitted`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Column {}"
        )

        val result = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")

        assertEquals(CounterAlignment.START, result)
    }
}
