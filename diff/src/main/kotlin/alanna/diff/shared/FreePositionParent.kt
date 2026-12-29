package alanna.diff.shared

import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds

/**
 * The parents of a pair whose design parent is a frame without Auto Layout.
 *
 * Such a frame has no padding or spacing. It places each child at a position, so the inset that
 * Compose writes as `Modifier.padding(...)` is the child's distance from the frame's edges or from
 * the sibling above it.
 *
 * @property designParentBounds Bounding box of the design frame without Auto Layout.
 * @property designSiblingBounds Bounding boxes of the frame's visible children.
 * @property composeParent Compose container paired with the design frame.
 */
data class FreePositionParent(
    val designParentBounds: DesignBounds,
    val designSiblingBounds: List<DesignBounds>,
    val composeParent: ContainerNode
)
