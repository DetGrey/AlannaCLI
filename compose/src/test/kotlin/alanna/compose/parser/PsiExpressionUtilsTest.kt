package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.PsiEnvironmentManager
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PsiExpressionUtilsTest {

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

    private fun parseExpression(tempDir: Path, code: String): org.jetbrains.kotlin.psi.KtExpression {
        val file = tempDir.resolve("UtilsTest.kt")
        Files.writeString(
            file,
            """
            package test

            fun UtilsWrapper() {
                $code
            }
            """.trimIndent()
        )
        val parsed = parser.parseFile(file)
        val fn = parsed.ktFile.declarations.first() as KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as org.jetbrains.kotlin.psi.KtExpression
    }

    private fun parseCall(tempDir: Path, code: String): KtCallExpression {
        return parseExpression(tempDir, code) as KtCallExpression
    }

    @Test
    fun `findArgumentExpression resolves named and positional arguments correctly`(@TempDir tempDir: Path) {
        val call = parseCall(tempDir, "example(first = 10, second = 20)")
        assertEquals("10", PsiExpressionUtils.findArgumentExpression(call, "first")?.text)
        assertEquals("20", PsiExpressionUtils.findArgumentExpression(call, "second")?.text)
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "unknown"))

        val posCall = parseCall(tempDir, "example(100, 200)")
        assertEquals("100", PsiExpressionUtils.findArgumentExpression(posCall, "first", positionalIndex = 0)?.text)
        assertEquals("200", PsiExpressionUtils.findArgumentExpression(posCall, "second", positionalIndex = 1)?.text)
    }

    @Test
    fun `findLambda resolves both trailing and named content lambdas`(@TempDir tempDir: Path) {
        val trailingCall = parseCall(tempDir, "Column { Text(\"Hi\") }")
        assertNotNull(PsiExpressionUtils.findLambda(trailingCall))

        val namedCall = parseCall(tempDir, "Column(content = { Text(\"Hi\") })")
        assertNotNull(PsiExpressionUtils.findLambda(namedCall))
    }

    @Test
    fun `findLambda prioritizes trailing lambda over earlier lambda arguments`(@TempDir tempDir: Path) {
        val call = parseCall(tempDir, "Button(onClick = { doSomething() }) { Text(\"Hi\") }")
        val lambda = PsiExpressionUtils.findLambda(call)
        assertNotNull(lambda)
        assertEquals("{ Text(\"Hi\") }", lambda?.text)
    }

    @Test
    fun `findLambda resolves named content when preceded by other lambda arguments`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "Surface(onClick = { doSomething() }, content = { Text(\"Inside Surface\") })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        assertNotNull(lambda)
        assertEquals("{ Text(\"Inside Surface\") }", lambda?.text)
    }

    @Test
    fun `findLambda resolves itemContent when preceded by key lambda`(@TempDir tempDir: Path) {
        val call = parseCall(
            tempDir,
            "items(items = list, key = { it.id }, itemContent = { item -> MovieCard(item) })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "itemContent")
        assertNotNull(lambda)
        assertEquals("{ item -> MovieCard(item) }", lambda?.text)
    }

    @Test
    fun `unpackCall and unpackName handle deep dot-qualified chains`(@TempDir tempDir: Path) {
        val expr = parseExpression(tempDir, "androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)")
        val unpackedCall = PsiExpressionUtils.unpackCall(expr)
        assertNotNull(unpackedCall)
        assertEquals("spacedBy", unpackedCall?.calleeExpression?.text)
        assertEquals("spacedBy", PsiExpressionUtils.unpackName(expr))
    }

    @Test
    fun `extractStringLiteral strips quotes cleanly`(@TempDir tempDir: Path) {
        val call = parseCall(tempDir, "Text(\"Hello World\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("Hello World", PsiExpressionUtils.extractStringLiteral(expr))
    }
}
