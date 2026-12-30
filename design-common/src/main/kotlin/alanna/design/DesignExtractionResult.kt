package alanna.design

import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.LayoutNode

/**
 * Normalized design extraction output produced by a design provider adapter for a single run.
 *
 * @property ir Canonical IR tree ready for diffing or `--dump-ir` output.
 * @property designHints Section bounds, undecorated-frame flags, and shadow layer hints indexed by layer ID.
 * @property designBounds Original canvas bounding boxes of visible design layers indexed by layer ID.
 * @property metrics Local vs. remote network timing breakdown for the ingestion step.
 */
data class DesignExtractionResult(
    val ir: LayoutNode,
    val designHints: Map<String, DesignSectionHints> = emptyMap(),
    val designBounds: Map<String, DesignBounds> = emptyMap(),
    val metrics: DesignIngestionMetrics
)
