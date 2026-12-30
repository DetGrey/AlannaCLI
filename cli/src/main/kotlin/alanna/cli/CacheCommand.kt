package alanna.cli

import alanna.design.DesignProviderId
import alanna.design.cache.DiskDesignCache
import alanna.figma.cache.DiskFigmaCache
import alanna.figma.target.FigmaTargetParser
import alanna.penpot.cache.DiskPenpotCache
import alanna.penpot.target.PenpotTargetParser
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import java.nio.file.Path

/**
 * The `alanna cache` command group, for the design responses Alanna caches on disk.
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
    override fun help(context: Context): String = "Manage the cached design responses."

    init {
        subcommands(clearCommand)
    }

    /**
     * Does nothing itself. Clikt runs the chosen subcommand, e.g. `clear`, after it.
     */
    override fun run() = Unit
}

/**
 * The `alanna cache clear <design-url|all>` command: deletes cached Figma or Penpot responses
 * and prints how many files were deleted and from which folder.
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
        "Delete the cached responses of one frame/board, one design file, or all of them."

    private val scopeArg by argument(
        name = "DESIGN_URL_OR_ALL",
        help = "A Figma or Penpot URL deletes that frame/board or file; 'all' deletes everything"
    )

    /**
     * Deletes the cached responses for the argument and prints how many were deleted.
     */
    override fun run() {
        val scope = resolveCacheScope(scopeArg)
        val (deleted, directory) = clearFigmaCache(scope)
        val noun = if (deleted == 1) "response" else "responses"
        val (providerLabel, target) = formatScopeDetails(scope)
        echo("Deleted $deleted cached $providerLabel $noun$target from $directory.")
    }

    private fun formatScopeDetails(scope: CacheScope): Pair<String, String> = when (scope) {
        CacheScope.All -> "Figma" to ""
        is CacheScope.FigmaFile -> "Figma" to " for file ${scope.fileKey}"
        is CacheScope.FigmaFrame -> "Figma" to " for frame ${scope.nodeId} in file ${scope.fileKey}"
        is CacheScope.PenpotFile -> "Penpot" to " for file ${scope.fileId}"
        is CacheScope.PenpotBoard -> {
            val boardLabel = scope.boardId ?: "root"
            "Penpot" to " for board $boardLabel in file ${scope.fileId}"
        }
    }

    /**
     * Reads the argument: `all`, a Figma URL, or a Penpot URL. A blank value or a local file
     * is a usage error, because only remote API responses are cached.
     */
    private fun resolveCacheScope(value: String): CacheScope {
        val trimmed = value.trim()
        if (trimmed.equals("all", ignoreCase = true)) return CacheScope.All
        if (trimmed.isEmpty()) {
            usageError("alanna cache clear needs a Figma or Penpot URL to delete that frame or file, or 'all' to delete every cached response.")
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            usageError("alanna cache clear takes a Figma or Penpot URL or 'all'. Local JSON files are not cached.")
        }
        if (DesignTargetResolver.detectProviderFromUrl(trimmed) == DesignProviderId.PENPOT) {
            return parsePenpotScope(trimmed)
        }
        return parseFigmaScope(trimmed)
    }

    private fun parseFigmaScope(url: String): CacheScope {
        val link = try {
            FigmaTargetParser.parseLink(url)
        } catch (error: IllegalArgumentException) {
            usageError(error.message ?: "Invalid Figma URL: '$url'.")
        }
        val nodeId = link.nodeId ?: return CacheScope.FigmaFile(link.fileKey)
        return CacheScope.FigmaFrame(link.fileKey, nodeId)
    }

    private fun parsePenpotScope(url: String): CacheScope {
        val link = try {
            PenpotTargetParser.parseLink(url)
        } catch (error: IllegalArgumentException) {
            usageError(error.message ?: "Invalid Penpot URL: '$url'.")
        }
        val pageId = link.pageId ?: return CacheScope.PenpotFile(link.fileId)
        return CacheScope.PenpotBoard(link.fileId, pageId, link.boardId)
    }

    /**
     * The cached design responses that `alanna cache clear` deletes.
     */
    sealed interface CacheScope {
        /** Every cached response (`alanna cache clear all`). */
        data object All : CacheScope

        /** Every frame of one Figma file, from a link without `node-id`. */
        data class FigmaFile(val fileKey: String) : CacheScope

        /** One Figma frame, from a link with `node-id`. */
        data class FigmaFrame(val fileKey: String, val nodeId: String) : CacheScope

        /** Every cached board of one Penpot file, from a link without `page-id`. */
        data class PenpotFile(val fileId: String) : CacheScope

        /** One cached Penpot board, from a link with `file-id` and `page-id`. */
        data class PenpotBoard(val fileId: String, val pageId: String, val boardId: String?) : CacheScope
    }

    private companion object {
        /**
         * Deletes the responses in [scope] from the user's disk cache.
         */
        fun clearDiskCache(scope: CacheScope): Pair<Int, Path> {
            val sharedCache = DiskDesignCache()
            val deleted = when (scope) {
                CacheScope.All -> sharedCache.deleteAll()
                is CacheScope.FigmaFile -> DiskFigmaCache(sharedCache.cacheDir).deleteFile(scope.fileKey)
                is CacheScope.FigmaFrame -> DiskFigmaCache(sharedCache.cacheDir).delete(scope.fileKey, scope.nodeId)
                is CacheScope.PenpotFile -> DiskPenpotCache(sharedCache.cacheDir).deleteFile(scope.fileId)
                is CacheScope.PenpotBoard -> DiskPenpotCache(sharedCache.cacheDir).delete(
                    scope.fileId,
                    scope.pageId,
                    scope.boardId
                )
            }
            return deleted to sharedCache.cacheDir
        }
    }
}
