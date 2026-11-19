package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [PsiExpressionUtils], verifying argument extraction, lambda resolution,
 * and dot-qualified expression unpacking.
 */
@ExtendWith(PsiTestExtension::class)
class PsiExpressionUtilsTest {

    @Test
    fun `findArgumentExpression resolves named arguments correctly`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "example(first = 10, second = 20)")
        assertEquals("10", PsiExpressionUtils.findArgumentExpression(call, "first")?.text)
        assertEquals("20", PsiExpressionUtils.findArgumentExpression(call, "second")?.text)
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "unknown"))
    }

    @Test
    fun `findArgumentExpression resolves positional arguments when unnamed`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val posCall = psi.parseCall(tempDir, "example(100, 200)")
        assertEquals("100", PsiExpressionUtils.findArgumentExpression(posCall, "first", positionalIndex = 0)?.text)
        assertEquals("200", PsiExpressionUtils.findArgumentExpression(posCall, "second", positionalIndex = 1)?.text)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "example(10, 20, wanted = 30) | wanted = 30",
            "example(10, other = 20) | ",
            "example(10, { content() }) | { content() }",
            "example(10) { content() } | "
        ]
    )
    fun `findArgument prefers a name and only counts positions inside parentheses`(
        source: String,
        expectedArgument: String?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, source)

        assertEquals(expectedArgument, PsiExpressionUtils.findArgument(call, "wanted", positionalIndex = 1)?.text)
    }

    @Test
    fun `findLambda resolves both trailing and named content lambdas`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val trailingCall = psi.parseCall(tempDir, "Column { Text(\"Hi\") }")
        assertNotNull(PsiExpressionUtils.findLambda(trailingCall))

        val namedCall = psi.parseCall(tempDir, "Column(content = { Text(\"Hi\") })")
        assertNotNull(PsiExpressionUtils.findLambda(namedCall))
    }

    @Test
    fun `findLambda prioritizes trailing lambda over earlier lambda arguments`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "Button(onClick = { doSomething() }) { Text(\"Hi\") }")
        val lambda = PsiExpressionUtils.findLambda(call)
        assertNotNull(lambda)
        assertEquals("{ Text(\"Hi\") }", lambda?.text)
    }

    @Test
    fun `findLambda resolves named content when preceded by other lambda arguments`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "Surface(onClick = { doSomething() }, content = { Text(\"Inside Surface\") })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        assertNotNull(lambda)
        assertEquals("{ Text(\"Inside Surface\") }", lambda?.text)
    }

    @Test
    fun `findLambda resolves itemContent when preceded by key lambda`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(
            tempDir,
            "items(items = list, key = { it.id }, itemContent = { item -> MovieCard(item) })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "itemContent")
        assertNotNull(lambda)
        assertEquals("{ item -> MovieCard(item) }", lambda?.text)
    }

    @Test
    fun `unpackCall and unpackName handle deep dot-qualified chains`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val expr = psi.parseExpression(tempDir, "androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)")
        val unpackedCall = PsiExpressionUtils.unpackCall(expr)
        assertNotNull(unpackedCall)
        assertEquals("spacedBy", unpackedCall?.calleeExpression?.text)
        assertEquals("spacedBy", PsiExpressionUtils.unpackName(expr))
    }

    @Test
    fun `extractStringLiteral strips quotes cleanly`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "Text(\"Hello World\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("Hello World", PsiExpressionUtils.extractStringLiteral(expr))
    }

    @Test
    fun `findArgumentExpression returns null for out of bounds or negative positional indices`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "example(10)")
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "second", positionalIndex = 5))
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "second", positionalIndex = -1))
    }

    @Test
    fun `unpackCall and unpackName safely return null for null input`() {
        assertNull(PsiExpressionUtils.unpackCall(null))
        assertNull(PsiExpressionUtils.unpackName(null))
    }

    @Test
    fun `findNamedLambda resolves explicit named slot parameter without trailing lambda fallback`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "Scaffold(topBar = { Text(\"Bar\") }) { Text(\"Body\") }")
        val namedLambda = PsiExpressionUtils.findNamedLambda(call, "topBar")
        assertNotNull(namedLambda)
        assertEquals("{ Text(\"Bar\") }", namedLambda?.text)

        assertNull(PsiExpressionUtils.findNamedLambda(call, "bottomBar"))
    }

    @Test
    fun `extractStringLiteral returns null for null input and empty string for blank quotes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        assertNull(PsiExpressionUtils.extractStringLiteral(null))

        val call = psi.parseCall(tempDir, "Text(\"\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("", PsiExpressionUtils.extractStringLiteral(expr))
    }
}
