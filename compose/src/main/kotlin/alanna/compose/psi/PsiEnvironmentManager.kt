package alanna.compose.psi

import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory
import org.jetbrains.kotlin.config.CompilerConfiguration
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages a lightweight JetBrains [KotlinCoreEnvironment] configured strictly for
 * syntactic PSI AST parsing without classpath indexing or Gradle overhead (ADR-04, NFR-05).
 *
 * Reuses a single [KotlinCoreEnvironment] across parse invocations within the manager's
 * lifecycle and releases its underlying IntelliJ [Disposable] deterministically on [close].
 */
class PsiEnvironmentManager : Closeable {

    private val disposable: Disposable = Disposer.newDisposable("AlannaPsiEnvironment")
    private val closed = AtomicBoolean(false)

    @OptIn(CoreEnvironmentDeprecation::class)
    private val environment: KotlinCoreEnvironment = try {
        KotlinCoreEnvironment.createForProduction(
            disposable,
            createLightweightConfiguration(),
            EnvironmentConfigFiles.JVM_CONFIG_FILES
        )
    } catch (t: Throwable) {
        Disposer.dispose(disposable)
        throw t
    }

    /**
     * Exposes the active IntelliJ [Project] associated with this environment.
     *
     * @throws IllegalStateException if this manager has already been closed.
     */
    val project: Project
        get() {
            ensureOpen()
            return environment.project
        }

    internal val psiFileFactory: PsiFileFactory
        get() = PsiFileFactory.getInstance(project)

    /**
     * Returns `true` after [close] has been invoked.
     */
    val isClosed: Boolean
        get() = closed.get()

    /**
     * Throws [IllegalStateException] when the environment has already been closed.
     */
    internal fun ensureOpen() {
        check(!closed.get()) { "PsiEnvironmentManager has already been closed." }
    }

    /**
     * Disposes the PSI environment. Calling it more than once has no further effect.
     */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            Disposer.dispose(disposable)
        }
    }

    private companion object {
        /**
         * Creates a compiler configuration that only supports parsing, without diagnostics output.
         */
        fun createLightweightConfiguration(): CompilerConfiguration =
            // Suppress internal compiler diagnostics; syntax errors are surfaced explicitly via PSI.
            CompilerConfiguration.create(messageCollector = MessageCollector.NONE)
    }
}
