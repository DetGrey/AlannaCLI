package alanna.diff.engine.preparation

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.diff.engine.preparation.ComposeGroupOpeningTest.Companion.ROW_GROUP
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests [openComposeGroups] with a settings screen, whose rows are grouped differently in the code and the design.
 */
class ComposeGroupOpeningTest {

    /**
     * The 16dp between the rows and the 32dp before the version text are both kept.
     */
    @Test
    fun `opens a group when the design has its rows directly in the frame`() {
        val opened = openComposeGroups(column(32f, ROW_GROUP, VERSION), FLAT_DESIGN, LayoutMatchHints())

        val expected = column(32f, PROFILE, FAMILY, VERSION)
            .copy(spacing = IrValue.Known(Spacing.Variable(listOf(16f, 32f))))
        assertEquals(expected, opened)
    }

    /**
     * A distance that cannot be read stays unknown, and the other distance is still compared.
     */
    @Test
    fun `keeps an unreadable distance unknown`() {
        val group = ROW_GROUP.copy(spacing = IrValue.Unknown("Computed spacing"))

        val opened = openComposeGroups(column(32f, group, VERSION), FLAT_DESIGN, LayoutMatchHints())

        assertEquals(IrValue.Known(Spacing.Variable(listOf(null, 32f))), opened.spacing)
    }

    /**
     * A group that paints, pads, has a size, spreads its rows or may be hidden is more than an order of rows.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("keptGroups")
    fun `keeps a group that does more than order its rows`(case: String, group: ContainerNode) {
        val compose = column(32f, group, VERSION)

        assertSame(compose, openComposeGroups(compose, FLAT_DESIGN, LayoutMatchHints()), case)
    }

    /**
     * With the same group in the design, the two groups are compared with each other.
     */
    @Test
    fun `keeps a group that the design has too`() {
        val compose = column(32f, ROW_GROUP, VERSION)

        assertSame(compose, openComposeGroups(compose, compose, LayoutMatchHints()))
    }

    /**
     * An icon in the design is no partner for a settings row, so opening the group would not help.
     */
    @Test
    fun `keeps a group whose rows have no partners in the design`() {
        val compose = column(32f, ROW_GROUP, VERSION)
        val design = column(16f, VERSION, VERSION, VERSION)

        assertSame(compose, openComposeGroups(compose, design, LayoutMatchHints()))
    }

    /**
     * Hugging rows in a centred group would move to the start if the group were opened in a start-aligned column.
     */
    @Test
    fun `keeps a group that places hugging rows differently from its parent`() {
        val group = column(16f, row("Alex"), row("My family")).copy(alignment = CENTERED)
        val compose = column(32f, group, VERSION)

        assertSame(compose, openComposeGroups(compose, FLAT_DESIGN, LayoutMatchHints()))
    }

    /**
     * One long column in a list is opened, and its distance, alignment and code line are used for the comparison.
     */
    @Test
    fun `opens the only column of a list when the design divides it into sections`() {
        val location = SourceLocation("FamilyScreen.kt", line = 108, column = 25)
        val content = column(16f, PROFILE, FAMILY).copy(spacingLocations = listOf(location))
        val list = column(32f, content).copy(alignment = CENTERED)

        val opened = openComposeGroups(list, SECTIONED_DESIGN, LayoutMatchHints())

        assertEquals(content, opened)
    }

    /**
     * Without shared texts it is not known that the design's sections show the content of the column.
     */
    @Test
    fun `keeps the only column of a list when the design shows other texts`() {
        val list = column(32f, column(16f, text("Username"), text("Password"), text("Log in")))

        assertSame(list, openComposeGroups(list, SECTIONED_DESIGN, LayoutMatchHints()))
    }

    /** The last group may fill the rest of the height, because its rows get the same space without it. */
    @Test
    fun `opens the last group when it fills the rest of the space`() {
        val opened = openComposeGroups(column(16f, VERSION, FILLING_GROUP), column(16f, VERSION, PROFILE, FAMILY), LayoutMatchHints())

        assertEquals(listOf(VERSION, PROFILE, FAMILY), opened.children)
    }

    /** A filling group pushes what comes after it to the bottom, so it does more than order its rows. */
    @Test
    fun `keeps a filling group before other content`() {
        val compose = column(32f, FILLING_GROUP, VERSION)

        assertSame(compose, openComposeGroups(compose, FLAT_DESIGN, LayoutMatchHints()))
    }

    /** `Scaffold(topBar = { Bar() }) { padding -> Column(Modifier.padding(padding)) { ... } }`. */
    @Test
    fun `opens the body of a scaffold when the design has its rows beside the bar`() {
        val rows = listOf(PROFILE, FAMILY, fillingRow("Help"), text("Only in the code"))
        val design = column(16f, VERSION, PROFILE, FAMILY, fillingRow("Help"))

        val opened = openComposeGroups(scaffold(BODY.copy(children = rows)), design, LayoutMatchHints())

        assertEquals(listOf(VERSION) + rows, opened.children)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptBodies")
    fun `keeps the body of a scaffold`(case: String, body: ContainerNode, design: ContainerNode) {
        val scaffold = scaffold(body)

        assertSame(scaffold, openComposeGroups(scaffold, design, LayoutMatchHints()), case)
    }

    companion object {
        private val CENTERED = Alignment(counter = IrValue.Known(CounterAlignment.CENTER))
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#3A233D"))))
        private val PROFILE = fillingRow("Alex")
        private val FAMILY = fillingRow("My family")
        private val VERSION = text("Version 2.4.0")
        private val ROW_GROUP = column(16f, PROFILE, FAMILY)
        private val FLAT_DESIGN = column(16f, PROFILE, FAMILY, VERSION)
        private val SECTIONED_DESIGN = column(32f, column(8f, PROFILE), column(8f, FAMILY))

        private val FILLING_GROUP = ROW_GROUP.copy(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FILL())))
        private val BODY = ROW_GROUP.copy(role = ContainerRole.LAYOUT)

        private fun scaffold(body: ContainerNode) = column(0f, VERSION, body).copy(role = ContainerRole.SCAFFOLD)

        /** A body with its own padding, and a design that has the same body. */
        @JvmStatic
        fun keptBodies(): List<Arguments> = listOf(
            arguments("own padding", BODY.copy(padding = IrValue.Known(PaddingValues(topDp = 8f))), column(16f, VERSION, PROFILE, FAMILY)),
            arguments("same body in the design", BODY, column(0f, VERSION, ROW_GROUP))
        )

        /** Groups that differ from [ROW_GROUP] in one property that opening would lose. */
        @JvmStatic
        fun keptGroups(): List<Arguments> = listOf(
            arguments("painted", ROW_GROUP.copy(style = PAINT)),
            arguments("padded", ROW_GROUP.copy(padding = IrValue.Known(PaddingValues(topDp = 8f)))),
            arguments("fixed height", ROW_GROUP.copy(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(200f))))),
            arguments("spread rows", ROW_GROUP.copy(alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))),
            arguments("optional", ROW_GROUP.copy(isOptional = true))
        )

        private fun column(gapDp: Float, vararg children: LayoutNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(gapDp)),
            children = children.toList()
        )

        private fun row(label: String) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text(label)))

        private fun fillingRow(label: String) =
            row(label).copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
    }
}
