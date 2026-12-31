package alanna.core.ir

import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * Tests the small shared readers and merges that the passes and the diff rules build on.
 */
class LayoutBuildingBlocksTest {

    /**
     * Checks that only an absent value is replaced, so an unreadable value is never hidden by a fallback.
     */
    @ParameterizedTest
    @MethodSource("fallbackCases")
    fun `orElse replaces only an absent value`(value: IrValue<Int>, expected: IrValue<Int>) {
        assertEquals(expected, value.orElse(IrValue.Known(2)))
    }

    /**
     * Checks which sizing rules carry a readable dp value.
     */
    @ParameterizedTest
    @MethodSource("fixedDpCases")
    fun `fixedDpOrNull reads literals and resolved tokens only`(rule: IrValue<SizingRule>, expected: Float?) {
        assertEquals(expected, rule.fixedDpOrNull())
    }

    /**
     * Checks that only a rule known to take all the space counts, so an unreadable fraction does not.
     */
    @ParameterizedTest
    @MethodSource("fullFillCases")
    fun `isFullFill needs a missing fraction or at least 1`(rule: SizingRule, expected: Boolean) {
        assertEquals(expected, rule.isFullFill)
    }

    /**
     * Checks that each edge comes from the outermost bounds, also when no single one holds the others.
     */
    @Test
    fun `enclosing takes the outermost edge on every side`() {
        val icon = DesignBounds(left = 10f, top = 30f, right = 34f, bottom = 54f)
        val text = DesignBounds(left = 50f, top = 20f, right = 120f, bottom = 40f)

        assertEquals(DesignBounds(left = 10f, top = 20f, right = 120f, bottom = 54f), DesignBounds.enclosing(listOf(icon, text)))
    }

    /**
     * Checks that bounds hold smaller bounds inside them, but neither equal bounds nor bounds that stick out.
     */
    @ParameterizedTest
    @CsvSource("10, 20, 90, 80, true", "0, 0, 100, 100, false", "50, 50, 120, 80, false")
    fun `contains only holds bounds that lie inside`(left: Float, top: Float, right: Float, bottom: Float, expected: Boolean) {
        val background = DesignBounds(left = 0f, top = 0f, right = 100f, bottom = 100f)

        assertEquals(expected, background.contains(DesignBounds(left, top, right, bottom)))
    }

    /**
     * Checks that a counter placement keeps its position when it is read as a primary placement.
     */
    @ParameterizedTest
    @EnumSource(CounterAlignment::class)
    fun `toPrimary keeps the position`(alignment: CounterAlignment) {
        assertEquals(alignment.name, alignment.toPrimary().name)
    }

    /**
     * Checks that a counter placement keeps its position when it is read as a text alignment.
     */
    @ParameterizedTest
    @EnumSource(CounterAlignment::class)
    fun `toTextAlign keeps the position`(alignment: CounterAlignment) {
        assertEquals(alignment.name, alignment.toTextAlign().name)
    }

    /**
     * Checks that every field of the first layer wins when both layers set it.
     */
    @ParameterizedTest
    @MethodSource("constraintFields")
    fun `constraints orElse keeps the first layer's field`(field: Field) {
        assertEquals(field.get(FIRST), field.get(FIRST.orElse(SECOND)))
    }

    /**
     * Checks that no field is forgotten when only the fallback layer sets it.
     */
    @ParameterizedTest
    @MethodSource("constraintFields")
    fun `constraints orElse takes a missing field from the fallback`(field: Field) {
        assertEquals(field.get(SECOND), field.get(SizingConstraints().orElse(SECOND)))
    }

    /**
     * Checks that the sample layers set every field, so a new field fails here until a sample value is added.
     */
    @ParameterizedTest
    @MethodSource("constraintFields")
    fun `sample constraints set every field`(field: Field) {
        assertNotEquals(field.get(SizingConstraints()), field.get(SECOND))
    }

