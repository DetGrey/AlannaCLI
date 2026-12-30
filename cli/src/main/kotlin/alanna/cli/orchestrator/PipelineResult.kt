package alanna.cli.orchestrator

import alanna.cli.profiler.PipelineProfile
import alanna.compose.parser.material3.Material3Selection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.dump.toCompilerPrefix
import alanna.core.ir.transform.PreDiffWarning
import alanna.design.DesignProviderId
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.Material3Info
import alanna.diff.shared.NotComparedValue
import alanna.figma.api.FigmaApiException
import java.nio.file.Path

/**
 * Outcome of a full conformance validation run via [PipelineOrchestrator.validate].
 */
sealed interface ValidationResult {

    /**
     * Completed conformance validation containing the emitted diagnostics, both canonical IR trees,
     * any pre-diff warnings collected during Compose IR normalization, optional timing profile, and
     * the set of Kotlin source files actively accessed during Compose extraction.
     *
     * @property diagnostics Ordered conformance diagnostics and interleaved pre-diff warnings.
     * @property composeIr Normalized canonical Compose layout tree.
     * @property figmaIr Normalized canonical Figma layout tree.
     * @property warnings Non-fatal pre-diff warnings collected during Compose IR normalization.
     * @property profile Optional per-phase timing snapshot collected when `--profile` is enabled.
     * @property watchedSourceFiles Normalized paths of `.kt` files read during this run (for `--watch`).
     * @property notCompared Values of matched pairs that were not compared, e.g. an unresolved theme colour.
     * @property material3 The Material 3 version found for the project and the default values used.
     */
    data class Success(
        val diagnostics: List<LayoutDiagnostic>,
        val composeIr: LayoutNode,
        val figmaIr: LayoutNode,
        val warnings: List<PreDiffWarning> = emptyList(),
        val profile: PipelineProfile? = null,
        val watchedSourceFiles: Set<Path> = emptySet(),
        val notCompared: List<NotComparedValue> = emptyList(),
        val material3: Material3Selection? = null,
        val provider: DesignProviderId = DesignProviderId.FIGMA
    ) : ValidationResult
}

/**
 * Converts the Material 3 selection of a run into the report field, e.g. found `1.3.2`, used `1.3`,
 * source `gradle`.
 */
fun Material3Selection.toReportInfo(): Material3Info = Material3Info(
    found = found?.toString(),
    used = used.toString(),
    source = source.name.lowercase(),
    usesFoundVersion = matchesFound
)

/**
 * Outcome of an IR inspection run via [PipelineOrchestrator.dumpIr] (FR-19).
 */
sealed interface DumpIrResult {

    /**
     * Completed IR dump containing the requested canonical layout tree(s) without running diffing.
     *
     * @property target Selective target that was extracted.
     * @property composeIr Normalized canonical Compose layout tree, or `null` when excluded.
     * @property figmaIr Normalized canonical Figma layout tree, or `null` when excluded.
     * @property warnings Non-fatal pre-diff warnings collected during Compose IR normalization.
     * @property profile Optional per-phase timing snapshot collected when `--profile` is enabled.
     */
    data class Success(
        val target: DumpTarget,
        val composeIr: LayoutNode? = null,
        val figmaIr: LayoutNode? = null,
        val warnings: List<PreDiffWarning> = emptyList(),
        val profile: PipelineProfile? = null,
        val provider: DesignProviderId? = null
    ) : DumpIrResult
}

/**
 * Fatal Fail-Fast pipeline failure shared by both validation and IR-dump runs (exit code 2).
 */
sealed interface PipelineFailure : ValidationResult, DumpIrResult {
    val message: String

    /**
     * Kotlin files read before the failure, so `--watch` reruns when one of them is saved.
     */
    val watchedSourceFiles: Set<Path> get() = emptySet()

    /**
     * Returns where in Alanna an internal error happened, or `null` for every other failure and when
     * [verbose] is off.
     */
    fun stackTrace(verbose: Boolean): String? =
        if (verbose && this is InternalError) cause.stackTraceToString().trimEnd() else null

