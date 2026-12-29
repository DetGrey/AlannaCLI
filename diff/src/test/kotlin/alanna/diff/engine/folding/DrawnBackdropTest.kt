package alanna.diff.engine.folding

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.diff.shared.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.test.assertEquals

/**
 * Tests for a round button whose circle is a shape in the design and a picture in the code, e.g.
 * `Box { Image(circle, null, Modifier.fillMaxSize()); Image(ticket, null) }`.
 */
class DrawnBackdropTest {

    private val fill: IrValue<SizingRule> = IrValue.Known(SizingRule.FILL())
    private val icon = LeafNode(LeafKind.IMAGE)
    private val surfaceStyle = StyleProperties(
        background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#26FFFFFF"))),
        cornerRadius = IrValue.Known(CornerRadius.Circular)
    )

    /** The design button after its "Ellipse 266" is left out and the paint is moved onto the group. */
    private val design = ContainerNode(
        direction = IrValue.Unknown("No Auto Layout"),
        children = listOf(LeafNode(LeafKind.ICON)),
        id = "button",
        style = surfaceStyle
    )

    private fun backdrop(kind: LeafKind) = LeafNode(kind, constraints = SizingConstraints(horizontal = fill, vertical = fill))

    private fun button(backdropKind: LeafKind = LeafKind.IMAGE) =
        ContainerNode(IrValue.Known(LayoutDirection.STACK), children = listOf(backdrop(backdropKind), icon))

    private fun hints(shapeIds: Set<String>) = LayoutMatchHints(
        designSections = mapOf("button" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = false, shadowLayerIds = shapeIds))
    )

    /** Only a picture is left out. Other drawn layers, such as a painted box, have values to compare. */
    @ParameterizedTest(name = "background layer {0}")
    @EnumSource(LeafKind::class, names = ["IMAGE", "GENERIC"])
    fun `leaves out a background picture`(kind: LeafKind) {
        val compose = button(kind)

        val expected = if (kind == LeafKind.IMAGE) listOf(icon) else compose.children
        assertEquals(expected, DrawnBackdrop.withoutPicture(design, compose, hints(setOf("ellipse"))).children)
    }

    @Test
    fun `keeps the picture when the design has no surface shape`() {
        val compose = button()

        assertEquals(compose, DrawnBackdrop.withoutPicture(design, compose, hints(emptySet())))
    }

    @Test
    fun `removes the surface paint that the picture draws`() {
        assertEquals(StyleProperties(), DrawnBackdrop.withoutSurfacePaint(design, button(), ValidationContext()).style)
    }

    /** `Modifier.clip(CircleShape)` has readable corners, so they are still compared. */
    @Test
    fun `keeps a surface value that the code also sets`() {
        val clipped = button().copy(style = StyleProperties(cornerRadius = surfaceStyle.cornerRadius))

        val result = DrawnBackdrop.withoutSurfacePaint(design, clipped, ValidationContext())

        assertEquals(StyleProperties(cornerRadius = surfaceStyle.cornerRadius), result.style)
    }

    @Test
    fun `records the surface as not compared`() {
        val context = ValidationContext()

        DrawnBackdrop.withoutSurfacePaint(design, button(), context)

        assertEquals(listOf("background"), context.run.notCompared.values().map { it.property })
    }
}
