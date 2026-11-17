package alanna.compose.testutils

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.LayoutNode
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import java.nio.file.Files
import java.nio.file.Path

/**
 * Shared test fixture environment providing cached, single-instance PSI parsing and
 * Composable AST transformation helpers for JUnit 5 test suites.
 */
class PsiTestEnvironment(
    val envManager: PsiEnvironmentManager,
    val parser: KotlinFileParser = KotlinFileParser(envManager),
    val resolver: TargetComposableResolver = TargetComposableResolver(),
    val transformer: ComposeIrTransformer = ComposeIrTransformer()
) {

    /**
     * Writes [content] to [fileName] in [tempDir] and parses it into a [ParsedKotlinFile].
     */
    fun createAndParse(tempDir: Path, fileName: String, content: String): ParsedKotlinFile {
        val file = tempDir.resolve(fileName)
        Files.writeString(file, content.trimIndent())
        return parser.parseFile(file)
    }

    /**
     * Writes [content] to [fileName] in [tempDir], parses it, resolves the primary composable,
     * and transforms it into the root [LayoutNode] IR.
     */
    fun createAndTransform(
        tempDir: Path,
        fileName: String,
        content: String,
        themeTokens: ThemeTokensMap? = null
    ): LayoutNode {
        val parsed = createAndParse(tempDir, fileName, content)
        val resolution = resolver.resolve(parsed)
        return transformer.transform(parsed, resolution, themeTokens)
    }

    /**
     * Parses a standalone statement or expression inside a synthetic wrapper function
     * and returns the resulting [KtExpression].
     */
    fun parseExpression(tempDir: Path, code: String): KtExpression {
        val file = tempDir.resolve("TempExpr_${System.nanoTime()}.kt")
        Files.writeString(
            file,
            """
            package test
            fun TempWrapper() {
                $code
            }
            """.trimIndent()
        )
        val parsed = parser.parseFile(file)
        val fn = parsed.ktFile.declarations.first() as KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as KtExpression
    }

    /**
     * Parses a call expression statement inside a synthetic wrapper function
     * and returns the resulting [KtCallExpression].
     */
    fun parseCall(tempDir: Path, code: String): KtCallExpression =
        parseExpression(tempDir, code) as KtCallExpression
}

/**
 * JUnit 5 extension that manages the lifecycle of [PsiEnvironmentManager] across test classes
 * and injects [PsiTestEnvironment] into test method parameters.
 */
class PsiTestExtension : BeforeAllCallback, AfterAllCallback, ParameterResolver {

    companion object {
        private val NAMESPACE = ExtensionContext.Namespace.create(PsiTestExtension::class.java)
        private const val ENV_KEY = "PSI_TEST_ENVIRONMENT"
    }

    override fun beforeAll(context: ExtensionContext) {
        val envManager = PsiEnvironmentManager()
        val environment = PsiTestEnvironment(envManager)
        context.root.getStore(NAMESPACE).put(ENV_KEY, EnvironmentHolder(environment))
    }

    override fun afterAll(context: ExtensionContext) {
        val holder = context.root.getStore(NAMESPACE).get(ENV_KEY, EnvironmentHolder::class.java)
        holder?.environment?.envManager?.close()
        context.root.getStore(NAMESPACE).remove(ENV_KEY)
    }

    override fun supportsParameter(
        parameterContext: ParameterContext,
        extensionContext: ExtensionContext
    ): Boolean {
        val type = parameterContext.parameter.type
        return type == PsiTestEnvironment::class.java ||
                type == KotlinFileParser::class.java ||
                type == PsiEnvironmentManager::class.java
    }

    override fun resolveParameter(
        parameterContext: ParameterContext,
        extensionContext: ExtensionContext
    ): Any? {
        val holder = extensionContext.root.getStore(NAMESPACE).get(ENV_KEY, EnvironmentHolder::class.java)
            ?: throw IllegalStateException("PsiTestEnvironment not initialized in JUnit Store")
        val env = holder.environment

        return when (parameterContext.parameter.type) {
            PsiTestEnvironment::class.java -> env
            KotlinFileParser::class.java -> env.parser
            PsiEnvironmentManager::class.java -> env.envManager
            else -> null
        }
    }

    private class EnvironmentHolder(val environment: PsiTestEnvironment) :
        ExtensionContext.Store.CloseableResource {
        override fun close() {
            environment.envManager.close()
        }
    }
}
