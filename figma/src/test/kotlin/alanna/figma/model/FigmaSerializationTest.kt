package alanna.figma.model

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FigmaSerializationTest {

    // =========================================================================
    // 1. Synthetic Unit Tests: Node Types, AutoLayout, Sizing & Styling
    // =========================================================================

    /**
     * Checks that the Figma parser can deserialize FigmaFrameNode with AutoLayout parameters and children.
     */
    @Test
    fun `should deserialize FigmaFrameNode with AutoLayout parameters and children`() {
        val json = """
            {
              "id": "10:1",
              "name": "HeaderFrame",
              "type": "FRAME",
              "visible": true,
              "layoutMode": "HORIZONTAL",
              "itemSpacing": 16.0,
              "paddingLeft": 20.0,
              "paddingRight": 20.0,
              "paddingTop": 12.0,
              "paddingBottom": 12.0,
              "primaryAxisAlignItems": "CENTER",
              "counterAxisAlignItems": "MIN",
              "layoutSizingHorizontal": "FILL",
              "layoutSizingVertical": "HUG",
              "layoutGrow": 1.0,
              "layoutAlign": "STRETCH",
              "cornerRadius": 8.0,
              "children": [
                {
                  "id": "10:2",
                  "name": "Title",
                  "type": "TEXT",
                  "characters": "Welcome Back"
                }
              ]
            }
        """.trimIndent()

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        val frame = assertIs<FigmaFrameNode>(node)
        assertEquals("10:1", frame.id)
        assertEquals("HeaderFrame", frame.name)
        assertEquals("FRAME", frame.type)
        assertTrue(frame.hasAutoLayout)
        assertEquals(FigmaLayoutMode.HORIZONTAL, frame.layoutMode)
        assertEquals(16f, frame.itemSpacing)
        assertEquals(20f, frame.paddingLeft)
        assertEquals(20f, frame.paddingRight)
        assertEquals(12f, frame.paddingTop)
        assertEquals(12f, frame.paddingBottom)
        assertEquals(FigmaPrimaryAxisAlign.CENTER, frame.primaryAxisAlignItems)
        assertEquals(FigmaCounterAxisAlign.MIN, frame.counterAxisAlignItems)
        assertEquals(FigmaLayoutSizing.FILL, frame.layoutSizingHorizontal)
        assertEquals(FigmaLayoutSizing.HUG, frame.layoutSizingVertical)
        assertEquals(1f, frame.layoutGrow)
        assertEquals(FigmaLayoutAlign.STRETCH, frame.layoutAlign)
        assertEquals(8f, frame.cornerRadius)

        assertEquals(1, frame.children.size)
        val child = assertIs<FigmaTextNode>(frame.children[0])
        assertEquals("Welcome Back", child.characters)
    }

    /**
     * Checks that the Figma parser can deserialize FigmaTextNode with typography styles and fills.
     */
    @Test
    fun `should deserialize FigmaTextNode with typography styles and fills`() {
        val json = """
            {
              "id": "20:5",
              "name": "PriceTag",
              "type": "TEXT",
              "characters": "$99.99",
              "layoutSizingHorizontal": "HUG",
              "layoutSizingVertical": "HUG",
              "fills": [
                {
                  "type": "SOLID",
                  "visible": true,
                  "opacity": 0.9,
                  "color": {
                    "r": 0.2,
                    "g": 0.4,
                    "b": 0.8,
                    "a": 1.0
                  }
                }
              ],
              "style": {
                "fontFamily": "Inter",
                "fontWeight": 700,
                "fontSize": 24.0,
                "textAlignHorizontal": "CENTER",
                "textAlignVertical": "TOP",
                "letterSpacing": 0.5,
                "lineHeightPx": 32.0
              }
            }
        """.trimIndent()

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        val text = assertIs<FigmaTextNode>(node)
        assertEquals("20:5", text.id)
        assertEquals("PriceTag", text.name)
        assertEquals("$99.99", text.characters)
        assertEquals(FigmaLayoutSizing.HUG, text.layoutSizingHorizontal)
        assertEquals(FigmaLayoutSizing.HUG, text.layoutSizingVertical)

        val style = checkNotNull(text.style) { "Expected text style to be present" }
        assertEquals("Inter", style.fontFamily)
        assertEquals(700f, style.fontWeight)
        assertEquals(24f, style.fontSize)
        assertEquals(FigmaTextAlignHorizontal.CENTER, style.textAlignHorizontal)
        assertEquals(FigmaTextAlignVertical.TOP, style.textAlignVertical)
        assertEquals(0.5f, style.letterSpacing)
        assertEquals(32f, style.lineHeightPx)

        assertEquals(1, text.fills.orEmpty().size)
        val fill = text.fills.orEmpty().single()
        assertEquals(FigmaPaintType.SOLID, fill.type)
        assertEquals(0.9f, fill.opacity)
        val color = checkNotNull(fill.color) { "Expected solid fill to have a color" }
        assertEquals(0.2f, color.r)
        assertEquals(0.4f, color.g)
        assertEquals(0.8f, color.b)
        assertEquals(1f, color.a)
        assertEquals("#FF3366CC", color.toArgbHex())
    }

    /**
     * Checks that the Figma parser can deserialize FigmaVectorNode with strokes and bounding box.
     */
    @Test
    fun `should deserialize FigmaVectorNode with strokes and bounding box`() {
        val json = """
            {
              "id": "30:12",
              "name": "DividerLine",
              "type": "RECTANGLE",
              "strokeWeight": 2.0,
              "cornerRadius": 4.0,
              "absoluteBoundingBox": {
                "x": 10.0,
                "y": 50.0,
                "width": 320.0,
                "height": 2.0
              },
              "fills": [
                {
                  "type": "SOLID",
                  "color": { "r": 0.9, "g": 0.9, "b": 0.9, "a": 1.0 }
                }
              ]
            }
        """.trimIndent()

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        val vector = assertIs<FigmaVectorNode>(node)
        assertEquals("30:12", vector.id)
        assertEquals("DividerLine", vector.name)
        assertEquals("RECTANGLE", vector.type)
        assertEquals(2f, vector.strokeWeight)
        assertEquals(4f, vector.cornerRadius)

        val bounds = checkNotNull(vector.absoluteBoundingBox) { "Expected absoluteBoundingBox on vector node" }
        assertEquals(10f, bounds.x)
        assertEquals(50f, bounds.y)
        assertEquals(320f, bounds.width)
        assertEquals(2f, bounds.height)

        assertEquals(1, vector.fills.orEmpty().size)
        assertEquals("#FFE6E6E6", vector.fills.orEmpty().single().color?.toArgbHex())
    }

    /**
     * Checks that the Figma parser can deserialize FigmaInstanceNode with componentId and overrides.
     */
    @Test
    fun `should deserialize FigmaInstanceNode with componentId and overrides`() {
        val json = """
            {
              "id": "40:8",
              "name": "PrimaryButtonInstance",
              "type": "INSTANCE",
              "componentId": "100:200",
              "layoutMode": "HORIZONTAL",
              "itemSpacing": 8.0,
              "overrides": [
                {
                  "id": "100:201",
                  "overriddenFields": ["fills", "characters"]
                }
              ]
            }
        """.trimIndent()

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        val instance = assertIs<FigmaInstanceNode>(node)
        assertEquals("40:8", instance.id)
        assertEquals("PrimaryButtonInstance", instance.name)
        assertEquals("INSTANCE", instance.type)
        assertEquals("100:200", instance.componentId)
        assertTrue(instance.hasAutoLayout)
        assertEquals(FigmaLayoutMode.HORIZONTAL, instance.layoutMode)
        assertEquals(8f, instance.itemSpacing)

        assertEquals(1, instance.overrides.size)
        assertEquals("100:201", instance.overrides[0].id)
        assertEquals(listOf("fills", "characters"), instance.overrides[0].overriddenFields)
    }

    /**
     * Checks that a `SLOT`, the frame a designer fills in a component instance, keeps its Auto Layout direction.
     */
    @Test
    fun `should read a SLOT as a frame with its layout direction`() {
        val json = """{ "id": "1:9", "name": "Tab group", "type": "SLOT", "layoutMode": "HORIZONTAL" }"""

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        assertEquals(FigmaLayoutMode.HORIZONTAL, assertIs<FigmaFrameNode>(node).layoutMode)
    }

    /**
     * Checks that an unrecognized Figma node type is read as `FigmaUnknownNode`.
     */
    @Test
    fun `should fallback gracefully to FigmaUnknownNode on unhandled node type`() {
        val json = """
            {
              "id": "99:1",
              "name": "ExperimentalSection",
              "type": "SECTION",
              "visible": true
            }
        """.trimIndent()

        val node = FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json)

        val unknown = assertIs<FigmaUnknownNode>(node)
        assertEquals("99:1", unknown.id)
        assertEquals("ExperimentalSection", unknown.name)
        assertEquals("SECTION", unknown.type)
        assertTrue(unknown.visible)
    }

    /**
     * Checks that the Figma parser can extract target document using extractDocument with colon and hyphenated node ID.
     */
    @Test
    fun `should extract target document using extractDocument with colon and hyphenated node ID`() {
        val json = """
            {
              "name": "MobileApp",
              "lastModified": "2026-11-10T12:00:00Z",
              "nodes": {
                "1:65": {
                  "document": {
                    "id": "1:65",
                    "name": "OnboardingScreen",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL"
                  }
                }
              }
            }
        """.trimIndent()

        // Test colon notation (1:65)
        val doc1 = FigmaJsonParser.extractDocument(json, "1:65")
        assertEquals("1:65", doc1.id)
        assertEquals("OnboardingScreen", doc1.name)

        // Test hyphenated notation (1-65) from URLs
        val doc2 = FigmaJsonParser.extractDocument(json, "1-65")
        assertEquals("1:65", doc2.id)
        assertEquals("OnboardingScreen", doc2.name)

        // Test missing ID throwing clear exception
        val ex = assertFailsWith<IllegalArgumentException> {
            FigmaJsonParser.extractDocument(json, "999:999")
        }
        val message = checkNotNull(ex.message) { "Expected exception message" }
        assertTrue(message.contains("999:999"))
        assertTrue(message.contains("1:65"))
    }

    // =========================================================================
    // 2. Integration Tests: Synthetic Screen Responses
    // =========================================================================

    /**
     * Verifies that a nested horizontal Auto Layout frame retains its padding, sizing, and alignment.
     */
    @Test
    fun `parses padding and alignment on a nested horizontal Auto Layout frame`() {
        val autoLayoutNodes = extractNestedAutoLayoutFrames()
        assertTrue(autoLayoutNodes.isNotEmpty(), "Expected at least one Auto Layout frame")

        val actionChip = checkNotNull(autoLayoutNodes.firstOrNull { it.id == "701:4" }) {
            "Expected the Auto Layout action chip"
        }
        assertEquals(FigmaLayoutMode.HORIZONTAL, actionChip.layoutMode)
        assertEquals(12f, actionChip.itemSpacing)
        assertEquals(24f, actionChip.paddingLeft)
        assertEquals(24f, actionChip.paddingRight)
        assertEquals(6f, actionChip.paddingTop)
        assertEquals(6f, actionChip.paddingBottom)
        assertEquals(FigmaLayoutSizing.HUG, actionChip.layoutSizingHorizontal)
        assertEquals(FigmaLayoutSizing.HUG, actionChip.layoutSizingVertical)
        assertEquals(FigmaPrimaryAxisAlign.CENTER, actionChip.primaryAxisAlignItems)
        assertEquals(FigmaCounterAxisAlign.CENTER, actionChip.counterAxisAlignItems)
    }

    /**
     * Verifies that the parent Auto Layout frame retains its own item spacing.
     */
    @Test
    fun `parses explicit item spacing on the parent Auto Layout frame`() {
        val autoLayoutNodes = extractNestedAutoLayoutFrames()
        val parentFrame = checkNotNull(autoLayoutNodes.firstOrNull { it.id == "701:3" }) {
            "Expected the parent action bar"
        }
        assertEquals(FigmaLayoutMode.HORIZONTAL, parentFrame.layoutMode)
        assertEquals(32f, parentFrame.itemSpacing)
    }

    /**
     * Collects Auto Layout frames from the nested layout fixture.
     */
    private fun extractNestedAutoLayoutFrames(): List<FigmaFrameNode> {
        val screen = assertIs<FigmaFrameNode>(loadFigmaScreenFixture("nested-layout.json", "701:1"))

        val autoLayoutNodes = mutableListOf<FigmaFrameNode>()
        fun collectAutoLayout(node: FigmaNode) {
            if (node is FigmaFrameNode && node.hasAutoLayout) {
                autoLayoutNodes.add(node)
            }
            if (node is FigmaFrameNode) {
                node.children.forEach { collectAutoLayout(it) }
            } else if (node is FigmaInstanceNode) {
                node.children.forEach { collectAutoLayout(it) }
            }
        }
        collectAutoLayout(screen)
        return autoLayoutNodes
    }

    /**
     * Verifies that padding is decoded on an Auto Layout frame inside a group.
     */
    @Test
    fun `parses explicit padding on an Auto Layout frame inside a group`() {
        val screen = assertIs<FigmaFrameNode>(loadFigmaScreenFixture("styled-chip.json", "702:1"))

        assertEquals("702:1", screen.id)
        assertEquals("Status Panel", screen.name)

        // Find Frame with AutoLayout and explicit padding
        val paddedFrames = mutableListOf<FigmaFrameNode>()
        fun collectPadded(node: FigmaNode) {
            if (node is FigmaFrameNode && ((node.paddingLeft ?: 0f) > 0f || (node.paddingTop ?: 0f) > 0f)) {
                paddedFrames.add(node)
            }
            if (node is FigmaFrameNode) {
                node.children.forEach { collectPadded(it) }
            } else if (node is FigmaInstanceNode) {
                node.children.forEach { collectPadded(it) }
            }
        }
        collectPadded(screen)

        assertTrue(paddedFrames.isNotEmpty(), "Expected frames with explicit padding in reservation screen")
        val firstPadded = paddedFrames.first()
        assertTrue((firstPadded.paddingLeft ?: 0f) > 0f || (firstPadded.paddingTop ?: 0f) > 0f)
    }

    /**
     * Verifies that a screen with positioned children can omit Auto Layout.
     */
    @Test
    fun `parses a screen with positioned children and no Auto Layout`() {
        val screen = assertIs<FigmaFrameNode>(loadFigmaScreenFixture("positioned-content.json", "704:1"))

        assertEquals("704:1", screen.id)
        assertEquals("Positioned Panel", screen.name)

        // Verify that coordinate-based design does NOT declare AutoLayout
        assertFalse(screen.hasAutoLayout)
        assertNull(screen.layoutMode)
        assertTrue(screen.children.isNotEmpty())
    }

    /**
     * Checks that unrecognized future Figma API enum strings decode to each enum's UNKNOWN constant
     * while omitted properties remain null.
     */
    @Test
    fun `unrecognized Figma enum strings decode to UNKNOWN while omitted properties stay null`() {
        val json = """
            {
              "id": "55:1",
              "name": "FutureGrid",
              "type": "FRAME",
              "layoutMode": "GRID",
              "layoutSizingHorizontal": "CUSTOM",
              "layoutPositioning": "STICKY",
              "primaryAxisAlignItems": "DISTRIBUTE",
              "counterAxisAlignItems": "STRETCH_TEXT",
              "layoutAlign": "CUSTOM_ALIGN",
              "layoutWrap": "BALANCE",
              "fills": [
                {
                  "type": "MESH_GRADIENT",
                  "visible": true
                }
              ],
              "children": [
                {
                  "id": "55:2",
                  "name": "Label",
                  "type": "TEXT",
                  "characters": "Future",
                  "style": {
                    "textAlignHorizontal": "AUTO",
                    "textAlignVertical": "BASELINE"
                  }
                }
              ]
            }
        """.trimIndent()

        val frame = assertIs<FigmaFrameNode>(FigmaJsonParser.json.decodeFromString(FigmaNodeSerializer, json))
        assertEquals(FigmaLayoutMode.UNKNOWN, frame.layoutMode)
        assertFalse(frame.hasAutoLayout)
        assertEquals(FigmaLayoutSizing.UNKNOWN, frame.layoutSizingHorizontal)
        assertNull(frame.layoutSizingVertical)
        assertEquals(FigmaLayoutPositioning.UNKNOWN, frame.layoutPositioning)
        assertEquals(FigmaPrimaryAxisAlign.UNKNOWN, frame.primaryAxisAlignItems)
        assertEquals(FigmaCounterAxisAlign.UNKNOWN, frame.counterAxisAlignItems)
        assertEquals(FigmaLayoutAlign.UNKNOWN, frame.layoutAlign)
        assertEquals(FigmaLayoutWrap.UNKNOWN, frame.layoutWrap)
        assertEquals(FigmaPaintType.UNKNOWN, frame.fills.orEmpty().single().type)

        val text = assertIs<FigmaTextNode>(frame.children.single())
        assertEquals(FigmaTextAlignHorizontal.UNKNOWN, text.style?.textAlignHorizontal)
        assertEquals(FigmaTextAlignVertical.UNKNOWN, text.style?.textAlignVertical)
    }

    /**
     * Checks that a `/nodes` response saved with a leading UTF-8 byte order mark (as Windows PowerShell 5.1
     * writes it) is parsed like the same JSON without it.
     */
    @Test
    fun `extractDocument ignores a leading UTF-8 byte order mark`() {
        val json = "\uFEFF" + """
            {
              "nodes": {
                "2:16": { "document": { "id": "2:16", "name": "Order details", "type": "FRAME" } }
              }
            }
        """.trimIndent()

        assertEquals("Order details", FigmaJsonParser.extractDocument(json).name)
    }

    /**
     * Checks that extractDocument rejects `/nodes` responses whose node entry is null,
     * both when a node ID is specified explicitly and when it is omitted.
     */
    @ParameterizedTest(name = "[{index}] nodeId={0}")
    @MethodSource("nullNodeExtractCases")
    fun `extractDocument throws IllegalArgumentException when node entry is null`(nodeId: String?) {
        val json = """
            {
              "name": "Project",
              "nodes": {
                "999:999": null
              }
            }
        """.trimIndent()

        val ex = assertFailsWith<IllegalArgumentException> {
            FigmaJsonParser.extractDocument(json, nodeId)
        }
        val message = checkNotNull(ex.message)
        assertTrue(message.contains("999:999"))
    }

    /**
     * Checks that resolveNodeDocumentOrNull returns null for both missing and explicitly null node entries.
     */
    @Test
    fun `resolveNodeDocumentOrNull returns null for missing and null node entries`() {
        val json = """
            {
              "nodes": {
                "1:65": { "document": { "id": "1:65", "name": "Screen", "type": "FRAME" } },
                "999:999": null
              }
            }
        """.trimIndent()

        val response = FigmaJsonParser.parseNodesResponse(json)
        assertNull(FigmaJsonParser.resolveNodeDocumentOrNull(response, "999:999"))
        assertNull(FigmaJsonParser.resolveNodeDocumentOrNull(response, "888:888"))
        assertEquals("Screen", FigmaJsonParser.resolveNodeDocumentOrNull(response, "1-65")?.name)
    }

    companion object {
        @JvmStatic
        fun nullNodeExtractCases(): List<String?> = listOf("999:999", null)
    }
}