    /**
     * Checks that a size without a known line does not borrow the line of the other layer's size.
     */
    @Test
    fun `constraints orElse takes the location from the layer that sets the size`() {
        val first = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG))
        assertNull(first.orElse(SECOND).widthLocation)
    }

    /**
     * Checks that missing padding is zero while unreadable padding stays unreadable.
     */
    @ParameterizedTest
    @MethodSource("paddingCases")
    fun `knownOrZero reads absent padding as zero`(padding: IrValue<PaddingValues>, expected: PaddingValues?) {
        assertEquals(expected, padding.knownOrZero())
    }

    /**
     * Checks that a token on the edge hides the literal subtotal, unlike `baseLiteralDp`.
     */
    @Test
    fun `plainDp is null when the edge has a token`() {
        val padding = PaddingValues(topDp = 4f)
            .withContribution(PaddingEdge.TOP, IrValue.Known(DimensionValue.TokenRef("small", IrValue.Known(8f))))
        assertNull(padding.plainDp(PaddingEdge.TOP))
    }

    /**
     * Checks that a token on another edge does not affect the edge that is read.
     */
    @Test
    fun `plainDp ignores terms on other edges`() {
        val padding = PaddingValues(topDp = 4f).withContribution(PaddingEdge.END, IrValue.Unknown())
        assertEquals(4f, padding.plainDp(PaddingEdge.TOP))
    }

    /**
     * Checks that only the requested edge changes.
     */
    @ParameterizedTest
    @EnumSource(PaddingEdge::class)
    fun `withEdge changes one edge`(edge: PaddingEdge) {
        val changed = PaddingValues.all(4f).withEdge(edge, 9f)
        assertEquals(PaddingEdge.entries.associateWith { if (it == edge) 9f else 4f },
            PaddingEdge.entries.associateWith(changed::baseLiteralDp))
    }

    /**
     * Checks that every style field counts as set, including a radius of 0 and clipping.
     */
    @ParameterizedTest
    @MethodSource("styleCases")
    fun `isUnset is true only without any style`(style: StyleProperties, expected: Boolean) {
        assertEquals(expected, style.isUnset)
    }

    /**
     * Checks which nodes count as a spacer.
     */
    @ParameterizedTest
    @MethodSource("spacerCases")
    fun `isSpacer is true only for spacer leaves`(node: LayoutNode, expected: Boolean) {
        assertEquals(expected, node.isSpacer)
    }

    /**
     * Checks that a weight counts only when it is known, finite and above zero.
     */
    @ParameterizedTest
    @MethodSource("weightCases")
    fun `hasPositiveWeight needs a known finite weight above zero`(weight: IrValue<LayoutWeight>, expected: Boolean) {
        val node = LeafNode(kind = LeafKind.IMAGE, constraints = SizingConstraints(weight = weight))
        assertEquals(expected, node.hasPositiveWeight)
    }

    /**
     * Checks that only the roles of lazy lists and grids make a container lazy.
     */
    @ParameterizedTest
    @EnumSource(ContainerRole::class)
    fun `isLazyContainer follows the role`(role: ContainerRole) {
        val lazyRoles = setOf(ContainerRole.LAZY_LIST, ContainerRole.LAZY_GRID)

        assertEquals(role in lazyRoles, container().copy(role = role).isLazyContainer)
    }

    /**
     * Checks that either property is enough to keep a container from being folded.
     */
    @ParameterizedTest
    @MethodSource("overlayCases")
    fun `isOverlayOrScrollable is true for either property`(container: ContainerNode, expected: Boolean) {
        assertEquals(expected, container.isOverlayOrScrollable)
    }

    companion object {
        private val KNOWN_WEIGHT = LayoutWeight(IrValue.Known(1f), IrValue.Known(true))

        private val FIRST = sampleConstraints(dp = 10f, line = 1)
        private val SECOND = sampleConstraints(dp = 20f, line = 2)

        /** Sets every field, with values that differ between two values of [dp]. */
        private fun sampleConstraints(dp: Float, line: Int): SizingConstraints {
            val dimension = IrValue.Known(DimensionValue.Literal(dp))
            return SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(dp)),
                vertical = IrValue.Known(SizingRule.FIXED(dp + 1f)),
                weight = IrValue.Known(LayoutWeight(IrValue.Known(dp), IrValue.Known(true))),
                aspectRatio = IrValue.Known(dp),
                offset = IrValue.Known(LayoutOffset(x = dimension)),
                hasSelfAlignment = true,
                selfAlignment = IrValue.Known(if (line == 1) CounterAlignment.END else CounterAlignment.CENTER),
                minimumInteractiveSizeDp = IrValue.Known(dp),
                minHeight = dimension,
                maxHeight = dimension,
                minWidth = dimension,
                maxWidth = dimension,
                widthLocation = SourceLocation("Screen.kt", line, 1),
                heightLocation = SourceLocation("Screen.kt", line, 2)
            )
        }

        /** Every stored field of [SizingConstraints], so a new field is tested without changes here. */
        @JvmStatic
        fun constraintFields(): List<Named<Field>> = SizingConstraints::class.java.declaredFields
            .filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
            .map { Named.of(it.name, it) }

        @JvmStatic
        fun fallbackCases(): List<Arguments> = listOf(
            arguments(IrValue.Known(1), IrValue.Known(1)),
            arguments(IrValue.Unknown("runtime"), IrValue.Unknown("runtime")),
            arguments(IrValue.Absent, IrValue.Known(2))
        )

        @JvmStatic
        fun fullFillCases(): List<Arguments> = listOf(
            arguments(SizingRule.FILL(), true),
            arguments(SizingRule.FILL(IrValue.Known(1f)), true),
            arguments(SizingRule.FILL(IrValue.Known(0.5f)), false),
            arguments(SizingRule.FILL(IrValue.Unknown()), false),
            arguments(SizingRule.HUG, false),
            arguments(SizingRule.FIXED(48f), false)
        )

        @JvmStatic
        fun fixedDpCases(): List<Arguments> = listOf(
            arguments(IrValue.Known(SizingRule.FIXED(48f)), 48f),
            arguments(fixedToken(IrValue.Known(8f)), 8f),
            arguments(fixedToken(IrValue.Unknown()), null),
            arguments(IrValue.Known(SizingRule.FIXED(IrValue.Unknown(), possibleDp = setOf(40f, 48f))), null),
            arguments(IrValue.Known(SizingRule.HUG), null),
            arguments(IrValue.Known(SizingRule.FILL()), null),
            arguments(IrValue.Unknown(), null),
            arguments(IrValue.Absent, null)
        )

        private fun fixedToken(resolvedDp: IrValue<Float>): IrValue<SizingRule> =
            IrValue.Known(SizingRule.FIXED(IrValue.Known(DimensionValue.TokenRef("medium", resolvedDp))))

        @JvmStatic
        fun paddingCases(): List<Arguments> = listOf(
            arguments(IrValue.Absent, PaddingValues()),
            arguments(IrValue.Known(PaddingValues.all(8f)), PaddingValues.all(8f)),
            arguments(IrValue.Unknown(), null)
        )

        @JvmStatic
        fun styleCases(): List<Arguments> = listOf(
            arguments(StyleProperties(), true),
            arguments(StyleProperties(background = IrValue.Unknown()), false),
            arguments(StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(0f))), false),
            arguments(StyleProperties(border = IrValue.Unknown()), false),
            arguments(StyleProperties(elevationDp = IrValue.Known(1f)), false),
            arguments(StyleProperties(clipsContent = true), false)
        )

        @JvmStatic
        fun spacerCases(): List<Arguments> = listOf(
            arguments(LeafNode(kind = LeafKind.SPACER), true),
            arguments(LeafNode(kind = LeafKind.DIVIDER), false),
            arguments(container(), false)
        )

        @JvmStatic
        fun weightCases(): List<Arguments> = listOf(
            arguments(IrValue.Known(KNOWN_WEIGHT), true),
            arguments(IrValue.Known(KNOWN_WEIGHT.copy(value = IrValue.Known(0f))), false),
            arguments(IrValue.Known(KNOWN_WEIGHT.copy(value = IrValue.Known(Float.POSITIVE_INFINITY))), false),
            arguments(IrValue.Known(KNOWN_WEIGHT.copy(value = IrValue.Unknown())), false),
            arguments(IrValue.Unknown(), false),
            arguments(IrValue.Absent, false)
        )

        private fun container(isOverlay: Boolean = false, isScrollable: Boolean = false): ContainerNode = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Absent,
            isOverlay = isOverlay,
            scroll = if (isScrollable) ScrollBehavior() else null
        )

        @JvmStatic
        fun overlayCases(): List<Arguments> = listOf(
            arguments(container(), false),
            arguments(container(isOverlay = true), true),
            arguments(container(isScrollable = true), true)
        )
    }
}
