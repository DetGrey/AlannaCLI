package alanna.figma.transform

/**
 * Thrown when a target Figma node and its subtree contain no AutoLayout containers (FR-03, NFR-06).
 *
 * Alanna CLI performs deterministic comparison against declarative layout structures
 * and requires Figma AutoLayout (`VERTICAL` or `HORIZONTAL`) instead of raw spatial coordinates.
 *
 * @property nodeId The ID of the root Figma node inspected.
 * @property nodeName The human-readable name of the root Figma node.
 */
class MissingAutoLayoutException(
    val nodeId: String,
    val nodeName: String,
    message: String = "Figma node '$nodeName' ($nodeId) and its subtree do not use AutoLayout (layoutMode = NONE). " +
        "Alanna CLI requires declarative AutoLayout structures to compare deterministically with Jetpack Compose."
) : RuntimeException(message)
