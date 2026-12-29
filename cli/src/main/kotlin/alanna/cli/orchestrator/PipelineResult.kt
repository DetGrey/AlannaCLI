package alanna.cli.orchestrator

import alanna.cli.profiler.PipelineProfile
import alanna.compose.parser.material3.Material3Selection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.dump.toCompilerPrefix
import alanna.core.ir.transform.PreDiffWarning
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.Material3Info
import alanna.diff.engine.NotComparedValue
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
        val material3: Material3Selection? = null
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
        val profile: PipelineProfile? = null
    ) : DumpIrResult
}

/**
 * Fatal Fail-Fast pipeline failure shared by both validation and IR-dump runs (exit code 2).
 */
sealed interface PipelineFailure : ValidationResult, DumpIrResult {
    val message: String

    /**
     * Formats this pipeline failure into a compiler-style terminal error line.
     *
     * @param baseDir Base directory used to relativize clickable source file paths.
     * @return Formatted terminal error string ready for `stderr`.
     */
    fun formatForTerminal(baseDir: Path): String = when (this) {
        is SourceError -> "${location?.toCompilerPrefix(baseDir).orEmpty()}error: $message"
        is FigmaError -> "error: [Figma Ingestion] $message"
        is ConfigurationError -> "error: [Configuration] $message"
    }

    /**
     * Source code error preventing Kotlin AST parsing, target resolution, or Compose IR transformation.
     *
     * @property message Actionable description of the source error.
     * @property location Optional source code location of the syntax error.
     * @property watchedSourceFiles Kotlin files read before the error, so `--watch` reruns when the
     * broken one is saved.
     */
    data class SourceError(
        override val message: String,
        val location: SourceLocation? = null,
        val watchedSourceFiles: Set<Path> = emptySet()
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
     * User or environment configuration error (for example a missing source file).
     *
     * @property message Description of the configuration issue.
     */
    data class ConfigurationError(
        override val message: String
    ) : PipelineFailure
}
