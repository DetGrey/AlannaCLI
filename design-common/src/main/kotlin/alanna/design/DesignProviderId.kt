package alanna.design

import java.util.Locale

/**
 * Identifies the design tool provider supplying a design specification to Alanna.
 *
 * @property cliName Lowercase identifier accepted by CLI flags (for example `--provider figma`)
 *   and emitted in machine-readable JSON reports.
 * @property displayName Human-readable provider name used in terminal headings and diagnostics.
 */
enum class DesignProviderId(
    val cliName: String,
    val displayName: String
) {
    /** Figma design files and REST API nodes. */
    FIGMA(cliName = "figma", displayName = "Figma"),

    /** Penpot design files and exported JSON documents. */
    PENPOT(cliName = "penpot", displayName = "Penpot");

    companion object {
        /**
         * Resolves a raw CLI provider string to a [DesignProviderId], or returns `null` when unrecognized.
         *
         * @param raw Raw CLI option value (for example `"figma"` or `"penpot"`).
         * @return Matching [DesignProviderId], or `null` if [raw] does not name a supported provider.
         */
        fun fromCliNameOrNull(raw: String): DesignProviderId? {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.cliName == normalized }
        }
    }
}
