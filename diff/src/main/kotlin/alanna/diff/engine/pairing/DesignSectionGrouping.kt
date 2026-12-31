package alanna.diff.engine.pairing

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.isSpacer
import alanna.core.ir.knownValue
import alanna.core.ir.transform.isSystemUiOverlayName
import alanna.diff.engine.pairing.DesignSectionGrouping.AMBIGUOUS
import alanna.diff.engine.pairing.DesignSectionGrouping.MAX_DEPTH
import alanna.diff.engine.pairing.DesignSectionGrouping.groupPlaced
import alanna.diff.engine.pairing.DesignSectionGrouping.layerToGroup
import alanna.diff.engine.scoring.hasKnownText
import alanna.diff.engine.scoring.matchKey
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.filterVisualComposeNodes
import java.util.IdentityHashMap

/**
 * A run of loose design layers grouped into one comparison-only section for a Compose container.
 *
 * @property section Comparison-only design container holding the run, top to bottom.
 * @property members Original design layers in the run.
 * @property composeIndex Index of the Compose container the section belongs to.
 * @property bounds Union of the bounds of the section's layers, or `null` when the run does not start
 *   with the Compose container's first child. The section is not a design layer, so its bounds are not
 *   in [LayoutMatchHints.designBounds]. When a title is kept in the design's navigation bar, the run
 *   starts below it while the Compose column starts with it, so the two top edges differ.
 */
internal data class DesignSection(
    val section: ContainerNode,
    val members: List<LayoutNode>,
    val composeIndex: Int,
    val bounds: DesignBounds?
)

/**
 * Builds the comparison-only container for a run of loose design [layers]. A loose run has no padding,
 * alignment or size of its own, so those values are unknown and are not compared.
 *
 * @param layers Original design layers in the run. The section is named after the first and the last one,
 *   e.g. "Picture – Body text".
 * @param direction Direction in which the layers follow each other.
 * @param spacing Measured gaps between the layers.
 * @param children Children of the section, when some of the layers are gathered in sections of their own.
 * @return The section container.
 */
internal fun looseLayerSection(
    layers: List<LayoutNode>,
    direction: IrValue<LayoutDirection>,
    spacing: IrValue<Spacing>,
    children: List<LayoutNode> = layers
): ContainerNode {
    val unknownSize = IrValue.Unknown("A section of loose layers has no own size")
    val unknownAlignment = IrValue.Unknown("A section of loose layers has no own alignment")
    return ContainerNode(
        direction = direction,
        name = "${layers.first().name ?: "Layer"} – ${layers.last().name ?: "Layer"}",
        spacing = spacing,
        padding = UNMEASURED_SECTION_PADDING,
        alignment = Alignment(primary = unknownAlignment, counter = unknownAlignment),
        constraints = SizingConstraints(horizontal = unknownSize, vertical = unknownSize),
        children = children
    )
}

/** Padding of a section of loose layers, which cannot be measured. */
private val UNMEASURED_SECTION_PADDING = IrValue.Unknown("A section of loose layers has no own padding")

/**
 * Groups loose layers of a design frame without Auto Layout into sections that match Compose containers.
 *
 * A design often places a heading, a text and a picture as separate layers in the screen frame, while the
 * Compose code puts them in one `Column`:
 *
 * ```
 * Design frame (no Auto Layout)        Compose
 *   Picture   (top 100)                Column {
 *   Heading   (top 300)                    Picture()
 *   Body text (top 350)                    Text("Heading")
 *   Button    (top 600)                    Text("Body text")
 *                                      }
 *                                      Button()
 * ```
 *
 * The texts of each Compose container are its anchors. A container is grouped when its anchors sit in at
 * least two design layers and in no layer that holds another container's anchors. The section is the
 * shortest top-to-bottom run of layers that holds those anchors, widened by the number of Compose children
 * before the first and after the last anchored child (the picture above). The section is then compared
 * as one vertical container with the gaps measured from the layer positions.
 *
 * Sections are only formed when every candidate layer has a known position and the anchors are clear:
 * at least half of a container's anchors are found, and each found anchor appears in exactly one layer and
 * in no other Compose container. Unclear cases are left to the normal pairing.
 *
 * A title in the design's top bar is grouped too when the code has no top bar, see [layerToGroup]. The code then
 * writes the title as the first element of its content.
 *
 * When no container has enough texts, for example because they come from data, the only container
 * with several children takes the layers its siblings leave, if one of its own texts is among them.
 */
