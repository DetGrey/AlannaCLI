package alanna.penpot.target

import java.nio.file.Path

/**
 * Parses CLI Penpot target inputs (local exported JSON files, and in Phase 2 remote Penpot URLs)
 * into strongly-typed [PenpotTarget] instances, mirroring `FigmaTargetParser`.
 */
object PenpotTargetParser {

    /**
     * Parses a raw Penpot CLI target into a [PenpotTarget].
     *
     * @param input Local JSON file path or Penpot browser URL.
     * @param boardId Optional board/frame UUID override (used when selecting a board inside a multi-board export).
     * @param pageId Optional page UUID override (used when selecting a page inside a `_file.json` export).
     * @return Resolved [PenpotTarget].
     * @throws IllegalArgumentException When [input] is blank or a remote URL (not yet enabled in Phase 1).
     */
    fun parse(input: String, boardId: String? = null, pageId: String? = null): PenpotTarget {
        val trimmed = input.trim()
        require(trimmed.isNotEmpty()) { "Penpot target input must not be blank." }
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return parseUrl(trimmed)
        }
        return PenpotTarget.LocalFile(
            jsonPath = Path.of(trimmed),
            pageId = pageId?.trim()?.ifEmpty { null },
            boardId = boardId?.trim()?.ifEmpty { null }
        )
    }

    /**
     * Parses a Penpot browser URL into a remote [PenpotTarget].
     *
     * Remote URL ingestion is planned for Phase 2 and currently fails fast with an actionable message.
     *
     * @param url Raw HTTP(S) Penpot workspace URL.
     * @throws IllegalArgumentException Always in Phase 1 until remote API ingestion is added in Phase 2.
     */
    fun parseUrl(url: String): PenpotTarget {
        require(url.isNotBlank()) { "Penpot URL must not be blank." }
        throw IllegalArgumentException(
            "Penpot remote URLs are not supported yet (planned for Phase 2). Export the screen to a local JSON file."
        )
    }
}
