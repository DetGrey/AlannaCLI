package alanna.cli.orchestrator

import alanna.compose.parser.material3.Material3Version
import alanna.design.DesignTarget
import alanna.diff.shared.ValidationContext
import java.nio.file.Path
import java.util.Locale

/**
 * Selective target scope for `--dump-ir` pipeline inspections (FR-19).
 */
enum class DumpTarget {
    ALL,
    COMPOSE,
    DESIGN;

    /**
     * Whether this target requires Compose AST parsing and IR extraction.
     */
    val includesCompose: Boolean
        get() = this == ALL || this == COMPOSE

    /**
     * Whether this target requires design ingestion and IR transformation.
     */
    val includesDesign: Boolean
        get() = this == ALL || this == DESIGN

    companion object {
        /**
         * Resolves a raw CLI string to a [DumpTarget], or returns `null` if unrecognized.
         * Accepts `"design"` as well as provider aliases `"figma"` and `"penpot"`.
         *
         * @param raw Raw CLI option value (for example `"compose"`, `"design"`, `"figma"`, `"penpot"`, or `"all"`).
         * @return Matching [DumpTarget], or `null` when [raw] is not recognized.
         */
        fun fromRawOrNull(raw: String): DumpTarget? = when (raw.trim().lowercase(Locale.ROOT)) {
            "compose" -> COMPOSE
            "design", "figma", "penpot" -> DESIGN
            "all", "" -> ALL
            else -> null
        }
    }
}

/**
 * Shared ingestion parameters used by both validation and IR-dump pipeline runs (FR-04, FR-05, FR-18).
 *
 * @property composableName Optional explicit target `@Composable` function name override.
 * @property refresh Whether to force a live remote fetch from the design API and update disk cache.
 * @property noCache Whether to enforce ephemeral zero-disk caching (RAM-only mode).
 * @property token Optional per-call design API access token override.
 * @property profile Whether to collect per-phase execution timing metrics (`--profile`).
 * @property material3Version Material 3 version given with `--material3`, e.g. `1.3`. When `null`,
 * the version is read from the project's Gradle files.
 */
data class IngestionOptions(
    val composableName: String? = null,
    val refresh: Boolean = false,
    val noCache: Boolean = false,
    val token: String? = null,
    val profile: Boolean = false,
    val material3Version: Material3Version? = null
)

/**
 * Immutable request contract for running a full conformance validation and diffing pass (FR-08).
 *
 * @property sourcePath Filesystem path to the Kotlin Compose source file.
 * @property target Resolved design target (for example Figma or Penpot).
 * @property toleranceDp Maximum allowed dp delta for spacing, padding, sizing, and corner radius checks.
 * @property options Shared Compose and design ingestion options.
 */
data class ValidateRequest(
    val sourcePath: Path,
    val target: DesignTarget,
    val toleranceDp: Float = ValidationContext.DEFAULT_TOLERANCE_DP,
    val options: IngestionOptions = IngestionOptions()
) {
    init {
        require(toleranceDp.isFinite() && toleranceDp >= 0f) {
            "Tolerance must be a finite non-negative dp value, but was $toleranceDp."
        }
    }
}

/**
 * Immutable request contract for inspecting canonical IR trees without running conformance diffing (FR-19).
 *
 * @property dumpTarget Selective IR extraction target (`ALL`, `COMPOSE`, or `DESIGN`).
 * @property sourcePath Optional path to the Kotlin Compose source file (required when [dumpTarget] includes Compose).
 * @property target Optional resolved design target (required when [dumpTarget] includes Design).
 * @property options Shared Compose and design ingestion options.
 */
data class DumpIrRequest(
    val dumpTarget: DumpTarget = DumpTarget.ALL,
    val sourcePath: Path? = null,
    val target: DesignTarget? = null,
    val options: IngestionOptions = IngestionOptions()
)
