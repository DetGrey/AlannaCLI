package alanna.penpot.target

import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotTargetParser].
 */
class PenpotTargetParserTest {

    /**
     * Verifies that a local JSON path resolves to PenpotTarget.LocalFile with optional boardId and pageId trimmed.
     */
    @Test
    fun `parse resolves local JSON path with optional boardId and pageId`() {
        val target = PenpotTargetParser.parse("penpot-export/login.json", boardId = " board-1 ", pageId = " page-1 ")

        val local = assertIs<PenpotTarget.LocalFile>(target)
        assertEquals(Path.of("penpot-export/login.json"), local.jsonPath)
        assertEquals("board-1", local.boardId)
        assertEquals("page-1", local.pageId)
    }

    /**
     * Verifies that a remote Penpot URL fails with a clear Phase 2 message.
     */
    @Test
    fun `parseUrl reports that remote Penpot URLs are not yet enabled`() {
        val ex = assertFailsWith<IllegalArgumentException> {
            PenpotTargetParser.parseUrl("https://design.penpot.app/?file-id=f1&page-id=p1&board-id=b1")
        }
        assertTrue(ex.message.orEmpty().contains("Phase 2"))
    }
}
