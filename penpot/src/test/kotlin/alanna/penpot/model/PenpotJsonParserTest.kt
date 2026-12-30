package alanna.penpot.model

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
