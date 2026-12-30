package alanna.penpot.transform

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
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
     * Verifies that a vertical Penpot CSS Grid container maps column count and row/column gaps
     * into canonical GridLayout metadata while preserving flat children.
     */
    @Test
    fun `maps vertical Penpot CSS Grid into GridLayout with column spanCount and crossAxisSpacing`() {
        val json = """
            {
              "objects": {
                "grid": {
                  "id": "grid",
                  "name": "CalendarGrid",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "grid",
                  "layoutGridDir": "row",
                  "layoutGridColumns": [
                    { "type": "flex", "value": 1 },
                    { "type": "flex", "value": 1 },
                    { "type": "flex", "value": 1 }
                  ],
                  "layoutGap": { "rowGap": 12, "columnGap": 8 },
                  "shapes": ["cell-1", "cell-2"]
                },
                "cell-1": { "id": "cell-1", "name": "Day 1", "type": "rect", "parentId": "grid" },
                "cell-2": { "id": "cell-2", "name": "Day 2", "type": "rect", "parentId": "grid" }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(LayoutDirection.VERTICAL, ir.direction.knownValue())
        assertEquals(Spacing.Uniform(12f), ir.spacing.knownValue())
        val grid = assertNotNull(ir.grid)
        assertEquals(3, grid.spanCount.knownValue())
        assertEquals(Spacing.Uniform(8f), grid.crossAxisSpacing.knownValue())
        assertEquals(2, ir.children.size)
    }

    /**
     * Verifies that a horizontal Penpot CSS Grid container (layoutGridDir=column) maps row count
     * to spanCount, columnGap to main spacing, and rowGap to crossAxisSpacing.
     */
    @Test
    fun `maps horizontal Penpot CSS Grid into horizontal GridLayout with row spanCount`() {
        val json = """
            {
              "objects": {
                "grid": {
                  "id": "grid",
                  "name": "HorizontalGrid",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "grid",
                  "layoutGridDir": "column",
                  "layoutGridRows": [
                    { "type": "flex", "value": 1 },
                    { "type": "flex", "value": 1 }
                  ],
                  "layoutGap": { "rowGap": 6, "columnGap": 14 },
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(LayoutDirection.HORIZONTAL, ir.direction.knownValue())
        assertEquals(Spacing.Uniform(14f), ir.spacing.knownValue())
        val grid = assertNotNull(ir.grid)
        assertEquals(2, grid.spanCount.knownValue())
        assertEquals(Spacing.Uniform(6f), grid.crossAxisSpacing.knownValue())
    }

    /**
     * Verifies that a Penpot CSS Grid without declared tracks records an Unknown spanCount.
     */
    @Test
    fun `records Unknown spanCount when Penpot CSS Grid has no track definitions`() {
        val json = """
            {
              "objects": {
                "grid": {
                  "id": "grid",
                  "name": "EmptyTracksGrid",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "grid",
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val ir = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val grid = assertNotNull(ir.grid)
        assertIs<IrValue.Unknown>(grid.spanCount)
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

    /**
     * Verifies that Penpot appliedTokens for fill and strokeColor map to ColorValue.TokenRef
     * across container backgrounds, borders, text nodes, and icon leaf tints.
     */
    @Test
    fun `maps appliedTokens fill and strokeColor into ColorValue TokenRef`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "TokenCard",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "row",
                  "fills": [{ "fillColor": "#5c8d89", "fillOpacity": 1 }],
                  "strokes": [{ "strokeColor": "#1f2937", "strokeOpacity": 1, "strokeStyle": "solid", "strokeWidth": 1 }],
                  "appliedTokens": { "fill": "color.primary", "strokeColor": "color.outline" },
                  "shapes": ["icon", "label"]
                },
                "label": {
                  "id": "label",
                  "name": "Title",
                  "type": "text",
                  "parentId": "root",
                  "appliedTokens": { "fill": "color.onPrimary" },
                  "content": {
                    "type": "root",
                    "children": [{
                      "type": "paragraph-set",
                      "children": [{
                        "type": "paragraph",
                        "textAlign": "left",
                        "children": [{
                          "text": "Save",
                          "fontSize": "14",
                          "fills": [{ "fillColor": "#ffffff", "fillOpacity": 1 }]
                        }]
                      }]
                    }]
                  }
                },
                "icon": {
                  "id": "icon",
                  "name": "Check",
                  "type": "path",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 0, "width": 24, "height": 24 },
                  "fills": [{ "fillColor": "#ffffff", "fillOpacity": 1 }],
                  "appliedTokens": { "fill": "color.onPrimary" }
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val bg = assertIs<BackgroundStyle.Solid>(root.style.background.knownValue())
        assertEquals(ColorValue.TokenRef("color.primary", IrValue.Known("#FF5C8D89")), bg.color)
        val border = assertNotNull(root.style.border.knownValue())
        assertEquals(ColorValue.TokenRef("color.outline", IrValue.Known("#FF1F2937")), border.color.knownValue())
        val text = assertIs<TextNode>(root.children[0])
        assertEquals(ColorValue.TokenRef("color.onPrimary", IrValue.Known("#FFFFFFFF")), text.color.knownValue())
        val icon = assertIs<LeafNode>(root.children[1])
        assertEquals(ColorValue.TokenRef("color.onPrimary", IrValue.Known("#FFFFFFFF")), icon.tint.knownValue())
    }

    /**
     * Verifies that Penpot appliedTokens for rowGap, width, and height map to Spacing.Token
     * and DimensionValue.TokenRef carrying their resolved dp values.
     */
    @Test
    fun `maps appliedTokens rowGap width and height into DimensionValue TokenRef`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Box",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "selrect": { "x": 0, "y": 0, "width": 120, "height": 48 },
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "layoutGap": { "rowGap": 12, "columnGap": 0 },
                  "layoutItemHSizing": "fix",
                  "layoutItemVSizing": "fix",
                  "appliedTokens": {
                    "rowGap": "spacing.medium",
                    "width": "size.buttonWidth",
                    "height": "size.buttonHeight"
                  },
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(
            Spacing.Token(DimensionValue.TokenRef("spacing.medium", IrValue.Known(12f))),
            root.spacing.knownValue()
        )
        val hFixed = assertIs<SizingRule.FIXED>(root.constraints.horizontal.knownValue())
        assertEquals(DimensionValue.TokenRef("size.buttonWidth", IrValue.Known(120f)), hFixed.measure.knownValue())
        val vFixed = assertIs<SizingRule.FIXED>(root.constraints.vertical.knownValue())
        assertEquals(DimensionValue.TokenRef("size.buttonHeight", IrValue.Known(48f)), vFixed.measure.knownValue())
    }

    /**
     * Verifies that Flex child layoutItemMargin still folds when the container gap is a Spacing.Token.
     */
    @Test
    fun `folds child layoutItemMargin when container gap uses a Spacing Token`() {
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
                  "layoutGap": { "rowGap": 8, "columnGap": 0 },
                  "appliedTokens": { "rowGap": "spacing.small" },
                  "shapes": ["c2", "c1"]
                },
                "c1": {
                  "id": "c1",
                  "name": "First",
                  "type": "rect",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 0, "width": 50, "height": 20 },
                  "layoutItemMargin": { "m1": 0, "m2": 0, "m3": 4, "m4": 0 }
                },
                "c2": {
                  "id": "c2",
                  "name": "Second",
                  "type": "rect",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 32, "width": 50, "height": 20 }
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        assertEquals(Spacing.Uniform(12f), root.spacing.knownValue())
    }

    /**
     * Verifies that blank appliedTokens entries are ignored and fall back to Literal values.
     */
    @Test
    fun `falls back to Literal values when appliedTokens entries are blank`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Plain",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "selrect": { "x": 0, "y": 0, "width": 100, "height": 40 },
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "layoutGap": { "rowGap": 8, "columnGap": 0 },
                  "layoutItemHSizing": "fix",
                  "fills": [{ "fillColor": "#112233", "fillOpacity": 1 }],
                  "appliedTokens": { "fill": "   ", "rowGap": "", "width": " " },
                  "shapes": []
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val bg = assertIs<BackgroundStyle.Solid>(root.style.background.knownValue())
        assertEquals(ColorValue.Literal("#FF112233"), bg.color)
        assertEquals(Spacing.Uniform(8f), root.spacing.knownValue())
        val hFixed = assertIs<SizingRule.FIXED>(root.constraints.horizontal.knownValue())
        assertEquals(DimensionValue.Literal(100f), hFixed.measure.knownValue())
    }

    /**
     * Verifies that an unstyled non-layout frame containing a group of single-color paths
     * collapses into a LeafKind.ICON preserving the color token as tint and marks isVectorDrawing.
     */
    @Test
    fun `collapses unstyled vector icon frame into LeafKind ICON with token tint`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Row",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "row",
                  "shapes": ["icon-frame"]
                },
                "icon-frame": {
                  "id": "icon-frame",
                  "name": "Icon / Person",
                  "type": "frame",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 0, "width": 24, "height": 24 },
                  "fills": [],
                  "strokes": [],
                  "shapes": ["vec-group"]
                },
                "vec-group": {
                  "id": "vec-group",
                  "name": "vector",
                  "type": "group",
                  "parentId": "icon-frame",
                  "shapes": ["p1", "p2"]
                },
                "p1": {
                  "id": "p1",
                  "name": "Head",
                  "type": "path",
                  "parentId": "vec-group",
                  "fills": [{ "fillColor": "#5c8d89", "fillOpacity": 1 }],
                  "appliedTokens": { "fill": "color.primary" }
                },
                "p2": {
                  "id": "p2",
                  "name": "Body",
                  "type": "path",
                  "parentId": "vec-group",
                  "fills": [{ "fillColor": "#5c8d89", "fillOpacity": 1 }],
                  "appliedTokens": { "fill": "color.primary" }
                }
              }
            }
        """.trimIndent()

        val tree = PenpotJsonParser.extractDocument(json)
        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(tree))
        val icon = assertIs<LeafNode>(root.children.single())
        val hints = PenpotDesignHintsCollector.collectDesignSectionHints(tree)

        assertEquals(LeafKind.ICON, icon.kind)
        assertEquals("Icon / Person", icon.name)
        assertEquals(ColorValue.TokenRef("color.primary", IrValue.Known("#FF5C8D89")), icon.tint.knownValue())
        assertTrue(assertNotNull(hints["icon-frame"]).isVectorDrawing)
    }

    /**
     * Verifies that a multi-color vector icon frame collapses to ICON with Unknown tint,
     * while a decorated icon frame with its own background stays a ContainerNode.
     */
    @Test
    fun `keeps decorated icon frame as container and marks multi-color icon tint as Unknown`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Row",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "row",
                  "shapes": ["badge", "multi-icon"]
                },
                "multi-icon": {
                  "id": "multi-icon",
                  "name": "MultiIcon",
                  "type": "frame",
                  "parentId": "root",
                  "selrect": { "x": 0, "y": 0, "width": 24, "height": 24 },
                  "shapes": ["m1", "m2"]
                },
                "m1": { "id": "m1", "name": "A", "type": "path", "parentId": "multi-icon", "fills": [{ "fillColor": "#ff0000", "fillOpacity": 1 }] },
                "m2": { "id": "m2", "name": "B", "type": "path", "parentId": "multi-icon", "fills": [{ "fillColor": "#00ff00", "fillOpacity": 1 }] },
                "badge": {
                  "id": "badge",
                  "name": "IconBadge",
                  "type": "frame",
                  "parentId": "root",
                  "selrect": { "x": 30, "y": 0, "width": 48, "height": 48 },
                  "fills": [{ "fillColor": "#eeeeee", "fillOpacity": 1 }],
                  "shapes": ["b1"]
                },
                "b1": { "id": "b1", "name": "Glyph", "type": "path", "parentId": "badge", "fills": [{ "fillColor": "#111111", "fillOpacity": 1 }] }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val multiIcon = assertIs<LeafNode>(root.children[0])
        assertEquals(LeafKind.ICON, multiIcon.kind)
        assertIs<IrValue.Unknown>(multiIcon.tint)
        val badge = assertIs<ContainerNode>(root.children[1])
        assertEquals("IconBadge", badge.name)
    }

    /**
     * Verifies that Penpot text growType maps auto-width to HUG/HUG (with Absent textAlign),
     * auto-height to FIXED/HUG, and yields to explicit layoutItemHSizing overrides.
     */
    @Test
    fun `maps Penpot text growType to HUG sizing and omits textAlign for auto-width`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "Col",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "shapes": ["t-fill", "t-height", "t-width"]
                },
                "t-width": {
                  "id": "t-width",
                  "name": "AutoWidth",
                  "type": "text",
                  "parentId": "root",
                  "growType": "auto-width",
                  "selrect": { "x": 0, "y": 0, "width": 80, "height": 20 },
                  "content": { "type": "root", "children": [{ "type": "paragraph-set", "children": [{ "type": "paragraph", "textAlign": "center", "children": [{ "text": "Hi", "fontSize": "14" }] }] }] }
                },
                "t-height": {
                  "id": "t-height",
                  "name": "AutoHeight",
                  "type": "text",
                  "parentId": "root",
                  "growType": "auto-height",
                  "selrect": { "x": 0, "y": 24, "width": 120, "height": 24 },
                  "content": { "type": "root", "children": [{ "type": "paragraph-set", "children": [{ "type": "paragraph", "textAlign": "left", "children": [{ "text": "Name", "fontSize": "16" }] }] }] }
                },
                "t-fill": {
                  "id": "t-fill",
                  "name": "ExplicitFill",
                  "type": "text",
                  "parentId": "root",
                  "growType": "auto-width",
                  "layoutItemHSizing": "fill",
                  "selrect": { "x": 0, "y": 52, "width": 200, "height": 24 },
                  "content": { "type": "root", "children": [{ "type": "paragraph-set", "children": [{ "type": "paragraph", "textAlign": "right", "children": [{ "text": "Full", "fontSize": "16" }] }] }] }
                }
              }
            }
        """.trimIndent()

        val root = assertIs<ContainerNode>(PenpotIrTransformer.transform(PenpotJsonParser.extractDocument(json)))

        val autoWidth = assertIs<TextNode>(root.children[0])
        assertEquals(SizingRule.HUG, autoWidth.constraints.horizontal.knownValue())
        assertEquals(SizingRule.HUG, autoWidth.constraints.vertical.knownValue())
        assertEquals(IrValue.Absent, autoWidth.textAlign)

        val autoHeight = assertIs<TextNode>(root.children[1])
        assertIs<SizingRule.FIXED>(autoHeight.constraints.horizontal.knownValue())
        assertEquals(SizingRule.HUG, autoHeight.constraints.vertical.knownValue())
        assertEquals(TextAlign.START, autoHeight.textAlign.knownValue())

        val explicitFill = assertIs<TextNode>(root.children[2])
        assertEquals(SizingRule.FILL(), explicitFill.constraints.horizontal.knownValue())
        assertEquals(SizingRule.HUG, explicitFill.constraints.vertical.knownValue())
        assertEquals(TextAlign.END, explicitFill.textAlign.knownValue())
    }
}
