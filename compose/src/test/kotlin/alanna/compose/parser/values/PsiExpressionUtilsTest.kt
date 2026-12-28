package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit tests for [PsiExpressionUtils], verifying argument extraction, lambda resolution,
 * and dot-qualified expression unpacking.
 */
@ExtendWith(PsiTestExtension::class)
class PsiExpressionUtilsTest {

    /**
     * Verifies that named arguments in call expressions are resolved by name, returning null for unknown names.
     */
    @Test
    fun `findArgumentExpression resolves named arguments correctly`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("example(first = 10, second = 20)")
        assertEquals("10", PsiExpressionUtils.findArgumentExpression(call, "first")?.text)
        assertEquals("20", PsiExpressionUtils.findArgumentExpression(call, "second")?.text)
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "unknown"))
    }

    /**
     * Verifies that positional arguments are resolved correctly using their positional index when unnamed.
     */
    @Test
    fun `findArgumentExpression resolves positional arguments when unnamed`(
        psi: PsiTestEnvironment
    ) {
        val posCall = psi.parseCall("example(100, 200)")
        assertEquals("100", PsiExpressionUtils.findArgumentExpression(posCall, "first", positionalIndex = 0)?.text)
        assertEquals("200", PsiExpressionUtils.findArgumentExpression(posCall, "second", positionalIndex = 1)?.text)
    }

    /**
     * Verifies that argument lookup prioritizes named arguments and correctly indices positional arguments inside parentheses.
     */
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

    /**
     * Verifies that both trailing lambdas and explicit named content lambda expressions are successfully extracted.
     */
    @Test
    fun `findLambda resolves both trailing and named content lambdas`(
        psi: PsiTestEnvironment
    ) {
        val trailingCall = psi.parseCall("Column { Text(\"Hi\") }")
        assertNotNull(PsiExpressionUtils.findLambda(trailingCall))

        val namedCall = psi.parseCall("Column(content = { Text(\"Hi\") })")
        assertNotNull(PsiExpressionUtils.findLambda(namedCall))
    }

    /**
     * Verifies that a trailing lambda is prioritized over earlier lambdas when no specific lambda parameter name is given.
     */
    @Test
    fun `findLambda prioritizes trailing lambda over earlier lambda arguments`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Button(onClick = { doSomething() }) { Text(\"Hi\") }")
        val lambda = PsiExpressionUtils.findLambda(call)
        assertNotNull(lambda)
        assertEquals("{ Text(\"Hi\") }", lambda.text)
    }

    /**
     * Verifies that a named content lambda is resolved even when preceded by other lambda arguments such as onClick.
     */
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

    /**
     * Verifies that itemContent lambdas are resolved correctly when preceded by key selection lambdas.
     */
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

    /**
     * Verifies that dot-qualified expression chains are unwrapped to retrieve the target call and callee name.
     */
    @Test
    fun `extractCallExpression and extractIdentifierName handle deep dot-qualified chains`(
        psi: PsiTestEnvironment
    ) {
        val expr = psi.parseExpression("androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)")
        val unpackedCall = PsiExpressionUtils.extractCallExpression(expr)
        assertNotNull(unpackedCall)
        assertEquals("spacedBy", unpackedCall.calleeExpression?.text)
        assertEquals("spacedBy", PsiExpressionUtils.extractIdentifierName(expr))
    }

    /**
     * Verifies that string literal expressions have their surrounding quotes stripped cleanly.
     */
    @Test
    fun `extractStringLiteral strips quotes cleanly`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("Text(\"Hello World\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("Hello World", PsiExpressionUtils.extractStringLiteral(expr))
    }

    /**
     * Verifies that out-of-bounds or negative positional indices safely return null.
     */
    @Test
    fun `findArgumentExpression returns null for out of bounds or negative positional indices`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("example(10)")
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "second", positionalIndex = 5))
        assertNull(PsiExpressionUtils.findArgumentExpression(call, "second", positionalIndex = -1))
    }

    /**
     * Verifies safe null-handling when unpacking calls or names from null expressions.
     */
    @Test
    fun `extractCallExpression and extractIdentifierName safely return null for null input`() {
        assertNull(PsiExpressionUtils.extractCallExpression(null))
        assertNull(PsiExpressionUtils.extractIdentifierName(null))
    }

    /**
     * Verifies that explicit named slot parameters are resolved without erroneously falling back to trailing lambdas.
     */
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

    /**
     * Verifies that extracting string literals returns null for null expressions and empty strings for empty literals.
     */
    @Test
    fun `extractStringLiteral returns null for null input and empty string for blank quotes`(
        psi: PsiTestEnvironment
    ) {
        assertNull(PsiExpressionUtils.extractStringLiteral(null))

        val call = psi.parseCall("Text(\"\")")
        val expr = PsiExpressionUtils.findArgumentExpression(call, "text", positionalIndex = 0)
        assertEquals("", PsiExpressionUtils.extractStringLiteral(expr))
    }

    /**
     * Verifies that `findArgumentExpression` automatically unwraps single and nested outer parentheses
     * on both named and positional arguments.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "example(value = (16.dp)) | 16.dp",
            "example(value = ((Color.Red))) | Color.Red",
            "example((24.sp)) | 24.sp"
        ]
    )
    fun `findArgumentExpression unwraps outer parentheses automatically`(
        callCode: String,
        expectedText: String,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall(callCode)
        val expr = PsiExpressionUtils.findArgumentExpression(call, "value", positionalIndex = 0)
        assertEquals(expectedText, expr?.text)
    }

    /**
     * Verifies that only a property that always has its declared value may be read, so a value that can
     * change when the app runs stays unknown.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "val gap = 8 | true",
            "var gap = 8 | false",
            "val gap get() = 8 | false",
            "open val gap = 8 | false"
        ]
    )
    fun `hasFixedValue only accepts a property that cannot change`(
        declaration: String,
        expected: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val file = psi.createAndParse(tempDir, "Theme.kt", "open class Theme { $declaration }").ktFile
        val property = (file.declarations.single() as KtClass).declarations.single() as KtProperty

        assertEquals(expected, PsiExpressionUtils.hasFixedValue(property))
    }
}
