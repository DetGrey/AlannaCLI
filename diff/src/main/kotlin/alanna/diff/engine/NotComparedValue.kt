package alanna.diff.engine

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation

/**
 * A value of a matched node pair that was not compared, because one side is unknown or a rule
 * cannot decide it. For example, a text colour from a theme token that could not be resolved.
 * It is not a finding: it does not change the exit code, but the report shows how many there are.
 *
 * @property property Compared property, e.g. `text color` or `vertical sizing`.
 * @property reason Why the value was not compared, e.g. the reason of an unknown IR value.
 * @property sourceLocation Compose source location of the node, if known.
 * @property figmaNodeId Figma node ID of the design side, if known.
 * @property figmaNodeName Figma layer name of the design side, if known.
 */
data class NotComparedValue(
    val property: String,
    val reason: String,
    val sourceLocation: SourceLocation? = null,
    val figmaNodeId: String? = null,
    val figmaNodeName: String? = null
)

/**
 * Collects the [NotComparedValue]s of one diff run. Every [ValidationContext] copied from the same
 * context shares one collector, so rules deep in the tree add to the same list.
 *
 * A value seen again at the same Compose location, e.g. once per item of a loop, is kept once.
 */
class NotComparedCollector {
    private val seen = HashSet<Key>()
    private val collected = mutableListOf<NotComparedValue>()

    /**
     * Records that [property] of the pair [figma] and [compose] was not compared.
     *
     * @param property Compared property, e.g. `text color`.
     * @param reason Why it was not compared.
     * @param figma Design node of the pair.
     * @param compose Compose node of the pair.
     */
    fun add(property: String, reason: String, figma: LayoutNode, compose: LayoutNode) {
        val value = NotComparedValue(
            property = property,
            reason = reason,
            sourceLocation = compose.sourceLocation,
            figmaNodeId = figma.id,
            figmaNodeName = figma.name
        )
        // Without a Compose location, the design node tells two values apart.
        val key = Key(property, reason, value.sourceLocation, if (value.sourceLocation == null) value.figmaNodeId else null)
        if (seen.add(key)) collected.add(value)
    }

    /**
     * Returns the recorded values in the order they were found.
     */
    fun values(): List<NotComparedValue> = collected.toList()

    /** Identifies one recorded value for deduplication. */
    private data class Key(
        val property: String,
        val reason: String,
        val location: SourceLocation?,
        val figmaNodeId: String?
    )
}

/**
 * Result of one diff run: the findings and the values that were not compared.
 *
 * @property diagnostics Ordered findings, as returned by [ConformanceDiffEngine.diff].
 * @property notCompared Values of matched pairs that were not compared.
 */
data class DiffReport(
    val diagnostics: List<LayoutDiagnostic>,
    val notCompared: List<NotComparedValue> = emptyList()
)
