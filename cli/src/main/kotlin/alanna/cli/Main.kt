package alanna.cli

import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import kotlin.system.exitProcess

/**
 * Standalone CLI process entrypoint enforcing compiler exit codes (`0` = OK/warning,
 * `1` = validation error, `2` = fatal pipeline or CLI usage error).
 */
fun main(args: Array<String>) {
    val command = AlannaCommand()
    try {
        command.parse(args)
    } catch (e: UsageError) {
        command.echoFormattedHelp(e)
        exitProcess(AlannaCommand.EXIT_CODE_FATAL_ERROR)
    } catch (e: CliktError) {
        command.echoFormattedHelp(e)
        exitProcess(e.statusCode)
    }
}
