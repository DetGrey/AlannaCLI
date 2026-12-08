package alanna.cli

import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import kotlin.system.exitProcess

/**
 * Standalone CLI process entrypoint enforcing compiler exit codes (`0` = OK/warning,
 * `1` = validation error, `2` = fatal pipeline or CLI usage error).
 */
fun main(args: Array<String>) {
    useUtf8WhenRedirected()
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

/**
 * Writes standard output and error as UTF-8 when they go to a file or pipe instead of a console.
 * Java otherwise encodes redirected output with the platform charset, e.g. windows-1252, so `--json`
 * output containing `didn’t` is not valid UTF-8 for the agent or tool that reads it.
 * An interactive console keeps the encoding Java chose for it.
 */
private fun useUtf8WhenRedirected() {
    if (isInteractiveConsole()) return
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
    System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8))
}

/**
 * Returns `true` when the process is attached to an interactive terminal.
 * From Java 22, [System.console] can exist for redirected output, so `Console.isTerminal()`
 * is used when the running Java version provides it.
 */
private fun isInteractiveConsole(): Boolean {
    val console = System.console() ?: return false
    val isTerminal = runCatching { console.javaClass.getMethod("isTerminal").invoke(console) as? Boolean }.getOrNull()
    return isTerminal ?: true
}
