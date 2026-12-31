package alanna.diff.rules

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.diff.shared.RuleIds
import alanna.diff.shared.ValidationContext
import alanna.diff.testutils.text
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tests that `Row(Modifier.align(Alignment.End))` in a `Column` counts as a filling design row with its content at the end.
 */
class SelfAlignmentTest {

    private val design = row(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())), PrimaryAlignment.END)

    private fun row(constraints: SizingConstraints, primary: PrimaryAlignment = PrimaryAlignment.START) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        alignment = Alignment(primary = IrValue.Known(primary)),
        constraints = constraints,
        role = ContainerRole.LAYOUT,
        children = listOf(text("Cancel"), text("Save"))
    )

    private fun aligned(place: IrValue<CounterAlignment>) = SizingConstraints(hasSelfAlignment = true, selfAlignment = place)

    private fun isPlaced(constraints: SizingConstraints, parent: LayoutDirection = LayoutDirection.VERTICAL): Boolean =
        isPlacedByOwnAlignment(design, row(constraints), ValidationContext().withParent(IrValue.Known(parent)))

    @ParameterizedTest(name = "align {0} in a {1} parent -> {2}")
    @CsvSource("END, VERTICAL, true", "CENTER, VERTICAL, false", "END, HORIZONTAL, false", "END, STACK, false")
    fun `the place and the parent direction must fit the design`(
        place: CounterAlignment,
        parent: LayoutDirection,
        expected: Boolean
    ) {
        assertEquals(expected, isPlaced(aligned(IrValue.Known(place)), parent))
    }

    @Test
    fun `an alignment that could not be read is not a match`() {
        assertEquals(false, isPlaced(aligned(IrValue.Absent)))
    }

    @Test
    fun `a row with its own width is not a match`() {
        val fixed = aligned(IrValue.Known(CounterAlignment.END)).copy(horizontal = IrValue.Known(SizingRule.FIXED(120f)))

        assertEquals(false, isPlaced(fixed))
    }

    /** Neither the width nor the alignment of the row is reported when it places itself as the design does. */
    @ParameterizedTest(name = "align {0} -> {1} finding(s)")
    @CsvSource("END, 0", "CENTER, 2")
    fun `width and alignment are only reported for another place`(place: CounterAlignment, expected: Int) {
        val context = ValidationContext().withParent(IrValue.Known(LayoutDirection.VERTICAL))
        val compose = row(aligned(IrValue.Known(place)))

        val findings = (SizingConstraintRule().evaluate(design, compose, context) + TopologyRule().evaluate(design, compose, context))
            .filter { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH || it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(expected, findings.size)
    }
}
