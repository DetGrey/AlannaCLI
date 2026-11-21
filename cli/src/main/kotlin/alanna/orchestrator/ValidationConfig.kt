package alanna.orchestrator

import alanna.figma.target.FigmaTarget
import java.nio.file.Path

/**
 * Selective execution mode for pipeline orchestrator (supporting selective IR dumping).
 */
enum class DumpTarget {
    ALL,
    COMPOSE,
    FIGMA;

    /**
     * Whether this target requires Compose AST parsing and IR extraction.
     */
    val includesCompose: Boolean
        get() = this == ALL || this == COMPOSE

    /**
     * Whether this target requires Figma design ingestion and IR transformation.
     */
    val includesFigma: Boolean
        get() = this == ALL || this == FIGMA

    companion object {
        /**
         * Resolves a raw CLI string to a [DumpTarget], or returns null if unrecognized.
         */
        fun fromRawOrNull(raw: String): DumpTarget? = when (raw.trim().lowercase()) {
            "compose" -> COMPOSE
            "figma" -> FIGMA
            "all", "" -> ALL
            else -> null
        }
    }
}

/**
 * Immutable configuration for a validation pipeline execution (FR-05, FR-19).
 *
 * @property sourcePath Optional filesystem path to the Kotlin Compose source file (required for [DumpTarget.ALL] and [DumpTarget.COMPOSE]).
 * @property target Optional resolved Figma design target (required for [DumpTarget.ALL] and [DumpTarget.FIGMA]).
 * @property composableName Optional explicit target Composable function name override.
 * @property refresh Whether to force a live remote fetch from Figma API and update cache.
 * @property noCache Whether to enforce ephemeral zero-disk caching (RAM-only mode).
 * @property token Optional per-call Figma API access token override.
 * @property dumpTarget Selective execution mode (defaults to [DumpTarget.ALL]).
 */
data class ValidationConfig(
    val sourcePath: Path? = null,
    val target: FigmaTarget? = null,
    val composableName: String? = null,
    val refresh: Boolean = false,
    val noCache: Boolean = false,
    val token: String? = null,
    val dumpTarget: DumpTarget = DumpTarget.ALL
)
