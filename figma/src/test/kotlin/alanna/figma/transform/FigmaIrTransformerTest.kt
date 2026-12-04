package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.transform.RoundingGranularity
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaCounterAxisAlign
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.loadFigmaScreenFixture
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaLayoutSizing
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaPrimaryAxisAlign
import alanna.figma.model.FigmaTextAlignHorizontal
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaTextStyle
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit and real-screen integration tests for [FigmaIrTransformer].
 */
class FigmaIrTransformerTest {

    /**
     * Flags a confirmed shadow layer and keeps a painted, misplaced, or differently shaped rectangle as content.
     */
    @ParameterizedTest
    @CsvSource("0.002, 20, 24, DROP_SHADOW, true", "0.8, 20, 24, DROP_SHADOW, false",
        "0.002, 21, 24, DROP_SHADOW, false", "0.002, 20, 8, DROP_SHADOW, false",
        "0.002, 20, 24, LAYER_BLUR, false")
    fun `records only coextensive shadow rectangles as decoration`(
        opacity: Float,
        top: Float,
        radius: Float,
        effect: String,
        expectsShadow: Boolean
    ) {
        val bounds = FigmaBoundingBox(y = 20f, width = 100f, height = 50f)
        val rectangle = FigmaVectorNode(
            id = "layer",
            type = "RECTANGLE",
            layoutPositioning = FigmaLayoutPositioning.ABSOLUTE,
            absoluteBoundingBox = bounds.copy(y = top),
            cornerRadius = radius,
            fills = listOf(FigmaPaint(type = FigmaPaintType.SOLID, opacity = opacity, color = FigmaColor(a = 1f))),
            effects = listOf(buildJsonObject {
                put("type", effect)
                put("visible", true)
            })
        )
        val card = FigmaFrameNode(id = "card", absoluteBoundingBox = bounds, cornerRadius = 24f, children = listOf(rectangle))

        assertEquals(expectsShadow, "layer" in FigmaIrTransformer.collectDesignSectionHints(card).getValue("card").shadowLayerIds)
    }

    /**
     * Checks that the transformer distinguishes empty fills from unreadable fills.
     */
    @ParameterizedTest
    @MethodSource("fillCases")
    fun `distinguishes empty fills from unreadable fills`(
        fills: List<FigmaPaint>?,
        expected: IrValue<BackgroundStyle>
    ) {
        val frame = FigmaFrameNode(id = "1:24", name = "Card", layoutMode = FigmaLayoutMode.VERTICAL, fills = fills)

        assertEquals(expected, FigmaIrTransformer.transform(frame).style.background)
    }

    companion object {
        /**
         * Provides absent and unreadable Figma fill cases.
         */
        @JvmStatic
        fun fillCases(): List<Arguments> = listOf(
            Arguments.of(null, IrValue.Unknown("Figma did not provide fills")),
            Arguments.of(emptyList<FigmaPaint>(), IrValue.Absent),
            Arguments.of(
                listOf(FigmaPaint(type = FigmaPaintType.SOLID, color = FigmaColor(r = 1f, a = 1f))),
                IrValue.Unknown("Figma fill is not a readable solid color")
            )
        )
    }

