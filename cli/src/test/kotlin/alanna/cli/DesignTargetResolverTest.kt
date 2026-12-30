package alanna.cli

import alanna.design.DesignProviderId
import alanna.figma.target.FigmaTarget
import alanna.penpot.target.PenpotTarget
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DesignTargetResolver] URL and local JSON auto-detection and provider overrides.
 */
class DesignTargetResolverTest {

    /**
     * Verifies that browser URLs for Figma, cloud Penpot, and self-hosted Penpot are auto-detected accurately.
     */
    @ParameterizedTest(name = "detects {1} from URL")
    @CsvSource(
        "https://www.figma.com/design/abc123/App?node-id=1-65, FIGMA",
        "https://figma.com/file/abc123/App?node-id=1:65, FIGMA",
        "https://design.penpot.app/?screen=workspace&file-id=f1&page-id=p1&board-id=b1, PENPOT",
        "https://penpot.company.internal/?file-id=f1&board-id=b1, PENPOT"
    )
    fun `detectProviderFromUrl classifies Figma and Penpot links`(url: String, expected: DesignProviderId) {
        assertEquals(expected, DesignTargetResolver.detectProviderFromUrl(url))
    }

    /**
     * Verifies that unrelated URLs return null from URL provider detection.
     */
    @Test
    fun `detectProviderFromUrl returns null for unrecognized URL`() {
        assertNull(DesignTargetResolver.detectProviderFromUrl("https://example.com/design/123"))
    }

    /**
     * Verifies that local JSON payloads are classified as Penpot or Figma from their root keys.
     */
    @ParameterizedTest(name = "detects {1} from JSON payload")
    @CsvSource(
        delimiter = '|',
        value = [
            """{"id":"p1","name":"Login","objects":{"root":{"type":"frame"}}} | PENPOT""",
            """{"features":["layout/grid"],"teamId":"t1","name":"App"} | PENPOT""",
            """{"nodes":{"1:2":{"document":{"id":"1:2"}}}} | FIGMA""",
            """{"document":{"id":"0:0","type":"DOCUMENT"}} | FIGMA"""
        ]
    )
    fun `detectProviderFromJson classifies Penpot and Figma payloads`(json: String, expected: DesignProviderId) {
        assertEquals(expected, DesignTargetResolver.detectProviderFromJson(json))
    }

    /**
     * Verifies that a local Figma JSON file resolves to FigmaTarget.LocalFile without an explicit provider flag.
     */
    @Test
    fun `parse resolves local Figma JSON file automatically`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("screen.json")
        Files.writeString(file, """{"nodes":{"1:2":{"document":{"id":"1:2","type":"FRAME"}}}}""")

        val target = DesignTargetResolver.parse(file.toString())

        val local = assertIs<FigmaTarget.LocalFile>(target)
        assertEquals(DesignProviderId.FIGMA, local.provider)
        assertEquals(file, local.localPath)
    }

    /**
     * Verifies that a local Penpot JSON file resolves to PenpotTarget.LocalFile automatically.
     */
    @Test
    fun `parse resolves local Penpot JSON file automatically`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("login.json")
        Files.writeString(file, """{"id":"page-1","name":"Login","objects":{}}""")

        val target = DesignTargetResolver.parse(file.toString())

        val local = assertIs<PenpotTarget.LocalFile>(target)
        assertEquals(DesignProviderId.PENPOT, local.provider)
        assertEquals(file, local.localPath)
    }

    /**
     * Verifies that a Penpot workspace URL resolves automatically to PenpotTarget.Remote.
     */
    @Test
    fun `parseUrl resolves Penpot workspace URL to PenpotTarget Remote`() {
        val target = DesignTargetResolver.parseUrl(
            "https://design.penpot.app/?screen=workspace&file-id=f1&page-id=p1&board-id=b1"
        )

        val remote = assertIs<PenpotTarget.Remote>(target)
        assertEquals("https://design.penpot.app", remote.host)
        assertEquals("f1", remote.fileId)
        assertEquals("p1", remote.pageId)
        assertEquals("b1", remote.boardId)
    }

    /**
     * Verifies that an explicit Penpot provider override routes URL parsing to PenpotTargetParser.
     */
    @Test
    fun `parse respects explicit Penpot provider override`() {
        val ex = assertFailsWith<IllegalArgumentException> {
            DesignTargetResolver.parseUrl(
                url = "https://www.figma.com/design/abc123/App?node-id=1-65",
                explicitProvider = DesignProviderId.PENPOT
            )
        }
        assertTrue(ex.message.orEmpty().contains("file-id"))
    }
}
