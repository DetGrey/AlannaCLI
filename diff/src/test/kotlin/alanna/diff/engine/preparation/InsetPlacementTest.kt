package alanna.diff.engine.preparation

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Tests how space is compared when the design and the code write it in different places. */
class InsetPlacementTest {

    /** `Column(Modifier.padding(8.dp).clip(shape))` against a frame with 8dp padding. */
    @Test
    fun `reads a margin as padding when nothing is painted`() {
        val compose = column(TITLE, COUNT).copy(margin = INSET, padding = IrValue.Absent)

        assertEquals(compose.copy(padding = INSET, margin = IrValue.Absent), readMarginAsPadding(PADDED_DESIGN, compose))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("visibleMargins")
    fun `keeps a margin that differs from padding`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(compose, readMarginAsPadding(design, compose), case)
    }

    /** The 4dp in the frame go to each text, and the gaps outside and inside the frame are kept. */
    @Test
    fun `moves the side padding of a frame to its texts`() {
        val opened = moveGroupInsetToChildren(column(PICTURE, TEXT_GROUP), CODE_WITH_PADDED_TEXTS, HINTS)

        val expected = column(PICTURE, padded(TITLE), padded(COUNT))
            .copy(spacing = IrValue.Known(Spacing.Variable(listOf(OUTER_GAP_DP, INNER_GAP_DP))))
        assertEquals(expected, opened)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptGroups")
    fun `keeps a frame that the code does not spread over its texts`(case: String, group: ContainerNode, compose: ContainerNode) {
        val design = column(PICTURE, group)

        assertSame(design, moveGroupInsetToChildren(design, compose, HINTS), case)
    }

    /** The sides go to every section, and the distance between two sections becomes the top padding of the last. */
    @Test
    fun `moves the padding of a frame around sections to each section`() {
        val opened = moveSectionGroupInsetToItems(column(PICTURE, SECTION_GROUP), CODE_WITH_SECTIONS, HINTS)

        val expected = column(PICTURE, section(topDp = 4f), section(topDp = INNER_GAP_DP))
            .copy(spacing = IrValue.Known(Spacing.Variable(listOf(OUTER_GAP_DP, 0f))))
        assertEquals(expected, opened)
    }

    /** `Column(Modifier.padding(bottom = 24.dp))` in the loop has the distance below each section. */
    @Test
    fun `puts the distance between sections where the code has it`() {
        val item = PLAIN_LAYER.copy(padding = IrValue.Known(PaddingValues(startDp = 4f, bottomDp = 24f)))

        val opened = moveSectionGroupInsetToItems(column(PICTURE, SECTION_GROUP), listOfSections(item), HINTS)

        assertEquals(listOf(section(topDp = 4f, bottomDp = INNER_GAP_DP), section()), opened.children.drop(1))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptSectionGroups")
    fun `keeps a frame that is no group of sections in a loop`(case: String, group: ContainerNode, compose: ContainerNode) {
        val design = column(PICTURE, group)

        assertSame(design, moveSectionGroupInsetToItems(design, compose, HINTS), case)
    }

    /** The side padding goes to both layers, the top to the first and the bottom to the last. */
    @Test
    fun `moves the padding of a column to the layers of a box`() {
        val moved = moveColumnPaddingToLayers(LAYERED_DESIGN, box(PLAIN_LAYER, PAINTED_LAYER))

        val expected = LAYERED_DESIGN.copy(
            padding = IrValue.Absent,
            children = listOf(
                PLAIN_LAYER.copy(padding = IrValue.Known(PaddingValues(startDp = INSET_DP, topDp = INSET_DP, endDp = INSET_DP))),
                PLAIN_LAYER.copy(margin = IrValue.Known(PaddingValues(startDp = INSET_DP, endDp = INSET_DP, bottomDp = INSET_DP)))
            )
        )
        assertEquals(expected, moved)
    }

    /** A box does not share its height between its children. */
    @Test
    fun `leaves out the layout weight of a layer`() {
        val weighted = PLAIN_LAYER.copy(constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))))
        val design = LAYERED_DESIGN.copy(children = listOf(weighted, PLAIN_LAYER))

        val moved = moveColumnPaddingToLayers(design, box(PLAIN_LAYER, PAINTED_LAYER))

