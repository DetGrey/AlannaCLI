package alanna.design

import java.nio.file.Path

/**
 * Common target contract implemented by design-provider target models (such as Figma and Penpot)
 * so the CLI and orchestrator can route, watch, and cache targets uniformly.
 */
interface DesignTarget {
    /** Provider that owns and interprets this target. */
    val provider: DesignProviderId

    /**
     * Local filesystem path when this target points to an offline design file on disk,
     * or `null` when this target points to a remote API resource.
     */
    val localPath: Path?
}
