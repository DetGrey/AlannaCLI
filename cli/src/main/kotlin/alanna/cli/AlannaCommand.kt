package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import alanna.cli.AlannaCommand.Companion.EXIT_CODE_OK
import alanna.cli.AlannaCommand.Companion.EXIT_CODE_VALIDATION_ERROR
import alanna.cli.AlannaCommand.UnknownCommandLocalization.noSuchSubcommand
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.output.Localization
import com.github.ajalt.clikt.parameters.options.versionOption

/**
 * The root `alanna` command (ADR-02, ADR-04). It only holds the commands and `--version`:
 * - `alanna check <source> <figma>` compares a screen with its design ([CheckCommand]).
 * - `alanna fetch <figma> <file>` saves a Figma frame as a local JSON file ([FetchCommand]).
 * - `alanna cache clear <figma-url|all>` deletes cached Figma responses ([CacheCommand]).
 * - `alanna version [--check]` prints the version or checks for a newer one ([VersionCommand]).
 *
 * Uses standard compiler exit codes:
 * - [EXIT_CODE_OK] (`0`): Conforming layout, warnings-only without `--fail-on-warning`, IR dump, or a finished command.
 * - [EXIT_CODE_VALIDATION_ERROR] (`1`): One or more layout validation errors (or warnings when `--fail-on-warning` is set).
 * - [EXIT_CODE_FATAL_ERROR] (`2`): Fatal system, syntax, Figma ingestion, configuration, or CLI usage error.
 *
 * @param checkCommand The `check` subcommand. Tests pass one with a fake pipeline.
 * @param fetchCommand The `fetch` subcommand. Tests pass one with a fake download.
 * @param cacheCommand The `cache` subcommand group. Tests pass one with a fake cache.
 * @param versionCommand The `version` subcommand. Tests pass one with a fake update check.
 */
class AlannaCommand(
    checkCommand: CheckCommand = CheckCommand(),
    fetchCommand: FetchCommand = FetchCommand(),
    cacheCommand: CacheCommand = CacheCommand(),
    versionCommand: VersionCommand = VersionCommand()
) : CliktCommand(
    name = "alanna"
) {

    /**
     * Runs [run] also without a subcommand, so `alanna` alone is reported with exit code 2 and the
     * commands to use, instead of Clikt's help with exit code 1, which means validation errors.
     */
    override val invokeWithoutSubcommand: Boolean = true

    /**
     * Returns the description shown at the top of `alanna --help`.
     */
    override fun help(context: Context): String =
        "Compare Jetpack Compose screens with their designs without building the app."

    init {
        versionOption(AlannaVersion.CURRENT)
        subcommands(checkCommand, fetchCommand, cacheCommand, versionCommand)
        context { localization = UnknownCommandLocalization }
    }

    /**
     * Reports a missing command. Clikt runs the subcommand after this function when one is given.
     */
    override fun run() {
        if (currentContext.invokedSubcommand == null) {
            throw UsageError(message = "Missing command. $COMMAND_HINT", statusCode = EXIT_CODE_FATAL_ERROR)
        }
    }

    /**
     * Clikt's messages, except that words where the command should be, e.g. `alanna Screen.kt
     * figma/screen.json` from before `check` existed, point to the commands. Clikt reports one such
     * word as an unknown subcommand and several as extra arguments. The subcommands use
     * [StandardMessages], because this localization would otherwise apply to them too.
     */
    private object UnknownCommandLocalization : Localization {
        /**
         * Returns e.g. `Unknown command 'Screen.kt'. To compare a screen with its design, run ...`.
         */
        override fun noSuchSubcommand(name: String, possibilities: List<String>): String =
            "Unknown command $name. $COMMAND_HINT"

        /**
         * Returns the hint for one word before any command, the same as [noSuchSubcommand].
         */
        override fun extraArgumentOne(name: String): String = "Unknown command $name. $COMMAND_HINT"

        /**
         * Returns e.g. `Unknown command in (Screen.kt figma/screen.json). To compare a screen ...`.
         */
        override fun extraArgumentMany(name: String, count: Int): String = "Unknown command in $name. $COMMAND_HINT"
    }

    /**
     * Clikt's own messages, used by the subcommands instead of [UnknownCommandLocalization],
     * so e.g. an extra argument to `alanna check` is reported as an extra argument.
     */
    internal object StandardMessages : Localization

    companion object {
        /** Exit code indicating conforming validation, non-blocking warnings only, a successful IR dump, or a finished command. */
        const val EXIT_CODE_OK: Int = 0

        /** Exit code indicating one or more layout validation errors (or warnings with `--fail-on-warning`). */
        const val EXIT_CODE_VALIDATION_ERROR: Int = 1

        /** Exit code indicating a fatal system, syntax, Figma ingestion, configuration, or CLI usage error. */
        const val EXIT_CODE_FATAL_ERROR: Int = 2

        /** Names the two main commands, after a missing or unknown command. */
        private const val COMMAND_HINT =
            "To compare a screen with its design, run: alanna check <source> <design>. " +
                "To save a Figma frame as a JSON file, run: alanna fetch <figma> <file>. " +
                "Run alanna --help for all commands."
    }
}