    /**
     * Checks that `transform` maps FRAME layout directions, padding, spacing, and alignment.
     */
    @Test
    fun `transform maps FRAME layout directions, padding, spacing, and alignment`() {
        val figmaRoot = FigmaFrameNode(
            id = "1:1",
            name = "ProfileCard",
            layoutMode = FigmaLayoutMode.VERTICAL,
            itemSpacing = 12f,
            paddingTop = 16f,
            paddingRight = 20f,
            paddingBottom = 16f,
            paddingLeft = 20f,
            primaryAxisAlignItems = FigmaPrimaryAxisAlign.MIN,
            counterAxisAlignItems = FigmaCounterAxisAlign.CENTER,
            layoutSizingHorizontal = FigmaLayoutSizing.FILL,
            layoutSizingVertical = FigmaLayoutSizing.HUG,
            children = listOf(
                FigmaFrameNode(
                    id = "1:2",
                    name = "NestedRow",
                    layoutMode = FigmaLayoutMode.HORIZONTAL,
                    itemSpacing = 8f
                )
            )
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(figmaRoot))

        assertEquals(IrValue.Known(LayoutDirection.VERTICAL), root.direction)
        assertEquals(Spacing.Uniform(12f), root.spacing.knownValue())
        assertEquals(PaddingValues(topDp = 16f, endDp = 20f, bottomDp = 16f, startDp = 20f), root.padding.knownValue())
        assertEquals(SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()), vertical = IrValue.Known(SizingRule.HUG)), root.constraints)
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.START), counter = IrValue.Known(CounterAlignment.CENTER)), root.alignment)

        val nestedRow = assertIs<ContainerNode>(root.children[0])
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), nestedRow.direction)
        assertEquals(Spacing.Uniform(8f), nestedRow.spacing.knownValue())
    }

    /**
     * Checks that a wrapping Auto Layout frame maps to a flow layout whose line spacing is
     * `counterAxisSpacing`, or 0dp when Figma omits it.
     */
    @ParameterizedTest(name = "WRAP with counterAxisSpacing {0} has line spacing {1}dp")
    @CsvSource(
        "8.0, 8.0",
        ", 0.0"
    )
    fun `maps a wrapping frame to flow line spacing`(counterAxisSpacing: Float?, expectedDp: Float) {
        val figmaRoot = FigmaFrameNode(
            id = "1:1",
            name = "Chips",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            layoutWrap = FigmaLayoutWrap.WRAP,
            itemSpacing = 8f,
            counterAxisSpacing = counterAxisSpacing,
            children = listOf(FigmaTextNode(id = "1:2", name = "Wi-Fi", characters = "Wi-Fi"))
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(figmaRoot))

        assertEquals(IrValue.Known(Spacing.Uniform(expectedDp)), root.flow?.lineSpacing)
    }

    /**
     * Checks that a frame without wrapping has no flow layout.
     */
    @Test
    fun `keeps a non-wrapping frame without flow layout`() {
        val figmaRoot = FigmaFrameNode(
            id = "1:1",
            name = "Row",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            layoutWrap = FigmaLayoutWrap.NO_WRAP,
            counterAxisSpacing = 8f,
            children = listOf(FigmaTextNode(id = "1:2", name = "Label", characters = "Label"))
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(figmaRoot))

        assertNull(root.flow)
    }

    /**
     * Checks that `transform` filters out invisible children.
     */
    @Test
    fun `transform filters out invisible children`() {
        val frame = FigmaFrameNode(
            id = "1:10",
            name = "VisibilityContainer",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(
                FigmaTextNode(id = "1:11", name = "VisibleItem", visible = true, characters = "Shown"),
                FigmaTextNode(id = "1:12", name = "HiddenItem", visible = false, characters = "Hidden")
            )
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(frame))

        assertEquals(1, root.children.size)
        assertEquals("Shown", assertIs<TextNode>(root.children[0]).text)
    }

    /**
     * Checks that `transform` prunes empty unstyled non-root frames while keeping styled empty frames.
     */
    @Test
    fun `transform prunes empty unstyled child frames while preserving styled empty frames`() {
        val emptyUnstyled = FigmaFrameNode(
            id = "1:232",
            name = "Subtotal Total",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            fills = emptyList(),
            strokes = emptyList(),
            children = emptyList()
        )
        val styledEmpty = FigmaFrameNode(
            id = "1:233",
            name = "ColorSwatch",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            fills = listOf(FigmaPaint(type = FigmaPaintType.SOLID, visible = true, color = FigmaColor(r = 1f, a = 1f))),
            strokes = emptyList(),
            children = emptyList()
        )
        val rootFrame = FigmaFrameNode(
            id = "1:200",
            name = "Screen",
            layoutMode = FigmaLayoutMode.VERTICAL,
            fills = emptyList(),
            strokes = emptyList(),
            children = listOf(emptyUnstyled, styledEmpty)
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(rootFrame))
        assertEquals(1, root.children.size)
        assertEquals("ColorSwatch", root.children.single().name)
    }

    /**
     * Checks that `transform` extracts solid background fill, border stroke, and uniform cornerRadius.
     */
    @Test
    fun `transform extracts solid background fill, border stroke, and uniform cornerRadius`() {
        val frame = FigmaFrameNode(
            id = "1:20",
            name = "StyledCard",
            layoutMode = FigmaLayoutMode.VERTICAL,
            cornerRadius = 12f,
            fills = listOf(
                FigmaPaint(
                    type = FigmaPaintType.SOLID,
                    visible = true,
                    opacity = 1f,
                    color = FigmaColor(r = 1f, g = 1f, b = 1f, a = 1f)
                )
            ),
            strokes = listOf(
                FigmaPaint(
                    type = FigmaPaintType.SOLID,
                    visible = true,
                    opacity = 1f,
                    color = FigmaColor(r = 0f, g = 0f, b = 0f, a = 1f)
                )
            ),
            strokeWeight = 1.5f
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(frame))

        assertEquals(CornerRadius.all(12f), root.style.cornerRadius.knownValue())
        assertEquals(IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF"))), root.style.background)
        assertEquals(BorderStroke(widthDp = 1.5f, color = ColorValue.Literal("#FF000000")), root.style.border.knownValue())
    }

    /**
     * Checks that `toPreliminaryIr` extracts per-corner CornerRadius from rectangleCornerRadii.
     */
    @Test
    fun `toPreliminaryIr extracts per-corner CornerRadius from rectangleCornerRadii`() {
        val bottomSheet = FigmaFrameNode(
            id = "1:25",
            name = "BottomSheet",
            layoutMode = FigmaLayoutMode.VERTICAL,
            cornerRadius = 0f,
            rectangleCornerRadii = listOf(16.4f, 15.6f, 0f, 2.2f)
        )

        val preliminary = assertIs<ContainerNode>(FigmaIrTransformer.toPreliminaryIr(bottomSheet))

        assertEquals(
            CornerRadius(topStartDp = IrValue.Known(16.4f), topEndDp = IrValue.Known(15.6f), bottomEndDp = IrValue.Known(0f), bottomStartDp = IrValue.Known(2.2f)),
            preliminary.style.cornerRadius.knownValue()
        )
    }

    /**
     * Checks that `transform` reports multiple visible fills as unknown.
     */
    @Test
    fun `transform reports multiple visible fills as unknown`() {
        val card = FigmaFrameNode(
            id = "1:28",
            name = "FilteredPaintsCard",
            layoutMode = FigmaLayoutMode.VERTICAL,
            fills = listOf(
                FigmaPaint(type = FigmaPaintType.SOLID, visible = false, color = FigmaColor(r = 1f, g = 0f, b = 0f, a = 1f)),
                FigmaPaint(type = FigmaPaintType.GRADIENT_LINEAR, visible = true, color = FigmaColor(r = 0f, g = 1f, b = 0f, a = 1f)),
                FigmaPaint(type = FigmaPaintType.SOLID, visible = true, opacity = 1f, color = FigmaColor(r = 0f, g = 0f, b = 1f, a = 1f))
            ),
            strokes = listOf(
                FigmaPaint(type = FigmaPaintType.SOLID, visible = false, color = FigmaColor(r = 0f, g = 0f, b = 0f, a = 1f))
            ),
            strokeWeight = 2f
        )

        val cardIr = assertIs<ContainerNode>(FigmaIrTransformer.transform(card))

        assertEquals(IrValue.Unknown("Multiple Figma fills"), cardIr.style.background)
    }

    /**
     * Checks that `transform` maps TEXT characters, typography, and opacity-adjusted color.
     */
    @Test
    fun `transform maps TEXT characters, typography, and opacity-adjusted color`() {
        val headingNode = FigmaTextNode(
            id = "1:31",
            name = "Heading",
            characters = "Alanna CLI",
            style = FigmaTextStyle(
                fontSize = 18f,
                fontWeight = 700f
            ),
            fills = listOf(
                FigmaPaint(
                    type = FigmaPaintType.SOLID,
                    opacity = 0.5f,
                    color = FigmaColor(r = 1f, g = 1f, b = 1f, a = 1f)
                )
            )
        )

        val heading = assertIs<TextNode>(FigmaIrTransformer.transform(headingNode))

        assertEquals("Alanna CLI", heading.text)
        assertEquals(IrValue.Known(18f), heading.fontSizeSp)
        assertEquals(IrValue.Known(700), heading.fontWeight)
        assertEquals(IrValue.Known(ColorValue.Literal("#80FFFFFF")), heading.color)
    }

    /**
     * Checks that missing Figma text style leaves the font size and weight unknown.
     */
    @Test
    fun `transform applies default TEXT typography when style is null`() {
        val defaultNode = FigmaTextNode(id = "1:36", name = "DefaultText", characters = "Default", style = null)

        val defaultText = assertIs<TextNode>(FigmaIrTransformer.transform(defaultNode))

        assertEquals(IrValue.Unknown("Figma font size is missing"), defaultText.fontSizeSp)
        assertEquals(IrValue.Unknown("Figma font weight is missing"), defaultText.fontWeight)
        assertTrue(defaultText.textAlign is IrValue.Unknown)
        assertEquals(IrValue.Unknown("Figma did not provide fills"), defaultText.color)
    }

    /**
     * Checks that only explicit, valid line heights cross into the common nominal scale.
     */
    @ParameterizedTest
    @CsvSource("PIXELS,24,24", "FONT_SIZE_%,19.5,19.5", "INTRINSIC_%,24,", "PIXELS,-1,", "PIXELS,,", ",24,")
    fun `maps explicit Figma line height`(unit: String?, input: Float?, expected: Float?) {
        val node = FigmaTextNode(style = FigmaTextStyle(lineHeightPx = input, lineHeightUnit = unit))

        val text = assertIs<TextNode>(FigmaIrTransformer.transform(node))

        assertEquals(expected?.let { IrValue.Known(it) } ?: IrValue.Absent, text.lineHeightSp)
    }

    /**
     * Checks that a potentially mixed family is not treated as a uniform family.
     */
    @ParameterizedTest
    @CsvSource("0, Lato, Lato", "1, Lato,", "0,,")
    fun `maps uniform Figma font family`(overrideIndex: Int, input: String?, expected: String?) {
        val node = FigmaTextNode(style = FigmaTextStyle(fontFamily = input), characterStyleOverrides = listOf(overrideIndex))

        val text = assertIs<TextNode>(FigmaIrTransformer.transform(node))

        assertEquals(expected?.let { IrValue.Known(it) } ?: IrValue.Absent, text.fontFamily)
    }

    /**
     * Checks that `transform` maps Figma textAlignHorizontal values to TextAlign.
     */
    @ParameterizedTest(name = "textAlignHorizontal={0} -> {1}")
    @CsvSource(
        "NULL, NULL",
        "LEFT, LEFT",
        "CENTER, CENTER",
        "RIGHT, RIGHT",
        "JUSTIFIED, JUSTIFY",
        nullValues = ["NULL"]
    )
    fun `transform maps Figma textAlignHorizontal values to TextAlign`(
        figmaAlign: FigmaTextAlignHorizontal?,
        expectedAlign: TextAlign?
    ) {
        val textNode = FigmaTextNode(
            id = "1:38",
            name = "AlignedText",
            characters = "Sample",
            style = FigmaTextStyle(textAlignHorizontal = figmaAlign)
        )

        val mapped = assertIs<TextNode>(FigmaIrTransformer.transform(textNode))
        val expected = expectedAlign?.let { IrValue.Known(it) } ?: IrValue.Unknown("Figma text alignment is missing or unsupported")
        assertEquals(expected, mapped.textAlign)
    }

    /**
     * Checks that `transform` maps FigmaVectorNode types to appropriate LeafKind.
     */
    @ParameterizedTest(name = "vector node type={0} -> expectedKind={1}")
    @CsvSource(
        "VECTOR, ICON",
        "LINE, DIVIDER",
        "ELLIPSE, GENERIC"
    )
    fun `transform maps FigmaVectorNode types to appropriate LeafKind`(
        nodeType: String,
        expectedKind: LeafKind
    ) {
        val vector = FigmaVectorNode(
            id = "1:41",
            name = "Shape",
            type = nodeType,
            absoluteBoundingBox = FigmaBoundingBox(width = 24f, height = 24f)
        )

        val leaf = assertIs<LeafNode>(FigmaIrTransformer.transform(vector))
        assertEquals(expectedKind, leaf.kind)
    }

    /**
     * Checks that `transform` maps Figma node with visible IMAGE fill to LeafNode with LeafKind IMAGE.
     */
    @Test
    fun `transform maps Figma node with visible IMAGE fill to LeafNode with LeafKind IMAGE`() {
        val imagePaint = FigmaPaint(type = FigmaPaintType.IMAGE, visible = true)
        val imageFrame = FigmaFrameNode(
            id = "1:50",
            name = "HeroImage",
            fills = listOf(imagePaint),
            children = emptyList(),
            absoluteBoundingBox = FigmaBoundingBox(width = 300f, height = 200f)
        )

        val node = FigmaIrTransformer.transform(imageFrame)
        val leaf = assertIs<LeafNode>(node)
        assertEquals(LeafKind.IMAGE, leaf.kind)

        val imageVector = FigmaVectorNode(
            id = "1:51",
            name = "VectorImage",
            type = "VECTOR",
            fills = listOf(imagePaint),
            absoluteBoundingBox = FigmaBoundingBox(width = 48f, height = 48f)
        )
        val vectorLeaf = assertIs<LeafNode>(FigmaIrTransformer.transform(imageVector))
        assertEquals(LeafKind.IMAGE, vectorLeaf.kind)
    }

    /**
     * Checks that a large Figma radius remains a numeric value.
     */
    @Test
    fun `transform preserves a large numeric corner radius`() {
        val pillFrame = FigmaFrameNode(
            id = "1:60",
            name = "PillButton",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            cornerRadius = 9999f,
            children = listOf(
                FigmaTextNode(id = "1:61", name = "Label", characters = "Click")
            )
        )

        val container = assertIs<ContainerNode>(FigmaIrTransformer.transform(pillFrame))
        assertEquals(CornerRadius.all(9999f), container.style.cornerRadius.knownValue())
    }

    /**
     * Checks that `transform` maps INSTANCE containers with nested AutoLayout properties.
     */
    @Test
    fun `transform maps INSTANCE containers with nested AutoLayout properties`() {
        val instance = FigmaInstanceNode(
            id = "2:1",
            name = "PillButton",
            componentId = "10:99",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            itemSpacing = 10f,
            paddingTop = 10f,
            paddingRight = 16f,
            paddingBottom = 10f,
            paddingLeft = 16f,
            cornerRadius = 8f,
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.HUG,
            absoluteBoundingBox = FigmaBoundingBox(width = 148f, height = 40f),
            children = listOf(
                FigmaVectorNode(
                    id = "2:2",
                    name = "BadgeDot",
                    type = "ELLIPSE",
                    layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
                    layoutSizingVertical = FigmaLayoutSizing.FIXED,
                    absoluteBoundingBox = FigmaBoundingBox(width = 8f, height = 8f)
                )
            )
        )

        val container = assertIs<ContainerNode>(FigmaIrTransformer.transform(instance))

        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), container.direction)
        assertEquals(Spacing.Uniform(10f), container.spacing.knownValue())
        assertEquals(PaddingValues(topDp = 10f, endDp = 16f, bottomDp = 10f, startDp = 16f), container.padding.knownValue())
        assertEquals(CornerRadius.all(8f), container.style.cornerRadius.knownValue())
        assertEquals(SizingRule.FIXED(148f), container.constraints.horizontal.knownValue())
        assertEquals(1, container.children.size)
    }

    /**
     * Checks that `toPreliminaryIr` preserves raw subpixel floats without rounding.
     */
    @Test
    fun `toPreliminaryIr preserves raw subpixel floats without rounding`() {
        val rawFrame = FigmaFrameNode(
            id = "2:10",
            name = "SubpixelContainer",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            itemSpacing = 9.6f,
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.HUG,
            absoluteBoundingBox = FigmaBoundingBox(width = 148.4f, height = 40.2f)
        )

        val preliminary = assertIs<ContainerNode>(FigmaIrTransformer.toPreliminaryIr(rawFrame))

        assertEquals(Spacing.Uniform(9.6f), preliminary.spacing.knownValue())
        assertEquals(SizingRule.FIXED(148.4f), preliminary.constraints.horizontal.knownValue())
    }

    /**
     * Checks that `transform` delegates subpixel rounding granularity to SubpixelRoundingPass.
     */
    @ParameterizedTest(name = "granularity={0} rounds spacing={1}, width={2}")
    @CsvSource(
        "ONE_DP, 10.0, 148.0",
        "HALF_DP, 9.5, 148.5"
    )
    fun `transform delegates subpixel rounding granularity to SubpixelRoundingPass`(
        granularity: RoundingGranularity,
        expectedSpacingDp: Float,
        expectedWidthDp: Float
    ) {
        val rawFrame = FigmaFrameNode(
            id = "2:11",
            name = "SubpixelContainer",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            itemSpacing = 9.6f,
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.HUG,
            absoluteBoundingBox = FigmaBoundingBox(width = 148.4f, height = 40.2f)
        )

        val normalized = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(rawFrame, granularity = granularity)
        )

        assertEquals(Spacing.Uniform(expectedSpacingDp), normalized.spacing.knownValue())
        assertEquals(SizingRule.FIXED(expectedWidthDp), normalized.constraints.horizontal.knownValue())
    }

    /**
     * Checks that `transform` rejects container subtrees whose only AutoLayout branch is invisible.
     */
    @Test
    fun `transform rejects container subtrees whose only AutoLayout branch is invisible`() {
        val rootWithHiddenAutoLayout = FigmaFrameNode(
            id = "4:1",
            name = "RootWithoutVisibleAutoLayout",
            layoutMode = FigmaLayoutMode.NONE,
            children = listOf(
                FigmaFrameNode(
                    id = "4:2",
                    name = "HiddenAutoLayoutFrame",
                    visible = false,
                    layoutMode = FigmaLayoutMode.VERTICAL
                )
            )
        )

        assertFailsWith<MissingAutoLayoutException> {
            FigmaIrTransformer.transform(rootWithHiddenAutoLayout, requireAutoLayout = true)
        }
    }

    /**
     * Checks that `transform` resets residual itemSpacing to zero on STACK containers.
     */
    @Test
    fun `transform skips residual spacing on STACK containers`() {
        val stackWithStaleSpacing = FigmaFrameNode(
            id = "4:10",
            name = "StaleSpacingBox",
            layoutMode = FigmaLayoutMode.NONE,
            itemSpacing = 14f
        )

        val stackIr = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(stackWithStaleSpacing, requireAutoLayout = false)
        )

        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), stackIr.direction)
        assertEquals(IrValue.Absent, stackIr.spacing)
    }

    /**
     * Checks that `transform` maps FigmaUnknownNode with visible children to container with unknown direction.
     */
    @Test
    fun `transform maps FigmaUnknownNode with visible children to container with unknown direction`() {
        val root = FigmaFrameNode(
            id = "4:20",
            name = "Root",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(
                FigmaUnknownNode(
                    id = "4:21",
                    name = "SectionWithVisibleChild",
                    type = "SECTION",
                    children = listOf(
                        FigmaTextNode(id = "4:22", name = "VisibleLabel", characters = "InsideSection")
                    )
                )
            )
        )

        val rootIr = assertIs<ContainerNode>(FigmaIrTransformer.transform(root))

        assertEquals(1, rootIr.children.size)
        val section = assertIs<ContainerNode>(rootIr.children[0])
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), section.direction)
        assertEquals(IrValue.Absent, section.spacing)
        assertEquals(IrValue.Absent, section.padding)
        assertEquals("4:21", section.id)
    }

    /**
     * Checks that `transform` drops empty or hidden FigmaUnknownNode children.
     */
    @Test
    fun `transform drops empty or hidden FigmaUnknownNode children`() {
        val root = FigmaFrameNode(
            id = "4:25",
            name = "Root",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(
                FigmaUnknownNode(
                    id = "4:23",
                    name = "EmptyOrHiddenSection",
                    type = "SECTION",
                    children = listOf(
                        FigmaTextNode(id = "4:24", name = "HiddenLabel", visible = false, characters = "Hidden")
                    )
                )
            )
        )

        val rootIr = assertIs<ContainerNode>(FigmaIrTransformer.transform(root))

        assertTrue(rootIr.children.isEmpty())
    }

    /**
     * Checks that `transform` throws InvalidRootNodeException for empty or unmappable root nodes.
     */
    @Test
    fun `transform throws InvalidRootNodeException for empty or unmappable root nodes`() {
        val emptySliceRoot = FigmaUnknownNode(id = "4:30", name = "EmptySliceRoot", type = "SLICE")

        val exception = assertFailsWith<InvalidRootNodeException> {
            FigmaIrTransformer.transform(emptySliceRoot, requireAutoLayout = false)
        }

        assertEquals("4:30", exception.nodeId)
        assertEquals("EmptySliceRoot", exception.nodeName)
        assertEquals("SLICE", exception.nodeType)
    }

    /**
     * Verifies that a positioned root preserves nested Auto Layout, text opacity, and unknown icon sizes.
     */
    @Test
    fun `transforms nested Auto Layout inside a positioned root`() {
        val rootFigma = loadFigmaScreenFixture("nested-layout.json", "701:1")

        val preliminary = FigmaIrTransformer.toPreliminaryIr(rootFigma, requireAutoLayout = true)
        val rounded = FigmaIrTransformer.transform(rootFigma, requireAutoLayout = true)

        val rootContainer = assertIs<ContainerNode>(rounded)
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), rootContainer.direction)

        // The action chip is a horizontal Auto Layout frame within the action bar.
        val actionChip = assertIs<ContainerNode>(findByNodeId(rounded, "701:4"))
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), actionChip.direction)
        assertEquals(Spacing.Uniform(12f), actionChip.spacing.knownValue())
        assertEquals(PaddingValues(topDp = 6f, endDp = 24f, bottomDp = 6f, startDp = 24f), actionChip.padding.knownValue())
        assertEquals(SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(SizingRule.HUG)), actionChip.constraints)
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)), actionChip.alignment)

        // A white fill with 0.6 opacity produces #99FFFFFF.
        val chipLabel = assertIs<TextNode>(findByNodeId(rounded, "701:5"))
        assertEquals("Details", chipLabel.text)
        assertEquals(IrValue.Known(ColorValue.Literal("#99FFFFFF")), chipLabel.color)

        // Subpixel bounds alone leave an icon under a positioned root without a known size.
        val rawMark = assertIs<LeafNode>(findByNodeId(preliminary, "701:2"))
        assertTrue(rawMark.constraints.horizontal is IrValue.Unknown)

        val roundedMark = assertIs<LeafNode>(findByNodeId(rounded, "701:2"))
        assertEquals(LeafKind.ICON, roundedMark.kind)
        assertTrue(roundedMark.constraints.horizontal is IrValue.Unknown)
        assertTrue(roundedMark.constraints.vertical is IrValue.Unknown)
    }

    /**
     * Verifies that a positioned group retains a fixed-size Auto Layout chip and its style.
     */
    @Test
    fun `transforms a fixed-size Auto Layout chip inside a positioned group`() {
        val screen = loadFigmaScreenFixture("styled-chip.json", "702:1")
        val screenIr = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(screen, requireAutoLayout = true)
        )

        // The group has no layout direction. Its chip uses horizontal Auto Layout with fixed dimensions.
        val statusGroup = assertIs<ContainerNode>(findByNodeId(screenIr, "702:2"))
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), statusGroup.direction)

        val statusChip = assertIs<ContainerNode>(findByNodeId(statusGroup, "702:3"))
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), statusChip.direction)
        assertEquals(Spacing.Uniform(8f), statusChip.spacing.knownValue())
        assertEquals(PaddingValues.all(8f), statusChip.padding.knownValue())
        assertEquals(
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(56f)), vertical = IrValue.Known(SizingRule.FIXED(36f))),
            statusChip.constraints
        )
        assertEquals(
            Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)),
            statusChip.alignment
        )
        assertEquals(CornerRadius.all(8f), statusChip.style.cornerRadius.knownValue())
        // The transformer leaves linear gradient fills and strokes unresolved.
        assertEquals(IrValue.Unknown("Figma fill is not a readable solid color"), statusChip.style.background)
        assertEquals(IrValue.Unknown("Figma stroke is not a readable solid color"), statusChip.style.border.knownValue()?.color)

        val chipText = assertIs<TextNode>(findByNodeId(statusChip, "702:4"))
        assertEquals("Open", chipText.text)
        assertEquals(IrValue.Known(14f), chipText.fontSizeSp)
        assertEquals(TextAlign.LEFT, chipText.textAlign.knownValue())
        assertEquals(IrValue.Known(ColorValue.Literal("#CCFFFFFF")), chipText.color)
    }

    /**
     * Verifies that the legend keeps its item layout and the marker keeps its per-corner radii.
     */
    @Test
    fun `transforms a status legend and preserves asymmetric marker corners`() {
        val selectionScreen = loadFigmaScreenFixture("selection-legend.json", "703:1")
        val selectionIr = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(selectionScreen, requireAutoLayout = true)
        )

        // The legend is a horizontal row with three status items.
        val legend = assertIs<ContainerNode>(findByNodeId(selectionIr, "703:6"))
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), legend.direction)
        assertEquals(Spacing.Uniform(18f), legend.spacing.knownValue())
        assertEquals(SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(SizingRule.HUG)), legend.constraints)
        assertEquals(3, legend.children.size)

        val readyItem = assertIs<ContainerNode>(legend.children[0])
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), readyItem.direction)
        assertEquals(Spacing.Uniform(8f), readyItem.spacing.knownValue())
        assertEquals(
            Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)),
            readyItem.alignment
        )

        val pausedItem = assertIs<ContainerNode>(findByNodeId(legend, "703:9"))
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), pausedItem.direction)
        assertEquals(Spacing.Uniform(8f), pausedItem.spacing.knownValue())

        val pausedLabel = assertIs<TextNode>(findByNodeId(pausedItem, "703:10"))
        assertEquals("Paused", pausedLabel.text)
        assertEquals(IrValue.Known(14f), pausedLabel.fontSizeSp)
        assertEquals(IrValue.Known(400), pausedLabel.fontWeight)

        // The marker uses Figma rectangleCornerRadii [4, 4, 2, 2].
        val statusMarker = assertIs<LeafNode>(findByNodeId(selectionIr, "703:5"))
        assertEquals(
            CornerRadius(topStartDp = IrValue.Known(4f), topEndDp = IrValue.Known(4f), bottomEndDp = IrValue.Known(2f), bottomStartDp = IrValue.Known(2f)),
            statusMarker.style.cornerRadius.knownValue()
        )
    }

    /**
     * Verifies that a positioned screen is rejected only when Auto Layout is required.
     */
    @Test
    fun `requires Auto Layout only when the option is enabled`() {
        val positionedScreen = loadFigmaScreenFixture("positioned-content.json", "704:1")

        val exception = assertFailsWith<MissingAutoLayoutException> {
            FigmaIrTransformer.transform(positionedScreen, requireAutoLayout = true)
        }
        assertEquals("704:1", exception.nodeId)
        assertEquals("Positioned Panel", exception.nodeName)

        val stackTree = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(positionedScreen, requireAutoLayout = false)
        )
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), stackTree.direction)
        assertTrue(stackTree.children.isNotEmpty())
    }

    /**
     * Checks that a Figma frame without Auto Layout preserves children and sets unknown direction with absent spacing and padding.
     */
    @Test
    fun `transform maps frame without Auto Layout to unknown direction and absent spacing`() {
        val frameWithoutAutoLayout = FigmaFrameNode(
            id = "5:10",
            name = "NonAutoLayoutGroup",
            layoutMode = null,
            children = listOf(
                FigmaTextNode(id = "5:11", name = "ChildLabel", characters = "Content")
            )
        )

        val result = FigmaIrTransformer.transform(frameWithoutAutoLayout, requireAutoLayout = false)

        val container = assertIs<ContainerNode>(result)
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), container.direction)
        assertEquals(IrValue.Absent, container.spacing)
        assertEquals(IrValue.Absent, container.padding)
        assertEquals(1, container.children.size)
        val child = assertIs<TextNode>(container.children.single())
        assertEquals("Content", child.text)
    }

    /**
     * Checks that a Figma GROUP maps to container with unknown direction and absent spacing and padding.
     */
    @Test
    fun `transform maps Figma GROUP to container with unknown direction and absent spacing`() {
        val root = FigmaFrameNode(
            id = "5:20",
            name = "AutoLayoutRoot",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(
                FigmaUnknownNode(
                    id = "5:21",
                    name = "SeatRowGroup",
                    type = "GROUP",
                    children = listOf(
                        FigmaTextNode(id = "5:22", name = "Seat1", characters = "A1"),
                        FigmaTextNode(id = "5:23", name = "Seat2", characters = "A2")
                    )
                )
            )
        )

        val result = FigmaIrTransformer.transform(root, requireAutoLayout = true)

        val rootContainer = assertIs<ContainerNode>(result)
        assertEquals(1, rootContainer.children.size)
        val groupContainer = assertIs<ContainerNode>(rootContainer.children.single())
        assertEquals("5:21", groupContainer.id)
        assertEquals(IrValue.Unknown("Figma container lacks Auto Layout direction"), groupContainer.direction)
        assertEquals(IrValue.Absent, groupContainer.spacing)
        assertEquals(IrValue.Absent, groupContainer.padding)
        assertEquals(2, groupContainer.children.size)
    }

    /**
     * Verifies that a Boolean operation becomes one icon without exposing its drawing paths.
     */
    @Test
    fun `transform collapses BOOLEAN_OPERATION with nested paths into single icon leaf node`() {
        val selectionScreen = loadFigmaScreenFixture("selection-legend.json", "703:1")
        val selectionIr = assertIs<ContainerNode>(
            FigmaIrTransformer.transform(selectionScreen, requireAutoLayout = true)
        )

        // The indicator icon is a Boolean operation in the fixture.
        val indicatorIcon = assertIs<LeafNode>(findByNodeId(selectionIr, "703:2"))
        assertEquals("Indicator Icon", indicatorIcon.name)
        assertEquals(LeafKind.ICON, indicatorIcon.kind)

        // Sizing constraints stay unknown when enclosed in non-AutoLayout parent without explicit sizing rule
        assertTrue(indicatorIcon.constraints.horizontal is IrValue.Unknown)
        assertTrue(indicatorIcon.constraints.vertical is IrValue.Unknown)

        // The nested union and outline must not become separate layout children.
        val allNodes = collectAllNodes(selectionIr)
        assertNull(allNodes.firstOrNull { it.id == "703:3" }, "Internal union must not be a layout child")
        assertNull(allNodes.firstOrNull { it.id == "703:4" }, "Internal outline must not be a layout child")
    }

    /**
     * Checks that a synthetic BOOLEAN_OPERATION with child paths maps directly to a single LeafNode and inherits child fill.
     */
    @Test
    fun `transform collapses synthetic BOOLEAN_OPERATION and inherits descendant fill style`() {
        val childPath = FigmaVectorNode(
            id = "bool:path1",
            name = "Path",
            fills = listOf(
                FigmaPaint(
                    type = FigmaPaintType.SOLID,
                    color = FigmaColor(r = 0.8f, g = 0.2f, b = 0.2f, a = 1.0f)
                )
            )
        )
        val booleanOp = FigmaFrameNode(
            id = "bool:1",
            name = "SearchIconUnion",
            type = "BOOLEAN_OPERATION",
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.FIXED,
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 24f, height = 24f),
            children = listOf(childPath)
        )
        val root = FigmaFrameNode(
            id = "root:1",
            name = "Toolbar",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            children = listOf(booleanOp)
        )

        val result = FigmaIrTransformer.transform(root, requireAutoLayout = true)

        val rootContainer = assertIs<ContainerNode>(result)
        assertEquals(1, rootContainer.children.size)
        val iconLeaf = assertIs<LeafNode>(rootContainer.children.single())
        assertEquals("bool:1", iconLeaf.id)
        assertEquals("SearchIconUnion", iconLeaf.name)
        assertEquals(LeafKind.ICON, iconLeaf.kind)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), iconLeaf.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), iconLeaf.constraints.vertical)

        // Inherited solid fill from child path maps to LeafNode.tint (aligned with Compose Icon.tint)
        assertEquals(IrValue.Known(ColorValue.Literal("#FFCC3333")), iconLeaf.tint)
        assertEquals(IrValue.Absent, iconLeaf.style.background)
    }

    /**
     * Checks that a Figma VECTOR icon maps its solid fill (with opacity) to `LeafNode.tint`
     * while leaving `style.background` Absent.
     */
    @Test
    fun `transform maps VECTOR icon solid fill to LeafNode tint`() {
        val vectorIcon = FigmaVectorNode(
            id = "vec:1",
            name = "DeleteIcon",
            type = "VECTOR",
            fills = listOf(
                FigmaPaint(
                    type = FigmaPaintType.SOLID,
                    opacity = 0.5f,
                    color = FigmaColor(r = 1f, g = 0f, b = 0f, a = 1f)
                )
            )
        )

        val leaf = assertIs<LeafNode>(FigmaIrTransformer.transform(vectorIcon, requireAutoLayout = false))

        assertEquals(LeafKind.ICON, leaf.kind)
        assertEquals(IrValue.Known(ColorValue.Literal("#80FF0000")), leaf.tint)
        assertEquals(IrValue.Absent, leaf.style.background)
    }

    /**
     * Checks that `layoutPositioning = ABSOLUTE` inside an Auto Layout parent sets `isOverlay = true`,
     * while `AUTO`, root frames, and non-AutoLayout parents keep `isOverlay = false`.
     */
    @Test
    fun `sets isOverlay true only for ABSOLUTE children inside Auto Layout containers`() {
        val figmaRoot = FigmaFrameNode(
            id = "screen:1",
            name = "Screen",
            layoutMode = FigmaLayoutMode.VERTICAL,
            layoutPositioning = FigmaLayoutPositioning.ABSOLUTE,
            children = listOf(
                FigmaFrameNode(id = "main:1", name = "Main", layoutMode = FigmaLayoutMode.VERTICAL, layoutPositioning = FigmaLayoutPositioning.AUTO),
                FigmaFrameNode(id = "header:1", name = "Header", layoutMode = FigmaLayoutMode.HORIZONTAL, layoutPositioning = FigmaLayoutPositioning.ABSOLUTE),
                FigmaTextNode(id = "badge:1", name = "Badge", characters = "New", layoutPositioning = FigmaLayoutPositioning.ABSOLUTE),
                FigmaFrameNode(
                    id = "nonAl:1",
                    name = "Freeform",
                    layoutMode = null,
                    children = listOf(
                        FigmaVectorNode(id = "vec:1", name = "Glow", layoutPositioning = FigmaLayoutPositioning.ABSOLUTE)
                    )
                )
            )
        )

        val root = assertIs<ContainerNode>(FigmaIrTransformer.transform(figmaRoot))

        assertEquals(false, root.isOverlay)
        assertEquals(false, root.children[0].isOverlay)
        assertEquals(true, root.children[1].isOverlay)
        assertEquals(true, root.children[2].isOverlay)
        val nonAl = assertIs<ContainerNode>(root.children[3])
        assertEquals(false, nonAl.children[0].isOverlay)
    }

    /**
     * Verifies bounds-checked `clipsContent` handling in [FigmaIrTransformer.collectDesignSectionHints]
     * so non-overflowing clipping frames count as undecorated while overflowing, styled, or
     * bounds-missing frames remain non-unwrappable.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "clipsContent=true with identical child bounds | true | 100 | 40 | false | true | true",
            "clipsContent=true with child within 1px tolerance | true | 100.8 | 40.5 | false | true | true",
            "clipsContent=true with child overflowing beyond 1px tolerance | true | 105 | 40 | false | true | false",
            "clipsContent=true with visible fill stroke | true | 100 | 40 | true | true | false",
            "clipsContent=true without child bounding box | true | 100 | 40 | false | false | false"
        ]
    )
    fun `collectDesignSectionHints marks non-overflowing unstyled clipsContent frames as undecorated`(
        scenario: String,
        clipsContent: Boolean,
        childWidth: Float,
        childHeight: Float,
        hasVisibleFill: Boolean,
        hasChildBounds: Boolean,
        expectedUndecorated: Boolean
    ) {
        val fills = if (hasVisibleFill) {
            listOf(FigmaPaint(type = FigmaPaintType.SOLID, visible = true, color = FigmaColor(1f, 0f, 0f, 1f)))
        } else {
            emptyList()
        }
        val frame = FigmaFrameNode(
            id = "clip:1",
            name = "Wrapper",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            clipsContent = clipsContent,
            fills = fills,
            strokes = emptyList(),
            absoluteBoundingBox = FigmaBoundingBox(x = 10f, y = 20f, width = 100f, height = 40f),
            children = listOf(
                FigmaTextNode(
                    id = "child:1",
                    name = "Title",
                    characters = "Heading",
                    absoluteBoundingBox = if (hasChildBounds) {
                        FigmaBoundingBox(x = 10f, y = 20f, width = childWidth, height = childHeight)
                    } else {
                        null
                    }
                )
            )
        )

        val hints = FigmaIrTransformer.collectDesignSectionHints(frame)
        assertEquals(expectedUndecorated, hints["clip:1"]?.isUndecoratedFrame == true, scenario)
    }

    /**
     * Verifies that [FigmaIrTransformer.collectDesignSectionHints] extracts valid `widthDp` and `heightDp`
     * from `absoluteBoundingBox` while ignoring missing, negative, or non-finite values.
     */
    @Test
    fun `collectDesignSectionHints records valid bounding-box width and height and rejects invalid values`() {
        val validFrame = FigmaFrameNode(
            id = "root:valid",
            name = "Planning",
            layoutMode = FigmaLayoutMode.VERTICAL,
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 390f, height = 844f)
        )
        val invalidFrame = FigmaFrameNode(
            id = "root:invalid",
            name = "Broken",
            layoutMode = FigmaLayoutMode.VERTICAL,
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = -10f, height = Float.NaN)
        )
        val root = FigmaFrameNode(
            id = "container:1",
            name = "Doc",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(validFrame, invalidFrame)
        )

        val hints = FigmaIrTransformer.collectDesignSectionHints(root)
        assertEquals(390f, hints["root:valid"]?.widthDp)
        assertEquals(844f, hints["root:valid"]?.heightDp)
        assertNull(hints["root:invalid"]?.widthDp)
        assertNull(hints["root:invalid"]?.heightDp)
    }

    /**
     * Verifies that [FigmaIrTransformer.collectDesignSectionHints] records coextensive `:shadow`
     * rectangles within 1px tolerance and full-bleed first-child `ELLIPSE` background shapes on
     * unfilled button frames, while keeping non-coextensive shapes.
     */
    @Test
    fun `collectDesignSectionHints records coextensive shadow and surface background shapes`() {
        val shadow = FigmaVectorNode(
            id = "btn:shadow",
            name = "Button:shadow",
            type = "RECTANGLE",
            layoutPositioning = FigmaLayoutPositioning.ABSOLUTE,
            absoluteBoundingBox = FigmaBoundingBox(x = 10f, y = 20.5f, width = 112f, height = 44f),
            fills = listOf(FigmaPaint(type = FigmaPaintType.SOLID, visible = true, color = FigmaColor(1f, 1f, 1f, 0.004f))),
            strokes = emptyList(),
            effects = listOf(buildJsonObject {
                put("type", JsonPrimitive("DROP_SHADOW"))
                put("visible", JsonPrimitive(true))
            })
        )
        val ellipseBg = FigmaVectorNode(
            id = "iconbtn:bg",
            name = "Ellipse 4",
            type = "ELLIPSE",
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 44f, height = 44f)
        )
        val nonCoextensive = FigmaVectorNode(
            id = "iconbtn:dot",
            name = "Dot",
            type = "ELLIPSE",
            absoluteBoundingBox = FigmaBoundingBox(x = 10f, y = 10f, width = 8f, height = 8f)
        )
        val shadowedBtn = FigmaFrameNode(
            id = "btn:1",
            name = "Finish",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            absoluteBoundingBox = FigmaBoundingBox(x = 10f, y = 20f, width = 112f, height = 44f),
            children = listOf(shadow, FigmaTextNode(id = "btn:txt", name = "Finish", characters = "Finish"))
        )
        val iconBtn = FigmaFrameNode(
            id = "iconbtn:1",
            name = "Menu",
            layoutMode = FigmaLayoutMode.HORIZONTAL,
            fills = emptyList(),
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 44f, height = 44f),
            children = listOf(ellipseBg, nonCoextensive)
        )
        val root = FigmaFrameNode(
            id = "root:bg",
            name = "Root",
            layoutMode = FigmaLayoutMode.VERTICAL,
            children = listOf(shadowedBtn, iconBtn)
        )

        val hints = FigmaIrTransformer.collectDesignSectionHints(root)
        assertEquals(setOf("btn:shadow"), hints["btn:1"]?.shadowLayerIds)
        assertEquals(setOf("iconbtn:bg"), hints["iconbtn:1"]?.shadowLayerIds)
    }

    private fun findByNodeId(root: LayoutNode, targetId: String): LayoutNode {
        val found = collectAllNodes(root).firstOrNull { it.id == targetId }
        assertNotNull(found, "Expected node '$targetId' in transformed IR tree")
        return found
    }

    private fun collectAllNodes(node: LayoutNode): List<LayoutNode> = buildList {
        add(node)
        if (node is ContainerNode) {
            node.children.forEach { child -> addAll(collectAllNodes(child)) }
        }
    }

    /**
     * Verifies that [FigmaIrTransformer.collectDesignSectionHints] treats a component instance like a frame:
     * an unstyled icon instance such as `Icon/arrow back` is undecorated, while a fill or a visible
     * effect keeps the instance decorated.
     */
    @ParameterizedTest(name = "{0} -> undecorated={3}")
    @CsvSource(
        "unstyled icon instance, false, false, true",
        "instance with visible fill, true, false, false",
        "instance with drop shadow, false, true, false"
    )
    fun `collectDesignSectionHints marks unstyled component instances as undecorated`(
        scenario: String,
        hasVisibleFill: Boolean,
        hasEffect: Boolean,
        expectedUndecorated: Boolean
    ) {
        val fills = if (hasVisibleFill) {
            listOf(FigmaPaint(type = FigmaPaintType.SOLID, visible = true, color = FigmaColor(1f, 0f, 0f, 1f)))
        } else {
            emptyList()
        }
        val effects = if (hasEffect) {
            listOf(buildJsonObject { put("type", "DROP_SHADOW"); put("visible", true) })
        } else {
            emptyList()
        }
        val instance = FigmaInstanceNode(
            id = "icon:1",
            name = "Icon/arrow back",
            componentId = "1:37",
            fills = fills,
            strokes = emptyList(),
            effects = effects,
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = 24f, height = 24f),
            children = listOf(
                FigmaVectorNode(
                    id = "icon:1;vector",
                    name = "Vector",
                    absoluteBoundingBox = FigmaBoundingBox(x = 4f, y = 4f, width = 16f, height = 16f)
                )
            )
        )

        val hints = FigmaIrTransformer.collectDesignSectionHints(instance)
        assertEquals(expectedUndecorated, hints["icon:1"]?.isUndecoratedFrame == true, scenario)
    }

    /**
     * Verifies that a Figma LINE uses its stroke weight as thickness on the zero-size axis, so a 1px
     * horizontal line maps to `FIXED(1dp)` height like a Compose `HorizontalDivider()`.
     */
    @ParameterizedTest(name = "LINE width={0}, height={1}, strokeWeight={2} -> horizontal={3}, vertical={4}")
    @CsvSource(
        "200, 0, 1, 200, 1",
        "200, 0, 2, 200, 2",
        "0, 48, 1, 1, 48",
        "200, 0, , 200, 0"
    )
    fun `transform uses LINE stroke weight as divider thickness`(
        width: Float,
        height: Float,
        strokeWeight: Float?,
        expectedHorizontalDp: Float,
        expectedVerticalDp: Float
    ) {
        val line = FigmaVectorNode(
            id = "line:1",
            name = "Divider",
            type = "LINE",
            strokeWeight = strokeWeight,
            layoutSizingHorizontal = FigmaLayoutSizing.FIXED,
            layoutSizingVertical = FigmaLayoutSizing.FIXED,
            absoluteBoundingBox = FigmaBoundingBox(x = 0f, y = 0f, width = width, height = height)
        )

        val leaf = assertIs<LeafNode>(FigmaIrTransformer.transform(line))
        assertEquals(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(expectedHorizontalDp)),
                vertical = IrValue.Known(SizingRule.FIXED(expectedVerticalDp))
            ),
            leaf.constraints.copy(weight = IrValue.Absent)
        )
    }
}
