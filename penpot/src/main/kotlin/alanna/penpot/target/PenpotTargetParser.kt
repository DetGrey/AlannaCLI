package alanna.penpot.target

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Locale

/**
 * Parsed Penpot workspace link with host, file ID, optional page ID, and optional board ID.
 * Used by both `alanna check`/`alanna fetch` and `alanna cache clear`.
 *
 * @property host Normalized scheme + host (+ optional port) without trailing slash.
 * @property fileId Penpot file UUID.
 * @property pageId Optional Penpot page UUID.
 * @property boardId Optional Penpot board/frame UUID.
 */
data class PenpotLink(
    val host: String,
    val fileId: String,
    val pageId: String? = null,
    val boardId: String? = null
)

/**
 * Parses CLI Penpot target inputs (browser URLs and local exported JSON files)
 * into strongly-typed [PenpotTarget] instances, mirroring `FigmaTargetParser`.
 */
object PenpotTargetParser {

    /** Default Penpot cloud host when no explicit host is present. */
    const val DEFAULT_HOST: String = "https://design.penpot.app"

    /**
     * Parses a raw Penpot CLI target into a [PenpotTarget].
     *
     * @param input Local JSON file path or Penpot browser URL.
     * @param boardId Optional board/frame UUID override.
     * @param pageId Optional page UUID override.
     * @return Resolved [PenpotTarget].
     * @throws IllegalArgumentException When [input] is blank or an invalid Penpot URL.
     */
    fun parse(input: String, boardId: String? = null, pageId: String? = null): PenpotTarget {
        val trimmed = input.trim()
        require(trimmed.isNotEmpty()) { "Penpot target input must not be blank." }
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return parseUrl(trimmed, boardIdOverride = boardId)
        }
        return PenpotTarget.LocalFile(
            jsonPath = Path.of(trimmed),
            pageId = pageId?.trim()?.ifEmpty { null },
            boardId = boardId?.trim()?.ifEmpty { null }
        )
    }

    /**
     * Parses a Penpot workspace URL into a [PenpotTarget.Remote], requiring `file-id`, `page-id`,
     * and `board-id` (or [boardIdOverride]).
     *
     * Example:
     * `https://design.penpot.app/?screen=workspace&file-id=<uuid>&page-id=<uuid>&board-id=<uuid>`
     *
     * @param url Raw HTTP(S) Penpot workspace URL (cloud or self-hosted).
     * @param boardIdOverride Optional board UUID overriding or supplying the URL's `board-id` query parameter.
     * @return Resolved [PenpotTarget.Remote].
     * @throws IllegalArgumentException When the URL is invalid or missing `file-id`, `page-id`, or `board-id`.
     */
    fun parseUrl(url: String, boardIdOverride: String? = null): PenpotTarget.Remote {
        val link = parseLink(url)
        val pageId = link.pageId
            ?: throw IllegalArgumentException("Penpot URL is missing required 'page-id' query parameter: '${url.trim()}'.")
        val resolvedBoardId = boardIdOverride?.trim()?.ifEmpty { null } ?: link.boardId
            ?: throw IllegalArgumentException(
                "Penpot URL is missing required 'board-id' query parameter: '${url.trim()}'. " +
                    "Select a specific board in Penpot or pass --node-id <board-id>."
            )
        return PenpotTarget.Remote(
            host = link.host,
            fileId = link.fileId,
            pageId = pageId,
            boardId = resolvedBoardId
        )
    }

    /**
     * Parses a Penpot workspace URL into a [PenpotLink], requiring at least `file-id`.
     * Accepts links without `page-id` or `board-id` so `alanna cache clear <penpot-url>` can
     * clear all cached boards of a file.
     *
     * @param url Raw HTTP(S) Penpot URL.
     * @return Parsed [PenpotLink].
     * @throws IllegalArgumentException When the URL is malformed or missing `file-id`.
     */
    fun parseLink(url: String): PenpotLink {
        val trimmed = url.trim()
        require(trimmed.isNotEmpty()) { "Penpot URL must not be blank." }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Penpot URL '$trimmed': ${e.message}", e)
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host
        if ((scheme != "http" && scheme != "https") || host.isNullOrBlank()) {
            throw IllegalArgumentException("Penpot URL must include an http(s) scheme and host: '$trimmed'.")
        }
        val normalizedHost = buildNormalizedHost(scheme, host, uri.port)
        val params = parseQueryParams(uri.rawQuery)
        val fileId = params["file-id"]
            ?: throw IllegalArgumentException("Penpot URL is missing required 'file-id' query parameter: '$trimmed'.")
        return PenpotLink(
            host = normalizedHost,
            fileId = fileId,
            pageId = params["page-id"],
            boardId = params["board-id"]
        )
    }

    private fun buildNormalizedHost(scheme: String, host: String, port: Int): String =
        if (port > 0) "$scheme://$host:$port" else "$scheme://$host"

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return buildMap {
            for (part in rawQuery.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = decode(part.substring(0, eq)).trim().lowercase(Locale.ROOT)
                val value = decode(part.substring(eq + 1)).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    put(key, value)
                }
            }
        }
    }

    private fun decode(raw: String): String =
        URLDecoder.decode(raw, StandardCharsets.UTF_8)
}
