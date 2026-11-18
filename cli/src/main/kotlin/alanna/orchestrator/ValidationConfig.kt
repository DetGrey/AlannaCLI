package alanna.orchestrator

import alanna.figma.target.FigmaTarget
import java.nio.file.Path

/**
 * Immutable configuration for a validation pipeline execution (FR-05).
 *
 * @property sourcePath Filesystem path to the Kotlin Compose source file.
 * @property target The resolved Figma design target ([FigmaTarget.Remote] or [FigmaTarget.LocalFile]).
 * @property composableName Optional explicit target Composable function name override.
 * @property refresh Whether to force a live remote fetch from Figma API and update cache.
 * @property noCache Whether to enforce ephemeral zero-disk caching (RAM-only mode).
 * @property token Optional per-call Figma API access token override.
 */
data class ValidationConfig(
    val sourcePath: Path,
    val target: FigmaTarget,
    val composableName: String? = null,
    val refresh: Boolean = false,
    val noCache: Boolean = false,
    val token: String? = null
)