        assertEquals(IrValue.Absent, moved.children.first().constraints.weight)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unlayeredPairs")
    fun `keeps the padding of a column that is not layers in a box`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(design, moveColumnPaddingToLayers(design, compose), case)
    }

    private companion object {
        private const val INSET_DP = 8f
        private const val OUTER_GAP_DP = 12f
        private const val INNER_GAP_DP = 2f
        private val INSET = IrValue.Known(PaddingValues(startDp = INSET_DP, topDp = INSET_DP, endDp = INSET_DP, bottomDp = INSET_DP))
        private val SIDE_INSET = IrValue.Known(PaddingValues(startDp = 4f))
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF181818"))))

        private val PICTURE = LeafNode(LeafKind.IMAGE)
        private val TITLE = text("Title")
        private val COUNT = text("12")
        private val PADDED_DESIGN = column(TITLE, COUNT).copy(padding = INSET)
        private val TEXT_GROUP = column(TITLE, COUNT)
            .copy(padding = SIDE_INSET, spacing = IrValue.Known(Spacing.Uniform(INNER_GAP_DP)), id = "group")
        private val HINTS = LayoutMatchHints(mapOf("group" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = true)))
        private val CODE_WITH_PADDED_TEXTS = column(PICTURE, padded(TITLE), padded(COUNT))

        private val PLAIN_LAYER = column(TITLE, COUNT)
        private val PAINTED_LAYER = PLAIN_LAYER.copy(style = PAINT)

        // Design: a frame with 4dp at the start and the top around two sections.
        private val SECTION_GROUP = column(PLAIN_LAYER, PLAIN_LAYER).copy(
            padding = IrValue.Known(PaddingValues(startDp = 4f, topDp = 4f)),
            spacing = IrValue.Known(Spacing.Uniform(INNER_GAP_DP)),
            id = "group"
        )
        private val PADDED_SECTION = PLAIN_LAYER.copy(padding = IrValue.Known(PaddingValues(startDp = 4f, topDp = 24f)))
        private val CODE_WITH_SECTIONS = listOfSections(PADDED_SECTION)
        private val LAYERED_DESIGN = column(PLAIN_LAYER, PLAIN_LAYER).copy(padding = INSET)

        private fun column(vararg children: LayoutNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(OUTER_GAP_DP)),
            children = children.toList()
        )

        /** `LazyColumn { item { Image() }; items(sections) { item } }`, where the list has no spacing of its own. */
        private fun listOfSections(item: LayoutNode) =
            column(PICTURE, RepeatNode(nodes = listOf(item))).copy(spacing = IrValue.Absent)

        /** A section of the opened frame, which keeps 4dp at the start. */
        private fun section(topDp: Float = 0f, bottomDp: Float = 0f) = box(PLAIN_LAYER)
            .copy(padding = IrValue.Known(PaddingValues(startDp = 4f, topDp = topDp, bottomDp = bottomDp)), id = "group")

        private fun box(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.STACK), children = children.toList())

        /** `Text(value, Modifier.padding(start = 4.dp))`. */
        private fun padded(content: LayoutNode) = box(content).copy(padding = SIDE_INSET)

        @JvmStatic
        fun visibleMargins(): List<Arguments> {
            val compose = column(TITLE, COUNT).copy(margin = INSET, padding = IrValue.Absent)
            return listOf(
                arguments("painted code", PADDED_DESIGN, compose.copy(style = PAINT)),
                arguments("painted design", PADDED_DESIGN.copy(style = PAINT), compose),
                arguments("padding in the code too", PADDED_DESIGN, compose.copy(padding = INSET)),
                arguments("margin in the design", PADDED_DESIGN.copy(margin = INSET), compose),
                arguments("no padding in the design", column(TITLE, COUNT), compose)
            )
        }

        @JvmStatic
        fun keptGroups(): List<Arguments> = listOf(
            arguments("texts without padding", TEXT_GROUP, column(PICTURE, TITLE, COUNT)),
            arguments("one padded text", TEXT_GROUP, column(PICTURE, padded(TITLE), COUNT)),
            arguments("another number of children", TEXT_GROUP, column(PICTURE, padded(TITLE))),
            arguments("texts in a row", TEXT_GROUP, CODE_WITH_PADDED_TEXTS.copy(direction = IrValue.Known(LayoutDirection.HORIZONTAL))),
            arguments("an unknown frame", TEXT_GROUP.copy(id = "other"), CODE_WITH_PADDED_TEXTS),
            arguments("padding above the texts", TEXT_GROUP.copy(padding = INSET), CODE_WITH_PADDED_TEXTS),
            arguments("a loop", TEXT_GROUP, column(PICTURE, RepeatNode(nodes = listOf(padded(TITLE))), padded(COUNT)))
        )

        @JvmStatic
        fun keptSectionGroups(): List<Arguments> = listOf(
            arguments("spacing in the code", SECTION_GROUP, CODE_WITH_SECTIONS.copy(spacing = IrValue.Known(Spacing.Uniform(OUTER_GAP_DP)))),
            arguments("sections without padding", SECTION_GROUP, listOfSections(PLAIN_LAYER)),
            arguments("no loop", SECTION_GROUP, column(PICTURE, PADDED_SECTION).copy(spacing = IrValue.Absent)),
            arguments("a frame without side padding", SECTION_GROUP.copy(padding = IrValue.Known(PaddingValues(topDp = 4f))), CODE_WITH_SECTIONS),
            arguments("a frame that may draw something", SECTION_GROUP.copy(id = "other"), CODE_WITH_SECTIONS),
            // The frame holds a title and a text, just like the item of the loop.
            arguments("one section", TEXT_GROUP, CODE_WITH_SECTIONS)
        )

        @JvmStatic
        fun unlayeredPairs(): List<Arguments> = listOf(
            arguments("column in the code", LAYERED_DESIGN, column(PLAIN_LAYER, PAINTED_LAYER)),
            arguments("row in the design", LAYERED_DESIGN.copy(direction = IrValue.Known(LayoutDirection.HORIZONTAL)), box(PLAIN_LAYER, PAINTED_LAYER)),
            arguments("another number of layers", LAYERED_DESIGN, box(PLAIN_LAYER, PAINTED_LAYER, PLAIN_LAYER)),
            arguments("a text as layer", LAYERED_DESIGN.copy(children = listOf(PLAIN_LAYER, TITLE)), box(PLAIN_LAYER, TITLE)),
            arguments("unreadable padding", LAYERED_DESIGN.copy(padding = IrValue.Unknown("Variable")), box(PLAIN_LAYER, PAINTED_LAYER))
        )
    }
}
