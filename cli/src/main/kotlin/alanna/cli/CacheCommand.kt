package alanna.cli

import alanna.figma.cache.DiskFigmaCache
import alanna.figma.target.FigmaTargetParser
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import java.nio.file.Path

/**
 * The `alanna cache` command group, for the Figma responses Alanna caches on disk.
 * It has one command so far, `alanna cache clear` ([ClearCacheCommand]).
 *
 * @param clearCommand The `clear` subcommand. Tests pass one with a fake cache.
 */
class CacheCommand(
    clearCommand: ClearCacheCommand = ClearCacheCommand()
) : AlannaSubcommand(
    name = "cache"
) {

    /**
     * Returns the one-line description shown in `alanna --help` and `alanna cache --help`.
     */
    override fun help(context: Context): String = "Manage the cached Figma responses."

    init {
        subcommands(clearCommand)
    }

    /**
     * Does nothing itself. Clikt runs the chosen subcommand, e.g. `clear`, after it.
     */
    override fun run() = Unit
}

/**
 * The `alanna cache clear <figma-url|all>` command: deletes cached Figma responses and prints
 * how many files were deleted and from which folder. A link with `node-id` deletes that frame,
 * a link without it every frame of the file, and `all` the whole cache.
 *
 * @property clearFigmaCache Deletes the responses in a [CacheScope] and returns how many files
 * were deleted and from which folder. Tests replace it so the real cache is not touched.
 */
class ClearCacheCommand(
    internal var clearFigmaCache: (CacheScope) -> Pair<Int, Path> = ::clearDiskCache
) : AlannaSubcommand(
    name = "clear"
) {

    /**
     * Returns the one-line description shown in `alanna cache --help` and `alanna cache clear --help`.
     */
    override fun help(context: Context): String =
        "Delete the cached responses of one frame, one Figma file, or all of them."

    private val scopeArg by argument(
        name = "FIGMA_URL_OR_ALL",
        help = "A Figma URL with node-id deletes that frame, a URL without it the whole file; 'all' deletes everything"
    )

    /**
     * Deletes the cached responses for the argument and prints how many were deleted, e.g.
     * `Deleted 1 cached Figma response for frame 108:559 in file abc123 from C:\Users\me\AppData\Local\alanna\cache.`
     */
    override fun run() {
        val scope = resolveCacheScope(scopeArg)
        val (deleted, directory) = clearFigmaCache(scope)
        val noun = if (deleted == 1) "response" else "responses"
        val target = when (scope) {
            CacheScope.All -> ""
            is CacheScope.FigmaFile -> " for file ${scope.fileKey}"
            is CacheScope.Frame -> " for frame ${scope.nodeId} in file ${scope.fileKey}"
        }
        echo("Deleted $deleted cached Figma $noun$target from $directory.")
    }

    /**
     * Reads the argument: `all`, or a Figma URL with or without `node-id`. A blank value or a
     * local file is a usage error, because only Figma API responses are cached.
     */
    private fun resolveCacheScope(value: String): CacheScope {
        val trimmed = value.trim()
        if (trimmed.equals("all", ignoreCase = true)) return CacheScope.All
        if (trimmed.isEmpty()) {
            usageError("alanna cache clear needs a Figma URL to delete that frame or file, or 'all' to delete every cached response.")
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            usageError("alanna cache clear takes a Figma URL or 'all'. Local Figma JSON files are not cached.")
        }
        val link = try {
            FigmaTargetParser.parseLink(trimmed)
        } catch (error: IllegalArgumentException) {
            usageError(error.message ?: "Invalid Figma URL: '$trimmed'.")
        }
        val nodeId = link.nodeId ?: return CacheScope.FigmaFile(link.fileKey)
        return CacheScope.Frame(link.fileKey, nodeId)
    }

    /**
     * The cached Figma responses that `alanna cache clear` deletes.
     */
    sealed interface CacheScope {
        /** Every cached response (`alanna cache clear all`). */
        data object All : CacheScope

        /** Every frame of one Figma file, from a link without `node-id`. */
        data class FigmaFile(val fileKey: String) : CacheScope

        /** One frame, from a link with `node-id`. */
        data class Frame(val fileKey: String, val nodeId: String) : CacheScope
    }

    private companion object {
        /**
         * Deletes the responses in [scope] from the user's disk cache.
         */
        fun clearDiskCache(scope: CacheScope): Pair<Int, Path> {
            val cache = DiskFigmaCache()
            val deleted = when (scope) {
                CacheScope.All -> cache.deleteAll()
                is CacheScope.FigmaFile -> cache.deleteFile(scope.fileKey)
                is CacheScope.Frame -> cache.delete(scope.fileKey, scope.nodeId)
            }
            return deleted to cache.cacheDir
        }
    }
}
