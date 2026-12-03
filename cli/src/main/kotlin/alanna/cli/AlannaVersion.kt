package alanna.cli

/**
 * Provides the application version dynamically resolved from the build system (ADR-04, AGENTS.md 4.4).
 */
object AlannaVersion {

    /**
     * Current semantic version string (e.g. "0.2.0").
     */
    val CURRENT: String by lazy {
        AlannaVersion::class.java.getResourceAsStream("/alanna-version.txt")
            ?.bufferedReader()
            ?.use { it.readText().trim() }
            ?: "0.2.0-dev"
    }
}
