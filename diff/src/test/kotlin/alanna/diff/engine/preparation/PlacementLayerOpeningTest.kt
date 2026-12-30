package alanna.diff.engine.preparation

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.diff.engine.preparation.PlacementLayerOpeningTest.Companion.LAYER
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests [openPlacementLayers] with a bar at the bottom of a screen.
 */
class PlacementLayerOpeningTest {

    /**
     * Both `Box(contentAlignment = Alignment.BottomCenter)` and `Column(verticalArrangement = Arrangement.Bottom)`
     * place the bar at the bottom.
     */
    @ParameterizedTest
    @EnumSource(LayoutDirection::class, names = ["STACK", "VERTICAL"])
    fun `replaces a layer that only places a bar with the bar`(direction: LayoutDirection) {
        val compose = screen(LIST, LAYER.copy(direction = IrValue.Known(direction)))

        val opened = openPlacementLayers(compose, DESIGN, LayoutMatchHints())

        assertEquals(listOf(LIST, BAR), opened.children)
    }

    /**
     * The space around the bar is kept as its margin.
     */
    @Test
    fun `keeps the padding of the layer as the margin of the bar`() {
        val padding = IrValue.Known(PaddingValues.all(8f))

        val opened = openPlacementLayers(screen(LAYER.copy(padding = padding)), DESIGN, LayoutMatchHints())

        assertEquals(listOf<LayoutNode>(BAR.copy(margin = padding)), opened.children)
    }

    /**
     * A loading state often decides whether the content of the screen is shown.
     */
    @Test
    fun `opens a layer inside a condition`() {
        val opened = openPlacementLayers(screen(condition(LIST, LAYER)), DESIGN, LayoutMatchHints())

        assertEquals(listOf<LayoutNode>(condition(LIST, BAR)), opened.children)
    }

    /**
     * A bar in a layer that may be hidden may be hidden itself.
     */
    @Test
    fun `marks the content of an optional layer as optional`() {
        val opened = openPlacementLayers(screen(LAYER.copy(isOptional = true)), DESIGN, LayoutMatchHints())

        assertEquals(listOf<LayoutNode>(BAR.copy(isOptional = true)), opened.children)
    }

    /**
     * A layer that paints, does not cover the screen or places its content elsewhere is kept.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("keptLayers")
    fun `keeps a layer that does more than place its content at the bottom`(case: String, layer: ContainerNode) {
        val compose = screen(LIST, layer)

        assertSame(compose, openPlacementLayers(compose, DESIGN, LayoutMatchHints()), case)
    }

    /**
     * Without a freely placed layer in the design there is no bar that the content can be paired with.
     */
    @Test
    fun `keeps a layer when the design places nothing freely`() {
        val compose = screen(LIST, LAYER)

        assertSame(compose, openPlacementLayers(compose, screen(LIST, BAR), LayoutMatchHints()))
    }

    /**
     * The hints know a navigation bar by identity, so a copy would no longer be read as a navigation bar.
     */
    @Test
    fun `does not copy a marked navigation bar`() {
        val hints = LayoutMatchHints(
            compose = ComposeMatchHintsBuilder().apply { markNavigationRegion(BAR, NavigationRegion.BOTTOM) }.build()
        )
        val layer = LAYER.copy(padding = IrValue.Known(PaddingValues.all(8f)))

        val opened = openPlacementLayers(screen(layer), DESIGN, hints)

        assertSame<LayoutNode>(BAR, opened.children.single())
    }

    companion object {
        private val FILL = IrValue.Known(SizingRule.FILL())
        private val LIST = container(LayoutDirection.VERTICAL, text("Groceries"))
        private val BAR = container(LayoutDirection.HORIZONTAL, text("Add item"), text("Add"))
        private val LAYER = container(LayoutDirection.STACK, BAR).copy(
            constraints = SizingConstraints(horizontal = FILL, vertical = FILL),
            alignment = placedAt(PrimaryAlignment.END)
        )
        private val DESIGN = screen(LIST, BAR.copy(isOverlay = true))

        /** Layers that differ from [LAYER] in one property that opening would lose. */
        @JvmStatic
        fun keptLayers(): List<Arguments> = listOf(
            arguments("painted", LAYER.copy(style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#3A233D")))))),
            arguments("hugging height", LAYER.copy(constraints = SizingConstraints(horizontal = FILL))),
            arguments("centred content", LAYER.copy(alignment = placedAt(PrimaryAlignment.CENTER))),
            arguments("row", LAYER.copy(direction = IrValue.Known(LayoutDirection.HORIZONTAL))),
            arguments("unread modifier", LAYER.copy(hasUnreadModifier = true))
        )

        private fun placedAt(primary: PrimaryAlignment) =
            Alignment(primary = IrValue.Known(primary), counter = IrValue.Known(CounterAlignment.CENTER))

        private fun condition(vararg nodes: LayoutNode) =
            ChoiceNode(listOf(ChoiceBranch(listOf(text("Loading"))), ChoiceBranch(nodes.toList())))

        private fun screen(vararg children: LayoutNode) = container(LayoutDirection.VERTICAL, *children)

        private fun container(direction: LayoutDirection, vararg children: LayoutNode) =
            ContainerNode(
                direction = IrValue.Known(direction),
                children = children.toList(),
                role = ContainerRole.LAYOUT
            )
    }
}
