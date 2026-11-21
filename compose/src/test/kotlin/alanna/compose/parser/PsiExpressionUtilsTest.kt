package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit tests for [PsiExpressionUtils], verifying argument extraction, lambda resolution,
 * and dot-qualified expression unpacking.
 */
@ExtendWith(PsiTestExtension::class)
class PsiExpressionUtilsTest {

    @Test
    fun `findArgumentExpression resolves named arguments correctly`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("example(first = 10, second = 20)")
        assertEquals("10", PsiExpressionUtils.findArgumentExpression(call, "first")?.text)
        assertEquals("20", PsiExpressionUtils.findArgumentExpression(call, "second")?.text)
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "unknown"))
    }

    @Test
    fun `findArgumentExpression resolves positional arguments when unnamed`(
        psi: PsiTestEnvironment
    ) {
        val posCall = psi.parseCall("example(100, 200)")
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
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(source)

        assertEquals(expectedArgument, PsiExpressionUtils.findArgument(call, "wanted", positionalIndex = 1)?.text)
    }

    @Test
    fun `findLambda resolves both trailing and named content lambdas`(
        psi: PsiTestEnvironment
    ) {
        val trailingCall = psi.parseCall("Column { Text(\"Hi\") }")
        assertNotNull(PsiExpressionUtils.findLambda(trailingCall))

        val namedCall = psi.parseCall("Column(content = { Text(\"Hi\") })")
        assertNotNull(PsiExpressionUtils.findLambda(namedCall))
    }

    @Test
    fun `findLambda prioritizes trailing lambda over earlier lambda arguments`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Button(onClick = { doSomething() }) { Text(\"Hi\") }")
        val lambda = PsiExpressionUtils.findLambda(call)
        assertNotNull(lambda)
        assertEquals("{ Text(\"Hi\") }", lambda.text)
    }

    @Test
    fun `findLambda resolves named content when preceded by other lambda arguments`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "Surface(onClick = { doSomething() }, content = { Text(\"Inside Surface\") })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "content")
        assertNotNull(lambda)
        assertEquals("{ Text(\"Inside Surface\") }", lambda.text)
    }

    @Test
    fun `findLambda resolves itemContent when preceded by key lambda`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(
            "items(items = list, key = { it.id }, itemContent = { item -> MovieCard(item) })"
        )
        val lambda = PsiExpressionUtils.findLambda(call, "itemContent")
        assertNotNull(lambda)
        assertEquals("{ item -> MovieCard(item) }", lambda.text)
    }

    @Test
    fun `unpackCall and unpackName handle deep dot-qualified chains`(
        psi: PsiTestEnvironment
    ) {
        val expr = psi.parseExpression("androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)")
        val unpackedCall = PsiExpressionUtils.unpackCall(expr)
        assertNotNull(unpackedCall)
        assertEquals("spacedBy", unpackedCall.calleeExpression?.text)
        assertEquals("spacedBy", PsiExpressionUtils.unpackName(expr))
    }

    @Test
    fun `extractStringLiteral strips quotes cleanly`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Text(\"Hello World\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("Hello World", PsiExpressionUtils.extractStringLiteral(expr))
    }

    @Test
    fun `findArgumentExpression returns null for out of bounds or negative positional indices`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("example(10)")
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
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Scaffold(topBar = { Text(\"Bar\") }) { Text(\"Body\") }")
        val namedLambda = PsiExpressionUtils.findNamedLambda(call, "topBar")
        assertNotNull(namedLambda)
        assertEquals("{ Text(\"Bar\") }", namedLambda.text)

        assertNull(PsiExpressionUtils.findNamedLambda(call, "bottomBar"))
    }

    @Test
    fun `extractStringLiteral returns null for null input and empty string for blank quotes`(
        psi: PsiTestEnvironment
    ) {
        assertNull(PsiExpressionUtils.extractStringLiteral(null))

        val call = psi.parseCall("Text(\"\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("", PsiExpressionUtils.extractStringLiteral(expr))
    }
}
