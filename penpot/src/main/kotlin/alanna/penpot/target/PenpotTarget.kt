package alanna.penpot.target

import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import java.nio.file.Path

/**
 * Strongly-typed representation of a Penpot design target.
 */
sealed interface PenpotTarget : DesignTarget {

    override val provider: DesignProviderId
        get() = DesignProviderId.PENPOT

    /**
     * Target pointing to a local exported Penpot JSON file on disk.
     *
     * Supports both single-screen page-object exports (`{ "objects": { ... } }`) and full Penpot
     * file exports (`_file.json` with `data.pagesIndex`).
     *
     * @property jsonPath Path to the local `.json` file.
     * @property pageId Optional page UUID when targeting a specific page inside a full file export.
     * @property boardId Optional board/frame UUID when selecting a specific root board.
     */
    data class LocalFile(
        val jsonPath: Path,
        val pageId: String? = null,
        val boardId: String? = null
    ) : PenpotTarget {
        override val localPath: Path get() = jsonPath
    }
}
