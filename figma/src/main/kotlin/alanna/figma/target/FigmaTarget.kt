package alanna.figma.target

import java.nio.file.Path

/**
 * Strongly-typed representation of a Figma design target (FR-05).
 */
sealed interface FigmaTarget {

    /**
     * Target pointing to a remote Figma Cloud API resource (with transparent local caching).
     *
     * @property fileKey The unique identifier of the Figma file.
     * @property nodeId The normalized target node ID (e.g., "1:65").
     */
    data class Remote(
        val fileKey: String,
        val nodeId: String
    ) : FigmaTarget

    /**
     * Target pointing to a local pre-extracted Figma JSON response file on disk.
     *
     * @property jsonPath Path to the local `.json` file.
     * @property nodeId Optional target node ID (if the file contains multiple nodes).
     */
    data class LocalFile(
        val jsonPath: Path,
        val nodeId: String? = null
    ) : FigmaTarget
}