internal object DesignSectionGrouping {

    /**
     * Finds design sections for the Compose containers in [compose].
     *
     * @param figma Children of a design frame without Auto Layout.
     * @param compose Compose siblings after choices and plain wrappers have been opened.
     * @param hints Design hints holding the original layer bounds and Compose navigation regions.
     * @param roundingDp Overlap allowed between consecutive layers of a vertical section.
     * @return The sections found, in Compose order. Each design layer belongs to at most one section.
     */
    fun group(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>,
        hints: LayoutMatchHints,
        roundingDp: Float = ValidationContext.DESIGN_ROUNDING_DP
    ): List<DesignSection> {
        if (figma.size < 2 || compose.isEmpty()) return emptyList()
        val hasTopBar = compose.any { hints.compose.navigationRegion(it) == NavigationRegion.TOP }
        val originals = IdentityHashMap<LayoutNode, LayoutNode>()
        val layers = figma.mapNotNull { original ->
            layerToGroup(original, hasTopBar)?.also { originals[it] = original }
        }.map { layer -> Placed(layer, hints.findDesignBounds(layer) ?: return emptyList()) }
        return groupPlaced(layers, compose, hints, roundingDp, depth = 0).map { found ->
            DesignSection(
                found.section.node as ContainerNode,
                found.members.map(originals::getValue),
                found.composeIndex,
                found.section.bounds.takeIf { found.startsAtFirstChild }
            )
        }
    }

    /**
     * Returns the layer that can be part of a section for [layer], or `null` when it is left out.
     *
     * Navigation bars are paired on their own, so they are left out. The exception is a top bar that only shows one
     * text while the code has no top bar. The text then stands for the bar, so it can be paired with a title in the
     * code's content, e.g. `Column { Text("Settings"); ... }`.
     *
     * @param layer Child of the design frame.
     * @param hasTopBar Whether the code has a top bar of its own.
     */
    private fun layerToGroup(layer: LayoutNode, hasTopBar: Boolean): LayoutNode? {
        val region = NavigationRegion.fromLabel(layer.name) ?: return layer
        if (region != NavigationRegion.TOP || hasTopBar) return null
        return drawnLeavesOf(layer).singleOrNull() as? TextNode
    }

    /** Collects the texts, icons and pictures in [node], except those of a status bar. */
    private fun drawnLeavesOf(node: LayoutNode): List<LayoutNode> = when {
        isSystemUiOverlayName(node.name) -> emptyList()
        node is ContainerNode -> node.children.flatMap(::drawnLeavesOf)
        else -> listOf(node)
    }

