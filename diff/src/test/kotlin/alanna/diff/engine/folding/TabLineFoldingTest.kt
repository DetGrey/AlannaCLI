package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.diff.shared.soleContentOf
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Tests that the lines a Compose tab row draws itself are left out of the design, and that other lines are kept. */
class TabLineFoldingTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("tabRows")
    fun `leaves out the mark of the selected tab`(case: String, tabRow: ContainerNode) {
        val design = withoutTabLines(DESIGN_TABS, tabRow)

        assertEquals(listOf(listOf(FIRST), listOf(SECOND)), design.children.map { (it as ContainerNode).children }, case)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tabRowParents")
    fun `leaves out the line below the tabs`(case: String, compose: ContainerNode) {
        assertEquals(column(DESIGN_TABS, BODY), withoutTabLines(column(DESIGN_TABS, LINE, BODY), compose), case)
    }

    /** `[Content[tabs, line, body], menu on top]`, where the code's children are paired with those in `Content`. */
    @Test
    fun `leaves out the line inside the only child in the flow`() {
        val menu = column(text("Sort")).copy(isOverlay = true)

        val design = withoutTabLines(column(column(DESIGN_TABS, LINE, BODY), menu), column(TAB_ROW, BODY))

        assertEquals(column(column(DESIGN_TABS, BODY), menu), design)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("linesKept")
    fun `keeps other lines`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(design, withoutTabLines(design, compose), case)
    }

    /** A design kit can put the mark in a low frame, inside the state layer of the tab. */
    @ParameterizedTest(name = "{0} frames around the tab content")
    @ValueSource(ints = [0, 1, 2, 3])
    fun `leaves out a framed mark inside the frames of a tab`(frames: Int) {
        val content = column(FIRST, framedMark(heightDp = 6f))
        val design = row((1..frames).fold(content) { inner, _ -> column(inner) }, column(SECOND))

        val stripped = withoutTabLines(design, TAB_ROW).children.first()

        assertEquals(FIRST, soleContentOf(stripped).let { if (it is ContainerNode) it.children.single() else it })
    }

    private companion object {
        private val FIRST = text("First")
        private val SECOND = text("Second")
        private val BODY = column(text("Body"), text("More"))
        private val MARK = line(3f)
        private val LINE = line(1f)
        private val DESIGN_TABS = row(column(FIRST, MARK), column(SECOND))
        private val TAB_ROW = row(column(FIRST), column(SECOND)).copy(role = ContainerRole.TAB_ROW)

        private fun row(vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = children.toList())

        private fun column(vararg children: LayoutNode) = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL), children = children.toList(), role = ContainerRole.LAYOUT
        )

        private fun line(heightDp: Float) = LeafNode(
            kind = LeafKind.GENERIC,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(heightDp))
            )
        )

        private fun framedMark(heightDp: Float) = column(line(3f)).copy(
            constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(heightDp)))
        )

        @JvmStatic
        fun tabRows(): List<Arguments> = listOf(
            arguments("written tabs", TAB_ROW),
            arguments("tabs from a loop", TAB_ROW.copy(children = listOf(RepeatNode(nodes = listOf(column(FIRST))))))
        )

        @JvmStatic
        fun tabRowParents(): List<Arguments> = listOf(
            arguments("column", column(TAB_ROW, BODY)),
            arguments("body of a scaffold", column(column(TAB_ROW, BODY)).copy(role = ContainerRole.SCAFFOLD))
        )

        @JvmStatic
        fun linesKept(): List<Arguments> = listOf(
            arguments("no tab row in the code", column(DESIGN_TABS, LINE, BODY), column(row(FIRST, SECOND), BODY)),
            arguments("own divider in the code", column(DESIGN_TABS, LINE, BODY), column(TAB_ROW, LeafNode(LeafKind.DIVIDER), BODY)),
            arguments("own line in a tab", DESIGN_TABS, TAB_ROW.copy(children = listOf(column(FIRST, MARK), column(SECOND)))),
            arguments("high frame around a line", row(column(FIRST, framedMark(heightDp = 24f)), column(SECOND)), TAB_ROW),
            arguments("line further down", column(DESIGN_TABS, BODY, LINE), column(TAB_ROW, BODY)),
            arguments("thick bar below the tabs", column(DESIGN_TABS, line(8f), BODY), column(TAB_ROW, BODY))
        )
    }
}
