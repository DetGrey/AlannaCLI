package alanna.diff.rules

import alanna.core.ir.IrValue
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.diff.engine.ValidationContext
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/** Tests text properties on a pair that the matcher has already committed. */
class TextConformanceTest {
    /**
     * Layouts are read from left to right, so `TextAlign.Start` matches a design text aligned left and
     * differs from one aligned to the centre or the right.
     */
    @ParameterizedTest
    @CsvSource("LEFT,0", "CENTER,1", "RIGHT,1")
    fun `compares logical start alignment as the left edge`(designAlign: TextAlign, mismatches: Int) {
        val design = TextNode("Label", IrValue.Known(20f), textAlign = IrValue.Known(designAlign))
        val source = design.copy(textAlign = IrValue.Known(TextAlign.START))

        val findings = StyleTokenRule().evaluate(design, source, ValidationContext())

        assertEquals(mismatches, findings.count { it.ruleId == "TEXT_ALIGNMENT_MISMATCH" })
    }
}