    /**
     * Groups positioned layers for the Compose containers in [compose]. Used for the frame's children and,
     * one level down, for the children of a container whose section holds more layers than it has children.
     *
     * @param layers Positioned layers, in any order.
     * @param compose Compose siblings to find sections for.
     * @param hints Design hints and Compose navigation regions.
     * @param roundingDp Overlap allowed between consecutive layers of a vertical section.
     * @param depth Current nesting level, limited by [MAX_DEPTH].
     * @return The sections found, in Compose order.
     */
    private fun groupPlaced(
        layers: List<Placed>,
        compose: List<LayoutNode>,
        hints: LayoutMatchHints,
        roundingDp: Float,
        depth: Int
    ): List<FoundSection> {
        if (layers.size < 2) return emptyList()
        // Layers ordered top to bottom.
        val candidates = layers.sortedWith(compareBy<Placed> { it.bounds.top }.thenBy { it.bounds.left })
        val layerTexts = candidates.map { collectDesignTexts(it.node) }
        val composeAnchors = compose.map { node ->
            if (node is ContainerNode && hints.compose.navigationRegion(node) == null) collectComposeAnchors(node)
            else emptyList()
        }
        // A text used by two Compose containers does not point to either one.
        val anchorOwners = HashMap<String, Int>()
        composeAnchors.forEachIndexed { index, anchors ->
            anchors.distinct().forEach { text -> anchorOwners.merge(text, index) { _, _ -> AMBIGUOUS } }
        }

        val claimed = BooleanArray(candidates.size)
        val sections = mutableListOf<FoundSection>()
        for (composeIndex in compose.indices) {
            val container = compose[composeIndex] as? ContainerNode ?: continue
            val anchors = composeAnchors[composeIndex].filter { anchorOwners[it] == composeIndex }.distinct()
            if (anchors.size < MIN_ANCHORS) continue
            val run = findRun(container, anchors, layerTexts, anchorOwners, composeIndex, claimed) ?: continue
            val members = run.layers.map { candidates[it] }
            run.layers.forEach { claimed[it] = true }
            val section = buildSection(container, members, hints, roundingDp, depth)
            sections += FoundSection(section, members.map { it.node }, composeIndex, run.startsAtFirstChild)
        }
        if (sections.isEmpty()) {
            findRemainingRun(candidates, compose, composeAnchors, anchorOwners, layerTexts, hints, roundingDp)?.let { (composeIndex, run) ->
                val members = run.map { candidates[it] }
                val section = buildSection(compose[composeIndex] as ContainerNode, members, hints, roundingDp, depth)
                sections += FoundSection(section, members.map { it.node }, composeIndex, startsAtFirstChild = true)
            }
        }
        return sections
    }

    /**
     * Finds the layers of the only Compose container that is left when no container has enough texts
     * of its own. Its texts often come from data, as in
     * `Column { Image(); Column { Text(item.title); Text("Hint") } }`.
     *
     * The container is the only sibling with two or more children. Every other sibling takes one layer,
     * so the siblings before it take the topmost layers and the siblings after it the bottom ones. The
     * rest is the container's run. The run is kept only when:
     * - it has at least two layers, and the skipped layers lie fully above or below it;
     * - at least one of the container's own texts is in the run, and no other container's text is;
     * - no single layer holds all of the container's found texts, because that layer is then the
     *   container's own counterpart.
     *
     * @param layers Positioned layers, top to bottom.
     * @param compose Compose siblings, in order.
     * @param composeAnchors Fixed texts of each Compose sibling.
     * @param anchorOwners The Compose sibling that owns each text, or [AMBIGUOUS].
     * @param layerTexts Texts of each layer.
     * @param hints Compose navigation regions, which are paired on their own.
     * @param roundingDp Overlap allowed between the run and the skipped layers.
     * @return The container's index and its run, or `null` when the case is not clear.
     */
    private fun findRemainingRun(
        layers: List<Placed>,
        compose: List<LayoutNode>,
        composeAnchors: List<List<String>>,
        anchorOwners: Map<String, Int>,
        layerTexts: List<List<String>>,
        hints: LayoutMatchHints,
        roundingDp: Float
    ): Pair<Int, IntRange>? {
        val placed = compose.indices.filter { index ->
            val node = compose[index]
            !node.isSpacer &&
                !(node is ContainerNode && hints.compose.navigationRegion(node) != null)
        }
        // A loop or a condition can take any number of layers, so the others cannot be counted.
        if (placed.any { compose[it] is RepeatNode || compose[it] is ChoiceNode }) return null
        val spread = placed.filter { index ->
            (compose[index] as? ContainerNode)?.let { filterVisualComposeNodes(it.children).size >= 2 } == true
        }
        val composeIndex = spread.singleOrNull() ?: return null
        val before = placed.indexOf(composeIndex)
        val after = placed.size - 1 - before
        val run = before until layers.size - after
        if (run.count() < 2) return null
        // The layers taken by the siblings must sit above or below the run, as in a column.
        val runTop = run.minOf { layers[it].bounds.top }
        val runBottom = run.maxOf { layers[it].bounds.bottom }
        if ((0 until before).any { layers[it].bounds.bottom > runTop + roundingDp }) return null
        if ((run.last + 1 until layers.size).any { layers[it].bounds.top < runBottom - roundingDp }) return null
        if (run.any { index -> layerTexts[index].any { text -> anchorOwners[text]?.let { it != composeIndex } == true } }) return null
        val ownTexts = composeAnchors[composeIndex].filter { anchorOwners[it] == composeIndex }.distinct()
        val foundTexts = ownTexts.filter { text -> run.any { text in layerTexts[it] } }
        if (foundTexts.isEmpty()) return null
        if (foundTexts.size >= 2 && run.any { index -> foundTexts.all { it in layerTexts[index] } }) return null
        return composeIndex to run
    }

