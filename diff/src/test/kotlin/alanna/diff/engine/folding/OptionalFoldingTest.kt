package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SpacingToleranceRule
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tests that a Compose fold keeps what the removed wrapper says about its content: whether it is optional,
 * e.g. `if (error != null) Text(error, Modifier.padding(top = 4.dp))`, and where it is moved with an offset.
 */
class OptionalFoldingTest {

    private val title = text("Title")
    private val body = text("Body")
    private val error = text("Error")

    private fun text(value: String) = TextNode(value, IrValue.Known(16f))

    private fun column(vararg children: LayoutNode) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        role = ContainerRole.LAYOUT,
        children = children.toList()
    )

    private fun box(padding: PaddingValues, isOptional: Boolean, child: LayoutNode) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.STACK),
        role = ContainerRole.LAYOUT,
        padding = IrValue.Known(padding),
        isOptional = isOptional,
        children = listOf(child)
    )

    private fun errorWithMargin(isOptional: Boolean = true) = box(PaddingValues(topDp = 4f), isOptional, error)

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a text keeps the optionality of the box with its margin`(isOptional: Boolean) {
        val folded = foldComposeTextMainAxisMargins(column(title, errorWithMargin(isOptional)), column(title, error))

        assertEquals(listOf<LayoutNode>(title, error.copy(isOptional = isOptional)), folded.children)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a text keeps the optionality of the box with its side insets`(isOptional: Boolean) {
        val inset = box(PaddingValues.symmetric(horizontalDp = 16f), isOptional, error)

        assertEquals<LayoutNode>(error.copy(isOptional = isOptional), foldSingleChildComposeContainer(inset, error))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a loop keeps the optionality of its column`(isOptional: Boolean) {
        val loop = RepeatNode(nodes = listOf(body))
        val compose = column(title, column(loop).copy(isOptional = isOptional))

        val folded = foldComposeSameDirectionRepeatWrappers(compose, column(title, body))

        assertEquals(listOf<LayoutNode>(title, loop.copy(isOptional = isOptional)), folded.children)
    }

    @Test
    fun `the margin of an optional text counts when the design draws the text`() {
        val folded = foldComposeTextMainAxisMargins(column(title, errorWithMargin()), column(title, error))

        assertEquals(IrValue.Known(Spacing.Uniform(4f)), folded.spacing)
    }

    @Test
    fun `the margin of an optional text does not count when the design leaves the text out`() {
        val compose = column(title, errorWithMargin(), body)

        assertEquals(compose.spacing, foldComposeTextMainAxisMargins(compose, column(title, body)).spacing)
    }

    @Test
    fun `the gap is not fixed when the design draws only some of the optional children`() {
        val hint = text("Hint").copy(isOptional = true)
        val compose = column(title, errorWithMargin(), hint)

        val folded = foldComposeTextMainAxisMargins(compose, column(title, text("4 errors")))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(null, 0f))), folded.spacing)
    }

    @Test
    fun `an optional text with a margin gives no finding when the design leaves it out`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SpacingToleranceRule())))

        assertEquals(emptyList(), engine.diff(column(title, body), column(title, errorWithMargin(), body)))
    }

    @Test
    fun `a required text with a margin is still reported when the design leaves it out`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SpacingToleranceRule())))

        val findings = engine.diff(column(title, body), column(title, errorWithMargin(isOptional = false), body))

        assertEquals(1, findings.count { it.ruleId == "EXTRA_NODE_WARNING" })
    }

    @Test
    fun `the control inside an icon button keeps the button's offset`() {
        val offset = IrValue.Known(LayoutOffset(x = IrValue.Known(DimensionValue.Literal(8f))))
        val control = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.LAYOUT,
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#F9F9F9")))),
            children = listOf(LeafNode(LeafKind.ICON))
        )
        val button = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.ICON_BUTTON,
            constraints = SizingConstraints(offset = offset),
            children = listOf(control)
        )

        assertEquals(offset, foldSingleChildComposeContainer(button).constraints.offset)
    }
}
