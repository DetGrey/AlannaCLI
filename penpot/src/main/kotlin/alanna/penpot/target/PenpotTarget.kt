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
     * Target pointing to a remote Penpot file/page/board fetched via the Penpot RPC API
     * (`/api/rpc/command/get-file`) with transparent local disk caching.
     *
     * @property host Base URL of the Penpot instance (e.g. `"https://design.penpot.app"`), without trailing slash.
     * @property fileId UUID of the Penpot file (`file-id` query parameter).
     * @property pageId UUID of the Penpot page (`page-id` query parameter).
     * @property boardId Optional UUID of the target root board (`board-id` query parameter).
     */
    data class Remote(
        val host: String,
        val fileId: String,
        val pageId: String,
        val boardId: String? = null
    ) : PenpotTarget {
        override val localPath: Path? get() = null
    }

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
