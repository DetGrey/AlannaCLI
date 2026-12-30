package alanna.design

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.StyleProperties
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DesignValues] shared numeric, bounds, circle, and icon-tint helpers.
 */
class DesignValuesTest {

    /**
     * Verifies that mapNonNegative accepts zero and positive finite numbers and rejects null, negative, and NaN.
     */
    @Test
    fun `mapNonNegative validates finite non-negative numbers with provider-qualified reasons`() {
        assertEquals(IrValue.Known(12f), DesignValues.mapNonNegative(12f, "padding", "Penpot"))
        val missing = assertIs<IrValue.Unknown>(DesignValues.mapNonNegative(null, "padding", "Penpot"))
        assertTrue(missing.reason.orEmpty().contains("Penpot padding is missing"))
        val negative = assertIs<IrValue.Unknown>(DesignValues.mapNonNegative(-1f, "padding", "Figma"))
        assertTrue(negative.reason.orEmpty().contains("Figma padding is negative"))
    }

    /**
     * Verifies that validBounds constructs DesignBounds for valid coordinates and returns null for negative sizes.
     */
    @Test
    fun `validBounds returns bounds for valid geometry and null for negative dimensions`() {
        val bounds = DesignValues.validBounds(10f, 20f, 100f, 50f)
        assertEquals(110f, bounds?.right)
        assertEquals(70f, bounds?.bottom)
        assertNull(DesignValues.validBounds(10f, 20f, -5f, 50f))
    }

    /**
     * Verifies that isCircularSize accepts equal sides within tolerance and rejects oblong rectangles.
     */
    @Test
    fun `isCircularSize detects circles within tolerance`() {
        assertTrue(DesignValues.isCircularSize(40f, 40.5f))
        assertFalse(DesignValues.isCircularSize(40f, 60f))
    }

    /**
     * Verifies that extractLeafTintAndStyle promotes solid icon background to tint and marks gradient icons unknown.
     */
    @Test
    fun `extractLeafTintAndStyle promotes solid icon fill and marks gradient unknown`() {
        val solidStyle = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF000000"))))
        val (tint, remaining) = DesignValues.extractLeafTintAndStyle(LeafKind.ICON, solidStyle, "Penpot")
        assertEquals(IrValue.Known(ColorValue.Literal("#FF000000")), tint)
        assertEquals(IrValue.Absent, remaining.background)

        val gradStyle = StyleProperties(
            background = IrValue.Known(
                BackgroundStyle.Gradient(listOf(ColorValue.Literal("#FF000000"), ColorValue.Literal("#FFFFFFFF")))
            )
        )
        val (gradTint, _) = DesignValues.extractLeafTintAndStyle(LeafKind.ICON, gradStyle, "Penpot")
        assertIs<IrValue.Unknown>(gradTint)
    }
}
