package alanna.orchestrator

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.transform.PreDiffWarning

/**
 * Strongly-typed outcome of a validation pipeline execution.
 *
 * Implements strict Fail-Fast short-circuiting:
 * - [Success]: Both Compose and Figma canonical IRs were successfully extracted and normalized.
 * - [Failure]: Pipeline execution failed fast due to a source, Figma, or configuration error.
 */
sealed interface PipelineResult {

    /**
     * Successful execution generating both canonical IR trees and pre-diff warnings.
     *
     * @property composeIr The normalized, canonical Compose layout tree.
     * @property figmaIr The normalized, canonical Figma layout tree.
     * @property warnings Non-fatal pre-diff warnings collected during Compose IR normalization
     *                    (e.g. flattened redundant boxes and suggested dimension tokens).
     */
    data class Success(
        val composeIr: LayoutNode? = null,
        val figmaIr: LayoutNode? = null,
        val warnings: List<PreDiffWarning> = emptyList()
    ) : PipelineResult

    /**
     * Common interface for all pipeline failure modes.
     */
    sealed interface Failure : PipelineResult {
        val message: String
    }

    /**
     * Source code error preventing AST parsing or IR transformation.
     *
     * @property message Actionable description of the source error.
     * @property location Optional source code location of the syntax error.
     */
    data class SourceError(
        override val message: String,
        val location: SourceLocation? = null
    ) : Failure

    /**
     * Error during Figma ingestion, caching, or transformation.
     *
     * @property message Actionable description of the Figma error.
     */
    data class FigmaError(
        override val message: String
    ) : Failure

    /**
     * User or environment configuration error (e.g. file not found).
     *
     * @property message Description of the configuration issue.
     */
    data class ConfigurationError(
        override val message: String
    ) : Failure
}