    /**
     * Finds the run of layers, as indices into the top-to-bottom layer list, that holds the container's anchors.
     *
     * @return The run, or `null` when the anchors are too few, sit in only one layer, or the run would
     *   include a layer that holds another container's anchors. A container whose second text was
     *   changed has only one found anchor, so it is left to the normal pairing.
     */
    private fun findRun(
        container: ContainerNode,
        anchors: List<String>,
        layerTexts: List<List<String>>,
        anchorOwners: Map<String, Int>,
        composeIndex: Int,
        claimed: BooleanArray
    ): Run? {
        // Each anchor must appear in exactly one layer to point there.
        val layerOfAnchor = anchors.associateWith { anchor ->
            layerTexts.indices.singleOrNull { anchor in layerTexts[it] }
        }
        val anchoredLayers = layerOfAnchor.values.filterNotNull().toSortedSet()
        val foundCount = layerOfAnchor.values.count { it != null }
        // At least half of the anchors are found, and they are spread over two or more layers.
        if (foundCount * 2 < anchors.size || anchoredLayers.size < 2) return null
        fun isForeign(index: Int) = claimed[index] || layerTexts[index].any { text ->
            val owner = anchorOwners[text]
            owner != null && owner != composeIndex
        }
        var first = anchoredLayers.first()
        var last = anchoredLayers.last()
        if ((first..last).any(::isForeign)) return null

        // Compose children before the first and after the last anchored child have a layer of their own,
        // e.g. a picture above the heading.
        fun isSpread(node: LayoutNode) =
            collectComposeAnchors(node).mapNotNull { layerOfAnchor[it] }.toSet().size >= 2
        // Only anchors found in a layer place the children, e.g. a title kept in the design's navigation bar does not.
        val foundAnchors = layerOfAnchor.filterValues { it != null }.keys
        var (leading, trailing) = countEdgeChildren(container, foundAnchors, ::isSpread) ?: return null
        while (leading > 0 && first > 0 && !isForeign(first - 1)) {
            first--
            leading--
        }
        while (trailing > 0 && last < layerTexts.lastIndex && !isForeign(last + 1)) {
            last++
            trailing--
        }
        return Run(first..last, startsAtFirstChild = leading == 0)
    }

    /**
     * A run of layers found for a Compose container.
     *
     * @property layers Indices into the top-to-bottom layer list.
     * @property startsAtFirstChild Whether every Compose child before the first anchored child got a layer,
     *   so the run's top layer is the container's first child.
     */
    private class Run(val layers: IntRange, val startsAtFirstChild: Boolean)

