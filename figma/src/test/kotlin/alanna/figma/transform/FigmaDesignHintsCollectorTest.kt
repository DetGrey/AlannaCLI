package alanna.figma.transform

import alanna.core.ir.DesignBounds
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaVectorNode
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit tests for [FigmaDesignHintsCollector], covering section hints, design bounds and shadow layers.
 */
class FigmaDesignHintsCollectorTest {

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

        assertEquals(expectsShadow, "layer" in FigmaDesignHintsCollector.collectDesignSectionHints(card).getValue("card").shadowLayerIds)
    }

    /**
     * Checks that every visible layer records its bounding box, so a frame without Auto Layout can be
     * compared by position. A hidden layer records nothing.
     */
    @ParameterizedTest(name = "visible={0}")
    @ValueSource(booleans = [true, false])
    fun `records the bounds of a text layer in a frame without auto layout`(visible: Boolean) {
        val text = FigmaTextNode(
            id = "1:2",
            name = "Heading",
            characters = "Heading",
            visible = visible,
            absoluteBoundingBox = FigmaBoundingBox(x = 34f, y = 120f, width = 200f, height = 41f)
        )
        val frame = FigmaFrameNode(
            id = "1:1",
            absoluteBoundingBox = FigmaBoundingBox(x = 10f, y = 0f, width = 375f, height = 812f),
            children = listOf(text)
        )

        val bounds = FigmaDesignHintsCollector.collectDesignBounds(frame)["1:2"]

        assertEquals(if (visible) DesignBounds(left = 34f, top = 120f, right = 234f, bottom = 161f) else null, bounds)
    }

    /**
     * Verifies bounds-checked `clipsContent` handling in [FigmaDesignHintsCollector.collectDesignSectionHints]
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

        val hints = FigmaDesignHintsCollector.collectDesignSectionHints(frame)
        assertEquals(expectedUndecorated, hints["clip:1"]?.isUndecoratedFrame == true, scenario)
    }

    /**
     * A radius on a frame without paint is not visible, so the frame draws nothing. A fill makes it visible.
     */
    @ParameterizedTest(name = "painted={0}")
    @CsvSource("false, true", "true, false")
    fun `records that an unpainted frame with a corner radius draws nothing`(painted: Boolean, expected: Boolean) {
        val fill = FigmaPaint(type = FigmaPaintType.SOLID, visible = true, color = FigmaColor(1f, 0f, 0f, 1f))
        val stateLayer = FigmaFrameNode(
            id = "layer",
            cornerRadius = 16f,
            fills = if (painted) listOf(fill) else emptyList(),
            strokes = emptyList(),
            absoluteBoundingBox = FigmaBoundingBox(width = 100f, height = 40f)
        )

        val hints = FigmaDesignHintsCollector.collectDesignSectionHints(stateLayer).getValue("layer")

        assertEquals(expected, hints.drawsNothing)
    }

    /**
     * Verifies that [FigmaDesignHintsCollector.collectDesignSectionHints] extracts valid `widthDp` and `heightDp`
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

        val hints = FigmaDesignHintsCollector.collectDesignSectionHints(root)
        assertEquals(390f, hints["root:valid"]?.widthDp)
        assertEquals(844f, hints["root:valid"]?.heightDp)
        assertNull(hints["root:invalid"]?.widthDp)
        assertNull(hints["root:invalid"]?.heightDp)
    }

    /**
     * Verifies that [FigmaDesignHintsCollector.collectDesignSectionHints] records coextensive `:shadow`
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

        val hints = FigmaDesignHintsCollector.collectDesignSectionHints(root)
        assertEquals(setOf("btn:shadow"), hints["btn:1"]?.shadowLayerIds)
        assertEquals(setOf("iconbtn:bg"), hints["iconbtn:1"]?.shadowLayerIds)
    }

    /**
     * Verifies that [FigmaDesignHintsCollector.collectDesignSectionHints] treats a component instance like a frame:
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

        val hints = FigmaDesignHintsCollector.collectDesignSectionHints(instance)
        assertEquals(expectedUndecorated, hints["icon:1"]?.isUndecoratedFrame == true, scenario)
    }
}
