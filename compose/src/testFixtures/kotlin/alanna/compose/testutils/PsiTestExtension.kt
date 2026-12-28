package alanna.compose.testutils

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.TransformContext
import alanna.compose.parser.handlers.ComposableCallHandler
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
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
        return transformer.transform(parsed, resolution, themeTokens, material3 = TEST_MATERIAL3)
    }

    /**
     * Parses a standalone statement or expression in-memory without filesystem I/O.
     */
    fun parseExpression(code: String): KtExpression {
        envManager.ensureOpen()
        val source = """
            package test
            fun TempWrapper() {
                $code
            }
        """.trimIndent()
        val psiFile = envManager.psiFileFactory.createFileFromText(
            "TempExpr.kt",
            KotlinLanguage.INSTANCE,
            source
        ) as KtFile
        val fn = psiFile.declarations.first() as KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as KtExpression
    }

    /**
     * Parses a call expression statement in-memory without filesystem I/O.
     */
    fun parseCall(code: String): KtCallExpression =
        parseExpression(code) as KtCallExpression

    /**
     * Parses [code] as one call and runs only [handler] on it, without the full transformer.
     *
     * Child lambdas and modifier chains are not transformed, so use this for tests that check
     * the handler's own node. Tests that need child nodes, local declarations or inlining should
     * use [createAndTransform].
     *
     * @param themeTokens Theme colors the handler can resolve, such as `MaterialTheme.colorScheme.error`.
     * @param localDeclarations Local `val`s in scope of the call, keyed by name, such as
     * `colors` for `val colors = MaterialTheme.colorScheme`.
     * @param material3 Material 3 default values the handler reads, such as those of 1.3.
     * @return The nodes the handler emits for the call.
     */
    fun handleCall(
        handler: ComposableCallHandler,
        code: String,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        material3: Material3Defaults = TEST_MATERIAL3
    ): List<LayoutNode> {
        val location = SourceLocation("Test.kt", 1, 1)
        val context = TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> location },
            themeTokens = themeTokens,
            localDeclarations = localDeclarations,
            material3 = material3
        )
        return handler.handle(parseCall(code), location, context)
    }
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

    /**
     * Creates one PSI environment and stores it in the root store, so all test classes share it.
     */
    override fun beforeAll(context: ExtensionContext) {
        val envManager = PsiEnvironmentManager()
        val environment = PsiTestEnvironment(envManager)
        context.root.getStore(NAMESPACE).put(ENV_KEY, EnvironmentHolder(environment))
    }

    /**
     * Closes the shared PSI environment and removes it from the root store.
     */
    override fun afterAll(context: ExtensionContext) {
        val holder = context.root.getStore(NAMESPACE).get(ENV_KEY, EnvironmentHolder::class.java)
        holder?.environment?.envManager?.close()
        context.root.getStore(NAMESPACE).remove(ENV_KEY)
    }

    /**
     * Returns true for [PsiTestEnvironment], [KotlinFileParser] and [PsiEnvironmentManager] parameters.
     */
    override fun supportsParameter(
        parameterContext: ParameterContext,
        extensionContext: ExtensionContext
    ): Boolean {
        val type = parameterContext.parameter.type
        return type == PsiTestEnvironment::class.java ||
                type == KotlinFileParser::class.java ||
                type == PsiEnvironmentManager::class.java
    }

    /**
     * Returns the shared environment, or its parser or manager, for the requested parameter type.
     *
     * @throws IllegalStateException when [beforeAll] has not stored an environment.
     */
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

    /**
     * Wraps the environment so JUnit closes it when the root store is closed.
     */
    private class EnvironmentHolder(val environment: PsiTestEnvironment) :
        ExtensionContext.Store.CloseableResource {
        /**
         * Closes the PSI environment.
         */
        override fun close() {
            environment.envManager.close()
        }
    }
}
