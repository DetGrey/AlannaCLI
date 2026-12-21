package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import alanna.cli.update.UpdateCheckResult
import alanna.cli.update.UpdateNotifier
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option

/**
 * The `alanna version` command: prints the installed version, e.g. `alanna version 0.7.0`, like
 * `alanna --version`. With `--check` it compares that version with the newest published package.
 */
class VersionCommand : AlannaSubcommand(
    name = "version"
) {

    /**
     * Reads the published version when `--check` is given, or returns null when GitHub could not
     * be checked. Tests replace it so no request is made.
     */
    internal var checkForUpdates: () -> UpdateCheckResult? = { UpdateNotifier().checkNow() }

    /**
     * Returns the one-line description shown in `alanna --help` and `alanna version --help`.
     */
    override fun help(context: Context): String =
        "Print the installed version, or check for a newer one with --check."

    private val checkOption by option(
        "--check",
        help = "Also check whether a newer version is published, and how to upgrade"
    ).flag(default = false)

    /**
     * Prints the version, or with `--check` the result of the update check. A check that could
     * not reach GitHub is reported on stderr with exit code 2.
     */
    override fun run() {
        if (!checkOption) {
            echo("alanna version ${AlannaVersion.CURRENT}")
            return
        }
        val result = checkForUpdates()
        if (result == null) {
            echo("Could not check the published Alanna version on GitHub.", err = true)
            throw ProgramResult(EXIT_CODE_FATAL_ERROR)
        }
        echo(result.message)
    }
}
