package alanna.compose.parser.modifiers

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.lang.reflect.Modifier
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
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

    /** Every value that differs between two ways a chain can run must change the result, so none is forgotten. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("singleValues")
    fun `merges every value that only one variant sets`(property: String, values: ModifierValues) {
        val merged = ModifierValues.merge(listOf(ModifierValues(), values))

        // Lines only describe a value that is known, so they are left out when the variants differ.
        if (property.endsWith("Location") || property.endsWith("Locations")) assertEquals(ModifierValues(), merged)
        else assertNotEquals(ModifierValues(), merged)
    }

    /** The cases above must cover every property of [ModifierValues]. */
    @Test
    fun `has a merge case for every property`() {
        val properties = ModifierValues::class.java.declaredFields.filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }
            .map { it.name }

        assertEquals(properties.toSet(), singleValues().map { it.get().first() }.toSet())
    }

    /** A value that is the same in every variant does not depend on the condition. */
    @Test
    fun `keeps a value that is the same in every variant`() {
        val merged = ModifierValues.merge(
            listOf(ModifierValues(background = red), ModifierValues(background = red, cornerRadius = componentRadius))
        )

        assertEquals(red, merged.background)
    }

    /** Only the padding edges that differ are unknown. */
    @Test
    fun `merges padding edge by edge`() {
        val merged = ModifierValues.merge(
            listOf(PaddingValues.symmetric(16f, 0f), PaddingValues.symmetric(16f, 8f)).map { ModifierValues(padding = it) }
        ).padding

        assertEquals(
            listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM),
            PaddingEdge.entries.filter { merged.effectiveDp(it) is IrValue.Unknown }
        )
    }

    companion object {
        /** One [ModifierValues] for each property, with only that property set. */
        @JvmStatic
        fun singleValues(): List<Arguments> {
            val line = SourceLocation("Screen.kt", 1, 1)
            val size = IrValue.Known(SizingRule.HUG)
            val bound = IrValue.Known(DimensionValue.Literal(8f))
            val zero = IrValue.Known(DimensionValue.Literal(0f))
            return listOf(
                "padding" to ModifierValues(padding = PaddingValues.all(8f)),
                "horizontalSizing" to ModifierValues(horizontalSizing = size),
                "verticalSizing" to ModifierValues(verticalSizing = size),
                "background" to ModifierValues(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000")))),
                "cornerRadius" to ModifierValues(cornerRadius = IrValue.Known(CornerRadius.all(4f))),
                "border" to ModifierValues(border = IrValue.Known(BorderStroke(1f, ColorValue.Literal("#FFFF0000")))),
                "elevationDp" to ModifierValues(elevationDp = IrValue.Known(4f)),
                "weight" to ModifierValues(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))),
                "aspectRatio" to ModifierValues(aspectRatio = IrValue.Known(2f)),
                "offset" to ModifierValues(offset = IrValue.Known(LayoutOffset(x = bound, y = zero))),
                "hasSelfAlignment" to ModifierValues(hasSelfAlignment = true),
                "selfAlignment" to ModifierValues(selfAlignment = IrValue.Known(CounterAlignment.END)),
                "unreadableChain" to ModifierValues(unreadableChain = IrValue.Unknown("Not read")),
                "hasHorizontalScroll" to ModifierValues(hasHorizontalScroll = true),
                "minimumInteractiveSizeDp" to ModifierValues(minimumInteractiveSizeDp = IrValue.Known(48f)),
                "clipsContent" to ModifierValues(clipsContent = true),
                "minHeight" to ModifierValues(minHeight = bound),
                "maxHeight" to ModifierValues(maxHeight = bound),
                "margin" to ModifierValues(margin = PaddingValues.all(8f)),
                "minWidth" to ModifierValues(minWidth = bound),
                "maxWidth" to ModifierValues(maxWidth = bound),
                "widthLocation" to ModifierValues(widthLocation = line),
                "heightLocation" to ModifierValues(heightLocation = line),
                "paddingLocations" to ModifierValues(paddingLocations = mapOf(PaddingEdge.TOP to listOf(line))),
                "drawnBackdropImages" to ModifierValues(drawnBackdropImages = listOf(LeafNode(kind = LeafKind.IMAGE))),
                "mayDrawPicture" to ModifierValues(mayDrawPicture = true)
            ).map { (name, values) -> Arguments.of(name, values) }
        }
    }
}
