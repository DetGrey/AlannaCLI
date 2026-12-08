package alanna.figma.target

import java.nio.file.Files
import java.nio.file.Path

/**
 * Parser and normalizer for Figma design targets (FR-05).
 *
 * Extracts `fileKey` (or `branchKey` for `/branch/<branchKey>` URLs) from direct browser links
 * supporting `/design/` and `/file/` paths while ignoring trailing `#fragment`s, normalizes node ID
 * notations (`-` and `%3A` to `:`), and transparently supports local `.json` files.
 */
object FigmaTargetParser {

    // Captures: (1) main fileKey, (2) optional branchKey from /branch/<branchKey>, (3) optional query string; ignores trailing #fragment.
    private val FIGMA_URL_REGEX = Regex(
        """https?://(?:www\.)?figma\.com/(?:design|file)/([a-zA-Z0-9_-]+)(?:/branch/([a-zA-Z0-9_-]+))?(?:/[^?#]*)?(?:\?([^#]*))?(?:#.*)?""",
        RegexOption.IGNORE_CASE
    )

    private val NODE_ID_PARAM_REGEX = Regex(
        """(?:^|[?&])node-id=([^&]+)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Parses a Figma browser URL or explicit inputs into a strongly typed [FigmaTarget].
     *
     * @param rawTarget A Figma browser URL, a local `.json` path, or a raw Figma `fileKey`.
     * @param nodeId Optional explicit node ID when [rawTarget] is a fileKey or local file.
     * @return Strongly-typed [FigmaTarget].
     * @throws IllegalArgumentException If [rawTarget] is invalid or required parameters are missing.
     */
    fun parse(rawTarget: String, nodeId: String? = null): FigmaTarget {
        val trimmed = rawTarget.trim()
        require(trimmed.isNotEmpty()) { "Figma target cannot be blank." }

        return when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> {
                parseUrl(trimmed)
            }

            trimmed.endsWith(".json", ignoreCase = true) || isExistingFile(trimmed) -> {
                val path = Path.of(trimmed)
                FigmaTarget.LocalFile(
                    jsonPath = path,
                    nodeId = nodeId?.let { normalizeNodeId(it) }
                )
            }

            else -> {
                require(!nodeId.isNullOrBlank()) {
                    "Figma file key '$trimmed' requires a target node ID. Please provide --node-id <id>."
                }
                FigmaTarget.Remote(
                    fileKey = trimmed,
                    nodeId = normalizeNodeId(nodeId)
                )
            }
        }
    }

    /**
     * Parses a direct Figma browser URL into a [FigmaTarget.Remote].
     *
     * Supports `/design/` and `/file/` links, resolves `/branch/<branchKey>` links to the branch key,
     * and ignores trailing `#fragment` suffixes.
     *
     * @param url Direct browser URL copied from Figma.
     * @return [FigmaTarget.Remote] with extracted fileKey (or branchKey) and normalized nodeId.
     * @throws IllegalArgumentException If the URL does not match a valid Figma link or lacks `node-id`.
     */
    fun parseUrl(url: String): FigmaTarget.Remote {
        val trimmed = url.trim()
        val match = FIGMA_URL_REGEX.matchEntire(trimmed)
            ?: throw IllegalArgumentException(
                "Invalid Figma URL: '$trimmed'. Expected 'https://www.figma.com/design/<fileKey>/...' or 'https://www.figma.com/file/<fileKey>/...'."
            )

        val mainFileKey = match.groupValues[1]
        val branchKey = match.groupValues[2]
        // Figma REST API treats a branch key as its own file_key for /v1/files/{key}/nodes.
        val fileKey = if (branchKey.isNotEmpty()) branchKey else mainFileKey
        val queryString = match.groupValues.getOrNull(3) ?: ""

        val nodeMatch = NODE_ID_PARAM_REGEX.find(queryString)
            ?: throw IllegalArgumentException(
                "Figma URL is missing the required 'node-id' query parameter: '$trimmed'."
            )

        val rawNodeId = nodeMatch.groupValues[1]
        val normalizedNodeId = normalizeNodeId(rawNodeId)

        return FigmaTarget.Remote(
            fileKey = fileKey,
            nodeId = normalizedNodeId
        )
    }

    /**
     * Normalizes a node ID string by URL-decoding `%3A` and converting hyphens `-` to colons `:`.
     *
     * Example: "1-65" -> "1:65", "1%3A65" -> "1:65", "1:65" -> "1:65".
     */
    fun normalizeNodeId(rawNodeId: String): String {
        return rawNodeId.trim()
            .replace("%3A", ":", ignoreCase = true)
            .replace('-', ':')
    }

    private fun isExistingFile(pathStr: String): Boolean {
        return try {
            Files.isRegularFile(Path.of(pathStr))
        } catch (_: Exception) {
            false
        }
    }
}