    /**
     * Formats this pipeline failure into a compiler-style terminal error line. An internal error is
     * followed by its stack trace with [verbose], and otherwise by a hint about `--verbose`.
     *
     * @param baseDir Base directory used to relativize clickable source file paths.
     * @param verbose Whether the run uses `--verbose`.
     * @return Formatted terminal error string ready for `stderr`.
     */
    fun formatForTerminal(baseDir: Path, verbose: Boolean = false): String = when (this) {
        is SourceError -> "${location?.toCompilerPrefix(baseDir).orEmpty()}error: $message"
        is FigmaError -> "error: [Figma Ingestion] $message"
        is DesignError -> "error: [${provider.displayName} Ingestion] $message"
        is ConfigurationError -> "error: [Configuration] $message"
        is InternalError -> "error: $message\n" + (stackTrace(verbose) ?: "Run again with --verbose to see where it happened.")
    }

    /**
     * Error in the user's Kotlin files, e.g. a syntax error or a file without a composable.
     *
     * @property message Actionable description of the source error.
     * @property location Optional source code location of the syntax error.
     */
    data class SourceError(
        override val message: String,
        val location: SourceLocation? = null,
        override val watchedSourceFiles: Set<Path> = emptySet()
    ) : PipelineFailure

    /**
     * Error during Figma ingestion, caching, or Figma IR transformation.
     *
     * @property message Actionable description of the Figma error.
     */
    data class FigmaError(
        override val message: String
    ) : PipelineFailure {
        /**
         * The Figma errors that `alanna check` and `alanna fetch` report with the same text.
         */
        companion object {
            /**
             * Wraps a token, permission, rate-limit or network error, e.g.
             * `Figma API error: Figma API token is missing. ...`.
             */
            fun fromApiError(error: FigmaApiException): FigmaError = FigmaError("Figma API error: ${error.message}")

            /**
             * Wraps a Figma response that could not be read, e.g. `Figma ingestion error: ...`.
             */
            fun fromUnreadableResponse(error: IllegalArgumentException): FigmaError =
                FigmaError("Figma ingestion error: ${error.message}")
        }
    }

    /**
     * Error during design ingestion, caching, or IR transformation for a non-Figma provider (such as Penpot).
     *
     * @property provider Provider that produced the error.
     * @property message Actionable description of the design error.
     */
    data class DesignError(
        val provider: DesignProviderId,
        override val message: String
    ) : PipelineFailure {
        /**
         * Shared formatting helpers for non-Figma design errors reported by `alanna check` and `alanna fetch`.
         */
        companion object {
            /**
             * Wraps a remote design API error, e.g. `Penpot API error: ...`.
             */
            fun fromApiError(provider: DesignProviderId, error: Throwable): DesignError =
                DesignError(provider, "${provider.displayName} API error: ${error.message}")

            /**
             * Wraps an unreadable design response, e.g. `Penpot ingestion error: ...`.
             */
            fun fromUnreadableResponse(provider: DesignProviderId, error: IllegalArgumentException): DesignError =
                DesignError(provider, "${provider.displayName} ingestion error: ${error.message}")
        }
    }

    /**
     * Error in Alanna itself, not in the user's code or design, e.g.
     * `Internal error in Alanna while reading the Compose code (NullPointerException)`.
     *
     * @property step What Alanna was doing, e.g. `reading the Compose code`.
     * @property cause The original exception, shown with `--verbose`.
     */
    data class InternalError(
        val step: String,
        val cause: Throwable,
        override val watchedSourceFiles: Set<Path> = emptySet()
    ) : PipelineFailure {
        override val message: String =
            "Internal error in Alanna while $step (${listOfNotNull(cause.javaClass.simpleName, cause.message).joinToString(": ")})"
    }

    /**
     * User or environment configuration error (for example a missing source file).
     *
     * @property message Description of the configuration issue.
     */
    data class ConfigurationError(
        override val message: String
    ) : PipelineFailure
}
