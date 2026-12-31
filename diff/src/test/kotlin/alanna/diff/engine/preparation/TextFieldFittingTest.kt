package alanna.diff.engine.preparation

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.testutils.text
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Tests that the texts of a filled Compose text field are arranged like those in the design. */
class TextFieldFittingTest {

    /** The code has the label and the value directly in the field, and the design has icons around them. */
    @Test
    fun `puts label and value in a column when the design has icons beside them`() {
        val field = field(LayoutDirection.VERTICAL, LABEL, VALUE)

        val fitted = fitFilledTextField(DESIGN_WITH_ICONS, field)

        assertEquals(listOf(listOf(LABEL, VALUE)), fitted.children.map { (it as ContainerNode).children })
    }

    /** The text in the code is the value, so the design's label is the one without a partner. */
    @Test
    fun `names a value without a label after the design value`() {
        val fitted = fitFilledTextField(DESIGN_COLUMN, field(LayoutDirection.HORIZONTAL, VALUE))

        assertEquals(listOf("Value"), fitted.children.map { it.name })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fieldsKept")
    fun `keeps other fields`(case: String, design: ContainerNode, compose: ContainerNode) {
        assertSame(compose, fitFilledTextField(design, compose), case)
    }

    private companion object {
        private val LABEL = text("Title")
        private val VALUE = TextNode("title", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        private val ICON = LeafNode(LeafKind.ICON)
        private val DESIGN_COLUMN = container(LayoutDirection.VERTICAL, LABEL.copy(name = "Label"), text("Dinner").copy(name = "Value"))
        private val DESIGN_WITH_ICONS = container(LayoutDirection.HORIZONTAL, ICON, DESIGN_COLUMN, ICON)

        private fun container(direction: LayoutDirection, vararg children: LayoutNode) =
            ContainerNode(IrValue.Known(direction), children = children.toList())

        private fun field(direction: LayoutDirection, vararg children: LayoutNode) =
            container(direction, *children).copy(role = ContainerRole.TEXT_FIELD)

        @JvmStatic
        fun fieldsKept(): List<Arguments> = listOf(
            arguments("no text field", DESIGN_WITH_ICONS, container(LayoutDirection.VERTICAL, LABEL, VALUE)),
            arguments("empty design field", container(LayoutDirection.HORIZONTAL, ICON, LABEL), field(LayoutDirection.VERTICAL, LABEL, VALUE)),
            arguments("same arrangement", DESIGN_COLUMN, field(LayoutDirection.VERTICAL, LABEL, VALUE)),
            arguments("written text", DESIGN_COLUMN, field(LayoutDirection.HORIZONTAL, LABEL))
        )
    }
}
