package alanna.orchestrator

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.transform.PreDiffWarning
import alanna.diff.engine.LayoutDiagnostic
import alanna.profiler.PipelineProfile

/**
 * Outcome of a full conformance validation run via [PipelineOrchestrator.validate].
 */
sealed interface ValidationResult {

    /**
     * Completed conformance validation containing the emitted diagnostics, both canonical IR trees,
     * any pre-diff warnings collected during Compose IR normalization, and optional timing profile.
     *
     * @property diagnostics Ordered conformance diagnostics and interleaved pre-diff warnings.
     * @property composeIr Normalized canonical Compose layout tree.
     * @property figmaIr Normalized canonical Figma layout tree.
     * @property warnings Non-fatal pre-diff warnings collected during Compose IR normalization.
     * @property profile Optional per-phase timing snapshot collected when `--profile` is enabled.
     */
    data class Success(
        val diagnostics: List<LayoutDiagnostic>,
        val composeIr: LayoutNode,
        val figmaIr: LayoutNode,
        val warnings: List<PreDiffWarning> = emptyList(),
        val profile: PipelineProfile? = null
    ) : ValidationResult
}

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
     * Source code error preventing Kotlin AST parsing, target resolution, or Compose IR transformation.
     *
     * @property message Actionable description of the source error.
     * @property location Optional source code location of the syntax error.
     */
    data class SourceError(
        override val message: String,
        val location: SourceLocation? = null
    ) : PipelineFailure

    /**
     * Error during Figma ingestion, caching, or Figma IR transformation.
     *
     * @property message Actionable description of the Figma error.
     */
    data class FigmaError(
        override val message: String
    ) : PipelineFailure

    /**
     * User or environment configuration error (for example a missing source file).
     *
     * @property message Description of the configuration issue.
     */
    data class ConfigurationError(
        override val message: String
    ) : PipelineFailure
}
