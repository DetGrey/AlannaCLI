package alanna.penpot.model

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotJsonParser] tree reconstruction, Flex visual child ordering,
 * full file exports, and invalid payload handling.
 */
class PenpotJsonParserTest {

    /**
     * Verifies that Flex column containers reverse Penpot's z-order shapes array into top-to-bottom visual order.
     */
    @Test
    fun `reverses shapes array into visual order for Flex column containers`() {
        val json = """
            {
              "id": "page-1",
              "name": "Card",
              "objects": {
                "board-1": {
                  "id": "board-1",
                  "name": "Hero Card",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "column",
                  "shapes": ["bottom-text", "top-text"]
                },
                "bottom-text": { "id": "bottom-text", "name": "Bottom", "type": "text", "parentId": "board-1" },
                "top-text": { "id": "top-text", "name": "Top", "type": "text", "parentId": "board-1" }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json)

        assertEquals("Hero Card", root.name)
        assertEquals(listOf("Top", "Bottom"), root.children.map { it.name })
    }

    /**
     * Verifies that Flex column-reverse and non-Flex containers preserve Penpot's shapes order without reversal.
     */
    @ParameterizedTest(name = "layout={0} preserves shapes order")
    @ValueSource(strings = ["column-reverse", "row-reverse"])
    fun `preserves shapes order for reverse Flex directions`(flexDir: String) {
        val json = """
            {
              "objects": {
                "board-1": {
                  "id": "board-1",
                  "name": "Reversed",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "layout": "flex",
                  "layoutFlexDir": "$flexDir",
                  "shapes": ["first", "second"]
                },
                "first": { "id": "first", "name": "First", "type": "rect", "parentId": "board-1" },
                "second": { "id": "second", "name": "Second", "type": "rect", "parentId": "board-1" }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json)

        assertEquals(listOf("First", "Second"), root.children.map { it.name })
    }

    /**
     * Verifies that full Penpot _file.json exports with data.pagesIndex can be parsed by pageId and boardId.
     */
    @Test
    fun `extracts target board from full file data pagesIndex payload`() {
        val json = """
            {
              "name": "LifeTogether",
              "data": {
                "pagesIndex": {
                  "page-a": {
                    "id": "page-a",
                    "name": "Auth",
                    "objects": {
                      "board-login": {
                        "id": "board-login",
                        "name": "Login",
                        "type": "frame",
                        "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                        "shapes": []
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json, pageId = "page-a", boardId = "board-login")

        assertEquals("board-login", root.id)
        assertEquals("Login", root.name)
    }

    /**
     * Verifies that cyclic shape references do not cause infinite recursion during tree building.
     */
    @Test
    fun `guards against cyclic shape references`() {
        val json = """
            {
              "objects": {
                "a": { "id": "a", "name": "A", "type": "frame", "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}", "shapes": ["b"] },
                "b": { "id": "b", "name": "B", "type": "frame", "parentId": "a", "shapes": ["a"] }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json)

        assertEquals(1, root.children.size)
        assertEquals(0, root.children.single().children.size)
    }

    /**
     * Verifies that path shapes carrying string `content` data deserialize cleanly alongside text shapes.
     */
    @Test
    fun `parses path shapes with string content without failing`() {
        val json = """
            {
              "objects": {
                "root": {
                  "id": "root",
                  "name": "IconFrame",
                  "type": "frame",
                  "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}",
                  "shapes": ["vec-1"]
                },
                "vec-1": {
                  "id": "vec-1",
                  "name": "Arrow",
                  "type": "path",
                  "parentId": "root",
                  "content": "M0,0 L10,10"
                }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json)

        assertEquals(1, root.children.size)
        assertEquals(PenpotShapeType.PATH, root.children.single().shape.shapeType)
    }

    /**
     * Verifies that a multi-board page fails fast when boardId is omitted and lists available boards.
     */
    @Test
    fun `throws IllegalArgumentException listing available boards when page has multiple boards and boardId is null`() {
        val json = """
            {
              "objects": {
                "board-1": { "id": "board-1", "name": "Login", "type": "frame", "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}", "shapes": [] },
                "board-2": { "id": "board-2", "name": "Profile", "type": "frame", "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}", "shapes": [] }
              }
            }
        """.trimIndent()

        val ex = assertFailsWith<IllegalArgumentException> {
            PenpotJsonParser.extractDocument(json)
        }

        val message = ex.message.orEmpty()
        assertTrue(message.contains("2 top-level boards"))
        assertTrue(message.contains("'Login' (board-1)"))
        assertTrue(message.contains("'Profile' (board-2)"))
    }

    /**
     * Verifies that specifying boardId selects the requested board from a multi-board page.
     */
    @Test
    fun `extracts requested board from multi-board page when boardId is provided`() {
        val json = """
            {
              "objects": {
                "board-1": { "id": "board-1", "name": "Login", "type": "frame", "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}", "shapes": [] },
                "board-2": { "id": "board-2", "name": "Profile", "type": "frame", "parentId": "${PenpotJsonParser.ROOT_FRAME_UUID}", "shapes": [] }
              }
            }
        """.trimIndent()

        val root = PenpotJsonParser.extractDocument(json, boardId = "board-2")

        assertEquals("board-2", root.id)
        assertEquals("Profile", root.name)
    }

    /**
     * Verifies that malformed or empty payloads fail with IllegalArgumentException.
     */
    @ParameterizedTest(name = "rejects invalid payload")
    @ValueSource(strings = ["not-json", "{}", """{"objects":{}}"""])
    fun `throws IllegalArgumentException on invalid or empty Penpot JSON`(payload: String) {
        assertFailsWith<IllegalArgumentException> {
            PenpotJsonParser.extractDocument(payload)
        }
    }
}