    /**
     * Counts the Compose children before the first and after the last child that holds an anchor.
     * When that child is itself spread over several layers, its own children are counted too,
     * e.g. `LazyColumn { item { Column { Badge(); Text("Heading"); Text("Body") } }; items(...) }`
     * has one child (the badge) before its first anchor and one (the list) after its last.
     *
     * @param container Compose container whose children are counted.
     * @param anchors Texts that point to design layers.
     * @param isSpread Whether a child's anchors sit in two or more design layers.
     * @return The leading and trailing counts, or `null` when no child holds an anchor.
     */
    private fun countEdgeChildren(
        container: ContainerNode,
        anchors: Set<String>,
        isSpread: (LayoutNode) -> Boolean
    ): Pair<Int, Int>? {
        val visual = filterVisualComposeNodes(container.children)
        val anchored = visual.indices.filter { index -> collectComposeAnchors(visual[index]).any(anchors::contains) }
        if (anchored.isEmpty()) return null
        fun inner(node: LayoutNode): Pair<Int, Int>? {
            if (node !is ContainerNode || !isSpread(node)) return null
            return countEdgeChildren(node, anchors, isSpread)
        }
        val innerLeading = inner(visual[anchored.first()])?.first ?: 0
        val innerTrailing = inner(visual[anchored.last()])?.second ?: 0
        return (anchored.first() + innerLeading) to (visual.lastIndex - anchored.last() + innerTrailing)
    }

    /**
     * Builds the comparison-only container for a run of layers. The run is grouped again for the Compose
     * container's own children, so that `LazyColumn { item { Column { ... } }; items(...) }` gets a header
     * section and a list layer.
     * Layers that do not overlap form a vertical section with the measured gaps. Overlapping layers keep
     * the section free-positioned. Padding and sizing are not known for a loose run, so they are not compared.
     *
     * @return The section with the union of its layers' bounds.
     */
    private fun buildSection(
        container: ContainerNode,
        members: List<Placed>,
        hints: LayoutMatchHints,
        roundingDp: Float,
        depth: Int
    ): Placed {
        val visual = filterVisualComposeNodes(container.children)
        var children = members
        var nested = emptyList<FoundSection>()
        if (depth < MAX_DEPTH) {
            nested = groupPlaced(members, visual, hints, roundingDp, depth + 1)
            if (nested.isNotEmpty()) {
                val nestedMembers = IdentityHashMap<LayoutNode, Unit>()
                nested.forEach { found -> found.members.forEach { nestedMembers[it] = Unit } }
                children = (members.filterNot { it.node in nestedMembers } + nested.map { it.section })
                    .sortedWith(compareBy<Placed> { it.bounds.top }.thenBy { it.bounds.left })
            }
        }
        val bounds = children.map { it.bounds }
        val stacked = bounds.zipWithNext().all { (above, below) -> below.top >= above.bottom - roundingDp }
        val direction: IrValue<LayoutDirection> =
            if (stacked) IrValue.Known(LayoutDirection.VERTICAL) else IrValue.Unknown("The section's layers overlap")
        val gaps = bounds.zipWithNext().map { (above, below) -> (below.top - above.bottom).coerceAtLeast(0f) }.toMutableList()
        if (stacked && children.size == visual.size) {
            children = children.mapIndexed { index, child ->
                val found = nested.firstOrNull { it.section === child } ?: return@mapIndexed child
                moveTopInsetIntoSection(child, visual[found.composeIndex], container, index, gaps) ?: child
            }
        }
        val spacing: IrValue<Spacing> = if (stacked) IrValue.Known(Spacing.Variable(gaps)) else IrValue.Absent
        val section = looseLayerSection(members.map { it.node }, direction, spacing, children.map { it.node })
        return Placed(section, DesignBounds.enclosing(bounds))
    }

