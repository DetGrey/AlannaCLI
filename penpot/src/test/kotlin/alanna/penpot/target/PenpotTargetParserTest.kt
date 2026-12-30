package alanna.penpot.target

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [PenpotTargetParser] local paths, cloud URLs, self-hosted URLs, and link parsing.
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
     * Verifies that cloud and self-hosted Penpot workspace URLs parse into PenpotTarget.Remote.
     */
    @ParameterizedTest(name = "parses host {1}")
    @CsvSource(
        "https://design.penpot.app/?screen=workspace&team-id=t1&file-id=f1&page-id=p1&layout=layers&board-id=b1, https://design.penpot.app, f1, p1, b1",
        "https://penpot.company.internal:8443/?file-id=f2&page-id=p2&board-id=b2, https://penpot.company.internal:8443, f2, p2, b2"
    )
    fun `parseUrl extracts host fileId pageId and boardId from cloud and self-hosted links`(
        url: String,
        expectedHost: String,
        expectedFileId: String,
        expectedPageId: String,
        expectedBoardId: String
    ) {
        val remote = PenpotTargetParser.parseUrl(url)

        assertEquals(expectedHost, remote.host)
        assertEquals(expectedFileId, remote.fileId)
        assertEquals(expectedPageId, remote.pageId)
        assertEquals(expectedBoardId, remote.boardId)
    }

    /**
     * Verifies that parseLink accepts URLs without page-id or board-id for file-wide cache clearing.
     */
    @Test
    fun `parseLink accepts file-only URL without pageId or boardId`() {
        val link = PenpotTargetParser.parseLink("https://design.penpot.app/?file-id=file-123")

        assertEquals("https://design.penpot.app", link.host)
        assertEquals("file-123", link.fileId)
        assertNull(link.pageId)
        assertNull(link.boardId)
    }

    /**
     * Verifies that parseUrl accepts a boardIdOverride when the URL omits board-id.
     */
    @Test
    fun `parseUrl uses boardIdOverride when URL omits board-id`() {
        val remote = PenpotTargetParser.parseUrl(
            url = "https://design.penpot.app/?file-id=f1&page-id=p1",
            boardIdOverride = "b-override"
        )

        assertEquals("f1", remote.fileId)
        assertEquals("p1", remote.pageId)
        assertEquals("b-override", remote.boardId)
    }

    /**
     * Verifies that parseUrl fails when required file-id, page-id, or board-id query parameters are absent.
     */
    @ParameterizedTest(name = "rejects URL missing {1}")
    @CsvSource(
        "https://design.penpot.app/?page-id=p1&board-id=b1, file-id",
        "https://design.penpot.app/?file-id=f1&board-id=b1, page-id",
        "https://design.penpot.app/?file-id=f1&page-id=p1, board-id"
    )
    fun `parseUrl rejects URLs missing required query parameters`(url: String, expectedMissingParam: String) {
        val ex = assertFailsWith<IllegalArgumentException> {
            PenpotTargetParser.parseUrl(url)
        }
        assertTrue(ex.message.orEmpty().contains(expectedMissingParam))
    }
}
