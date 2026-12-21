package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.context

/**
 * Base class for Alanna's subcommands, e.g. `alanna check` and `alanna fetch`. It gives them the
 * same usage errors and Clikt's own messages, so they behave alike.
 *
 * @param name The name of the subcommand on the command line, e.g. `check`.
 */
abstract class AlannaSubcommand(name: String) : CliktCommand(name = name) {

    init {
        // The root command changes the message for an unknown command, and subcommands would
        // inherit it. Here an extra argument, e.g. in `alanna check a.kt b.json c`, keeps Clikt's message.
        context { localization = AlannaCommand.StandardMessages }
    }

    /**
     * Throws a usage error with exit code 2 that prints the usage of this subcommand, e.g.
     * `Usage: alanna fetch [<options>] <figma_target> <output>`, and not that of the root command.
     *
     * @param message What was wrong, e.g. `Invalid --tolerance 'x'.`
     */
    protected fun usageError(message: String): Nothing =
        throw UsageError(message = message, statusCode = EXIT_CODE_FATAL_ERROR).apply { context = currentContext }
}
