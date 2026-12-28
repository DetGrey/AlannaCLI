package alanna.compose.parser.modifiers

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutWeight
import alanna.core.ir.SizingConstraints
import alanna.core.ir.StyleProperties
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Unit tests for [ModifierValues], verifying how the values of a modifier chain are laid over a node's own.
 */
class ModifierValuesTest {

    private val componentRadius = IrValue.Known(CornerRadius.all(12f))
    private val red = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000")))

    private fun node(style: StyleProperties = StyleProperties(), constraints: SizingConstraints = SizingConstraints()) =
        ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), style = style, constraints = constraints)

    /** A known or unread radius from the modifiers replaces the component's own; without one it is kept. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["known", "unknown", "absent"])
    fun `replaces a component's radius only when a modifier sets one`(case: String) {
        val radius: IrValue<CornerRadius> = when (case) {
            "known" -> IrValue.Known(CornerRadius.all(4f))
            "unknown" -> IrValue.Unknown("Clip shape could not be read")
            else -> IrValue.Absent
        }

        // The border keeps the values from being empty when the radius is absent.
        val result = ModifierValues(cornerRadius = radius, border = IrValue.Unknown("Border could not be read"))
            .applyTo(node(StyleProperties(cornerRadius = componentRadius)))

        assertEquals(if (case == "absent") componentRadius else radius, result.style.cornerRadius)
    }

    /** One IR paint cannot describe a background drawn on top of the component's own. */
    @Test
    fun `marks a background on top of another as unknown`() {
        val result = ModifierValues(background = red).applyTo(node(StyleProperties(background = red)))

        assertEquals(IrValue.Unknown("Multiple background paints"), result.style.background)
    }

    /** Without modifiers the node is returned as it is. */
    @Test
    fun `leaves a node without modifiers unchanged`() {
        val node = node()

        assertSame(node, ModifierValues().applyTo(node))
    }

    /** A padding wrapper carries the weight, so the inner node must lose its own. */
    @Test
    fun `removes the weight from a node whose wrapper carries it`() {
        val weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))

        val result = ModifierValues().applyTo(node(constraints = SizingConstraints(weight = weight)), keepWeight = false)

        assertEquals(IrValue.Absent, result.constraints.weight)
    }
}
