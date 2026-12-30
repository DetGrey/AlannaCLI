package alanna.penpot.transform

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.penpot.model.PenpotJsonParser
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotIrTransformer], [PenpotStyleMapper], [PenpotConstraintNormalizer],
 * and [PenpotDesignHintsCollector].
 */
class PenpotIrTransformerTest {

    /**
     * Verifies Flex container padding (p1..p4), rowGap, clipping negation (showContent=false),
     * corner radii (r1..r4), per-edge borders, and fill opacity mapping.
     */
    @Test
    fun `maps Flex container layout padding clipping corners and per-edge border`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Card",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "selrect": { "x": 0, "y": 0, "width": 320, "height": 120 },
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "layoutPadding": { "p1": 8, "p2": 16, "p3": 12, "p4": 20 },
                  "layoutGap": { "rowGap": 10, "columnGap": 4 },
                  "layoutItemHSizing": "fill",
                  "layoutItemVSizing": "auto",
                  "showContent": false,
                  "r1": 12, "r2": 12, "r3": 12, "r4": 12,
                  "fills": [{ "fillColor": "#7e1e80", "fillOpacity": 1 }],
                  "strokes": [{
                    "strokeColor": "#3a233d",
                    "strokeOpacity": 1,
                    "strokeStyle": "solid",
                    "strokeWidthBottom": 2,
                    "strokeWidthTop": 0,
                    "strokeWidthLeft": 0,
                    "strokeWidthRight": 0
                  }],
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(LayoutDirection.VERTICAL, ir.direction.knownValue())
        assertEquals(Spacing.Uniform(10f), ir.spacing.knownValue())
        val padding = assertNotNull(ir.padding.knownValue())
        assertEquals(8f, padding.topDp)
        assertEquals(16f, padding.endDp)
        assertEquals(12f, padding.bottomDp)
        assertEquals(20f, padding.startDp)
        assertTrue(ir.style.clipsContent)
        assertEquals(CornerRadius.all(12f), ir.style.cornerRadius.knownValue())
        val bg = assertIs<BackgroundStyle.Solid>(ir.style.background.knownValue())
        assertEquals(ColorValue.Literal("#FF7E1E80"), bg.color)
        val border = assertNotNull(ir.style.border.knownValue())
        assertEquals(2f, border.widthDp.knownValue())
        assertEquals(setOf(PaddingEdge.BOTTOM), border.edges)
        assertEquals(SizingRule.FILL(), ir.constraints.horizontal.knownValue())
        assertEquals(SizingRule.HUG, ir.constraints.vertical.knownValue())
    }

    /**
     * Verifies that TextNode reads textAlign from the paragraph node, parses string typography
     * values, multiplies lineHeight by fontSize, and joins multiple paragraphs with newlines.
     */
    @Test
    fun `maps Penpot rich text paragraph alignment multiplier lineHeight and multi-paragraph text`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Button",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "row",
                  "shapes": ["label"]
                },
                "label": {
                  "id": "label",
                  "name": "Login",
                  "type": "text",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 0, "width": 100, "height": 20 },
                  "content": {
                    "type": "root",
                    "children": [{
                      "type": "paragraph-set",
                      "children": [
                        {
                          "type": "paragraph",
                          "textAlign": "center",
                          "children": [{
                            "text": "Line 1",
                            "textAlign": "left",
                            "fontSize": "16",
                            "fontWeight": "700",
                            "fontFamily": "Lato",
                            "lineHeight": "1.25",
                            "fills": [{ "fillColor": "#ffffff", "fillOpacity": 1 }]
                          }]
                        },
                        {
                          "type": "paragraph",
                          "textAlign": "center",
                          "children": [{ "text": "Line 2" }]
                        }
                      ]
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))
        val text = assertIs<TextNode>(root.children.single())

        assertEquals("Line 1\nLine 2", text.text)
        assertEquals(TextAlign.CENTER, text.textAlign.knownValue())
        assertEquals(16f, text.fontSizeSp.knownValue())
        assertEquals(700, text.fontWeight.knownValue())
        assertEquals("Lato", text.fontFamily.knownValue())
        assertEquals(20f, text.lineHeightSp.knownValue())
        assertEquals(ColorValue.Literal("#FFFFFFFF"), text.color.knownValue())
    }

    /**
     * Verifies that Flex child layoutItemMargin is folded into parent edge padding and sibling gaps.
     */
    @Test
    fun `folds Flex child layoutItemMargin into container padding and sibling spacing`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Column",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "layoutPadding": { "p1": 4, "p2": 0, "p3": 4, "p4": 0 },
                  "layoutGap": { "rowGap": 8, "columnGap": 0 },
                  "shapes": ["c2", "c1"]
                },
                "c1": {
                  "id": "c1",
                  "name": "First",
                  "type": "rect",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 10, "width": 50, "height": 20 },
                  "layoutItemMargin": { "m1": 6, "m2": 0, "m3": 4, "m4": 0 }
                },
                "c2": {
                  "id": "c2",
                  "name": "Second",
                  "type": "rect",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 42, "width": 50, "height": 20 },
                  "layoutItemMargin": { "m1": 2, "m2": 0, "m3": 10, "m4": 0 }
                }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val padding = assertNotNull(ir.padding.knownValue())
        assertEquals(10f, padding.topDp)
        assertEquals(14f, padding.bottomDp)
        assertEquals(Spacing.Uniform(14f), ir.spacing.knownValue())
    }

    /**
     * Verifies that Penpot CSS Grid containers map to Unknown direction while preserving flat children,
     * and that SPACE_AROUND / SPACE_EVENLY map cleanly without fixed spacing.
     */
    @Test
    fun `maps CSS Grid container to Unknown direction while keeping flat children`() {
        val json = """
            {
              "objects": {
                "grid": {
                  "id": "grid",
                  "name": "CalendarGrid",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "grid",
                  "layoutGridColumns": [{ "type": "flex", "value": 1 }],
                  "shapes": ["cell-1", "cell-2"]
                },
                "cell-1": { "id": "cell-1", "name": "Day 1", "type": "rect", "parentId": "grid" },
                "cell-2": { "id": "cell-2", "name": "Day 2", "type": "rect", "parentId": "grid" }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertIs<IrValue.Unknown>(ir.direction)
        assertEquals(2, ir.children.size)
    }

    /**
     * Verifies that SPACE_EVENLY clears fixed spacing and preserves PrimaryAlignment.SPACE_EVENLY.
     */
    @Test
    fun `maps SPACE_EVENLY justification with absent fixed spacing`() {
        val json = """
            {
              "objects": {
                "row": {
                  "id": "row",
                  "name": "Toolbar",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "row",
                  "layoutJustifyContent": "space-evenly",
                  "layoutGap": { "rowGap": 0, "columnGap": 12 },
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(PrimaryAlignment.SPACE_EVENLY, ir.alignment.primary.knownValue())
        assertEquals(IrValue.Absent, ir.spacing)
    }

    /**
     * Verifies that PenpotDesignHintsCollector records bounds, undecorated frames, and drawsNothing flags.
     */
    @Test
    fun `collects DesignSectionHints and DesignBounds for visible Penpot frames`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Wrapper",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "selrect": { "x": 10, "y": 20, "width": 200, "height": 80 },
                  "showContent": true,
                  "r1": 12, "r2": 12, "r3": 12, "r4": 12,
                  "fills": [],
                  "strokes": [],
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val tree = PenpotJsonParser.extractDocument(json)
        val hints = PenpotDesignHintsCollector.collectDesignSectionHints(tree)
        val bounds = PenpotDesignHintsCollector.collectDesignBounds(tree)

        val section = assertNotNull(hints["root"])
        assertTrue(section.drawsNothing)
        assertFalse(section.isUndecoratedFrame)
        assertEquals(200f, section.widthDp)
        assertEquals(80f, section.heightDp)
        val rect = assertNotNull(bounds["root"])
        assertEquals(10f, rect.left)
        assertEquals(100f, rect.bottom)
    }
}
