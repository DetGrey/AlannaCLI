package alanna.orchestrator

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation

/**
 * Strongly-typed outcome of a validation pipeline execution.
 *
 * Implements strict Fail-Fast short-circuiting:
 * - [Success]: Both Compose and Figma canonical IRs were successfully extracted and normalized.
 * - [SourceError]: Source file syntax error or target composable resolution failure.
 * - [FigmaError]: Figma network, authentication, caching, or AutoLayout structure failure.
 * - [ConfigurationError]: Missing file, invalid parameter, or configuration failure.
 */
sealed interface PipelineResult {

    /**
     * Successful execution generating both canonical IR trees.
     *
     * @property composeIr The normalized, canonical Compose layout tree.
     * @property figmaIr The normalized, canonical Figma layout tree.
     */
    data class Success(
        val composeIr: LayoutNode? = null,
        val figmaIr: LayoutNode? = null
    ) : PipelineResult

    /**
     * Source code error preventing AST parsing or IR transformation.
     *
     * @property message Actionable description of the source error.
     * @property location Optional source code location of the syntax error.
     */
    data class SourceError(
        val message: String,
        val location: SourceLocation? = null
    ) : PipelineResult

    /**
     * Error during Figma ingestion, caching, or transformation.
     *
     * @property message Actionable description of the Figma error.
     */
    data class FigmaError(
        val message: String
    ) : PipelineResult

    /**
     * User or environment configuration error (e.g. file not found).
     *
     * @property message Description of the configuration issue.
     */
    data class ConfigurationError(
        val message: String
    ) : PipelineResult
}
