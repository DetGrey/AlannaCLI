package alanna.diff.report

import java.nio.file.Path
import java.util.Locale

/**
 * Supported diagnostic output formats selectable via CLI options (ADR-02, FR-10, FR-11).
 *
 * @property cliName Canonical lowercase CLI identifier (e.g., `"terminal"`, `"json"`).
 */
enum class ReportFormat(val cliName: String) {
    TERMINAL("terminal"),
    JSON("json");

    companion object {
        /**
         * Parses a CLI format option case-insensitively (for example `"json"` or `" TERMINAL "`).
         *
         * @param raw User-supplied format string from CLI flags.
         * @return Matching [ReportFormat].
         * @throws IllegalArgumentException When [raw] does not match any supported [ReportFormat].
         */
        fun fromCliName(raw: String): ReportFormat {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.cliName == normalized }
                ?: throw IllegalArgumentException(
                    "Unsupported report format '$raw'. Supported formats: ${entries.joinToString(", ") { it.cliName }}."
                )
        }
    }
}

/**
 * Type-safe configuration contract for creating concrete [DiagnosticReporter] strategies via [ReporterFactory].
 *
 * @property baseDir Base directory used by reporters when relativizing [alanna.core.ir.SourceLocation] paths.
 */
sealed interface ReporterConfig {
    val baseDir: Path

    /**
     * Configuration for [TerminalConsoleReporter] (FR-10, NFR-04).
     *
     * @property baseDir Base directory used to relativize clickable terminal file paths.
     * @property ansiEnabled Whether ANSI foreground colors are emitted on severity tags and summaries.
     * @property listNotCompared Whether each value that was not compared gets its own line.
     */
    data class Terminal(
        override val baseDir: Path = Path.of("").toAbsolutePath(),
        val ansiEnabled: Boolean = true,
        val listNotCompared: Boolean = false
    ) : ReporterConfig

    /**
     * Configuration for [JsonAgentReporter] (FR-11).
     *
     * @property baseDir Base directory used to relativize JSON `file` fields.
     * @property prettyPrint Whether indented multi-line JSON formatting is enabled.
     * @property listNotCompared Whether the `notComparedValues` list is included.
     */
    data class Json(
        override val baseDir: Path = Path.of("").toAbsolutePath(),
        val prettyPrint: Boolean = false,
        val listNotCompared: Boolean = false
    ) : ReporterConfig
}

/**
 * Stateless factory creating [DiagnosticReporter] implementations from type-safe [ReporterConfig] instances
 * (Strategy Pattern, FR-17).
 */
object ReporterFactory {
    /**
     * Instantiates the [DiagnosticReporter] corresponding to [config].
     *
     * @param config Format-specific reporter configuration.
     * @return Configured [DiagnosticReporter] strategy.
     */
    fun create(config: ReporterConfig): DiagnosticReporter = when (config) {
        is ReporterConfig.Terminal -> TerminalConsoleReporter(
            baseDir = config.baseDir,
            ansiEnabled = config.ansiEnabled,
            listNotCompared = config.listNotCompared
        )

        is ReporterConfig.Json -> JsonAgentReporter(
            baseDir = config.baseDir,
            prettyPrint = config.prettyPrint,
            listNotCompared = config.listNotCompared
        )
    }
}