    /**
     * Compares the space above a nested section as the top padding of its Compose child, when that
     * child holds the space itself. In `Column { Image(); Column(Modifier.padding(top = 25.dp)) { ... } }`
     * the 25dp between the image layer and the next layer is the inner column's padding, not a gap.
     *
     * The measured gap is split: the Compose gap stays a gap, and the rest becomes the nested section's
     * top padding, so a changed padding is reported on the padding.
     *
     * @param section Nested section at [index] among the section's children.
     * @param composeChild Compose child the nested section belongs to.
     * @param container Compose container of the section, which holds the gaps.
     * @param index Position of [section] among the section's children.
     * @param gaps Measured gaps between the section's children, updated in place.
     * @return The nested section with its top padding, or `null` when the case does not apply.
     */
    private fun moveTopInsetIntoSection(
        section: Placed,
        composeChild: LayoutNode,
        container: ContainerNode,
        index: Int,
        gaps: MutableList<Float>
    ): Placed? {
        if (index == 0) return null
        val child = composeChild as? ContainerNode ?: return null
        // A child that paints would show its padding, so the space would be part of the child.
        if (child.style.background != IrValue.Absent || child.style.border != IrValue.Absent) return null
        val padding = child.padding.knownValue() ?: return null
        if (!padding.contributions[PaddingEdge.TOP].isNullOrEmpty() || padding.topDp <= 0f) return null
        val composeGap = when (val spacing = container.spacing) {
            IrValue.Absent -> 0f
            is IrValue.Known -> spacing.value.gapDp(index - 1).knownValue() ?: return null
            is IrValue.Unknown -> return null
        }
        val inset = gaps[index - 1] - composeGap
        if (inset < 0f) return null
        gaps[index - 1] = composeGap
        val node = section.node as? ContainerNode ?: return null
        val sectionPadding = PaddingValues(topDp = inset)
            .withContribution(PaddingEdge.START, UNMEASURED_SECTION_PADDING)
            .withContribution(PaddingEdge.END, UNMEASURED_SECTION_PADDING)
            .withContribution(PaddingEdge.BOTTOM, UNMEASURED_SECTION_PADDING)
        return Placed(node.copy(padding = IrValue.Known(sectionPadding)), section.bounds)
    }

    /** A design layer or section with its position on the canvas. */
    private class Placed(val node: LayoutNode, val bounds: DesignBounds)

    /**
     * A section found by [groupPlaced], with the layers it holds, its Compose container and whether
     * its run starts with that container's first child.
     */
    private class FoundSection(
        val section: Placed,
        val members: List<LayoutNode>,
        val composeIndex: Int,
        val startsAtFirstChild: Boolean
    )

    /** Collects the normalized texts of a design layer and its descendants. */
    private fun collectDesignTexts(node: LayoutNode): List<String> = buildList {
        visit(node, IdentityHashMap()) { if (it is TextNode) normalize(it.text)?.let(::add) }
    }

    /**
     * Collects the fixed texts in a Compose subtree, including all `when` branches.
     * Texts read from state or string resources are skipped, since their wording is not known here.
     */
    private fun collectComposeAnchors(node: LayoutNode): List<String> = buildList {
        visit(node, IdentityHashMap()) { child ->
            if (child is TextNode && hasKnownText(child)) normalize(child.text)?.let(::add)
        }
    }

    /** Visits [node] and its descendants once. Loop templates are skipped, their texts are placeholders. */
    private fun visit(node: LayoutNode, seen: IdentityHashMap<LayoutNode, Unit>, action: (LayoutNode) -> Unit) {
        if (seen.put(node, Unit) != null) return
        action(node)
        when (node) {
            is ContainerNode -> node.children.forEach { visit(it, seen, action) }
            is ChoiceNode -> node.branches.forEach { branch -> branch.nodes.forEach { visit(it, seen, action) } }
            is RepeatNode -> Unit
            else -> Unit
        }
    }

    /** Trims and lowercases a text and folds inner whitespace, or returns `null` for blank text. */
    private fun normalize(text: String): String? =
        text.matchKey().takeIf { it.isNotEmpty() }

    private const val AMBIGUOUS = -1
    private const val MIN_ANCHORS = 2
    private const val MAX_DEPTH = 2
}
