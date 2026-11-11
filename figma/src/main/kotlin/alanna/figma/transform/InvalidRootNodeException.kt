package alanna.figma.transform

/**
 * Thrown when a root [alanna.figma.model.FigmaNode] cannot be mapped to any meaningful
 * canonical IR [alanna.core.ir.LayoutNode] (for instance an empty or unsupported root element
 * such as a `SLICE` or empty `SECTION`).
 *
 * @property nodeId The Figma node identifier that failed transformation.
 * @property nodeName Human-readable Figma node name.
 * @property nodeType Raw Figma node type string.
 */
class InvalidRootNodeException(
    val nodeId: String,
    val nodeName: String,
    val nodeType: String,
    message: String = "Root node '$nodeName' (id=$nodeId, type=$nodeType) cannot be mapped to a valid IR layout node."
) : RuntimeException(message)
