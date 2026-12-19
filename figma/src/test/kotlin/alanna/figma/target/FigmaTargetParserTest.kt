package alanna.figma.target

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Unit tests for [FigmaTargetParser], verifying URL parsing, nodeId normalization,
 * and target resolution.
 */
class FigmaTargetParserTest {

    /**
     * Verifies that various Figma URL formats extract the expected fileKey and normalize node-ids to colon notation.
     */
    @ParameterizedTest(name = "[{index}] URL: {0} -> fileKey={1}, nodeId={2}")
    @CsvSource(
        // Modern /design/ URL with hyphenated nodeId and extra query params
        "https://www.figma.com/design/j0bVfnsIkEZZR8Oy1gM0rw/CodaQuest?node-id=1-65&m=dev, j0bVfnsIkEZZR8Oy1gM0rw, 1:65",
        // Modern /design/ URL with URL-encoded colon (%3A)
        "https://www.figma.com/design/j0bVfnsIkEZZR8Oy1gM0rw/CodaQuest?node-id=1%3A65&m=dev, j0bVfnsIkEZZR8Oy1gM0rw, 1:65",
        // Classic /file/ URL without www
        "https://figma.com/file/f4bVfnsIkEZZR8Oy1gM0rw/Discover?node-id=108-433, f4bVfnsIkEZZR8Oy1gM0rw, 108:433",
        // Short URL without title segment
        "https://www.figma.com/design/xyz123abc?node-id=42-10, xyz123abc, 42:10",
        // Direct colon in node-id query parameter
        "https://www.figma.com/design/abc987/Title?node-id=3:14, abc987, 3:14",
        // Branched Figma URLs resolve to branchKey instead of main fileKey
        "https://www.figma.com/design/mainFileKey/branch/branchKey123/Order-App?node-id=1-65, branchKey123, 1:65",
        "https://figma.com/file/mainFileKey/branch/branchKey456?node-id=10-20, branchKey456, 10:20",
        // Normal file whose title happens to be "branch" keeps main fileKey
        "https://www.figma.com/design/mainFileKey/branch?node-id=1-65, mainFileKey, 1:65",
        // Trailing URL fragments are ignored
        "https://www.figma.com/design/abc987/Title?node-id=1-65#comment-42, abc987, 1:65",
        "https://www.figma.com/design/mainFileKey/branch/branchKey123/Title?node-id=1-65&m=dev#section, branchKey123, 1:65"
    )
    @DisplayName("parseUrl correctly extracts fileKey and normalizes nodeId")
    fun `parseUrl extracts fileKey and normalizes nodeId`(
        rawUrl: String,
        expectedFileKey: String,
        expectedNodeId: String
    ) {
        val target = FigmaTargetParser.parse(rawUrl)

        assertIs<FigmaTarget.Remote>(target)
        assertEquals(expectedFileKey, target.fileKey)
        assertEquals(expectedNodeId, target.nodeId)
    }

    /**
     * Verifies that invalid, unsupported, or incomplete Figma URLs throw [IllegalArgumentException].
     */
    @ParameterizedTest(name = "[{index}] Invalid URL: {0}")
    @ValueSource(
        strings = [
            "https://www.figma.com/proto/j0bVfnsIkEZZR8Oy1gM0rw/CodaQuest?node-id=1-65", // Unsupported proto path
            "https://google.com/design/abc?node-id=1-65",                                // Wrong domain
            "https://www.figma.com/design/abc123"                                        // Missing node-id query param
        ]
    )
    @DisplayName("parse throws IllegalArgumentException for invalid or incomplete Figma URLs")
    fun `parse throws for invalid or incomplete URLs`(invalidUrl: String) {
        assertFailsWith<IllegalArgumentException> {
            FigmaTargetParser.parse(invalidUrl)
        }
    }

    /**
     * Verifies that raw file keys supplied with explicit node ID parameters parse successfully into remote targets.
     */
    @Test
    @DisplayName("parse handles raw fileKey with explicit nodeId parameter")
    fun `parse handles raw fileKey with explicit nodeId`() {
        val target = FigmaTargetParser.parse("myFileKey123", nodeId = "1-65")

        assertIs<FigmaTarget.Remote>(target)
        assertEquals("myFileKey123", target.fileKey)
        assertEquals("1:65", target.nodeId)
    }

    /**
     * Verifies that providing a raw file key without an accompanying node ID throws [IllegalArgumentException].
     */
    @Test
    @DisplayName("parse throws when raw fileKey is provided without nodeId")
    fun `parse throws when raw fileKey lacks nodeId`() {
        val exception = assertFailsWith<IllegalArgumentException> {
            FigmaTargetParser.parse("myFileKey123", nodeId = null)
        }
        assertEquals(
            "Figma file key 'myFileKey123' requires a target node ID. Please provide --node-id <id>.",
            exception.message
        )
    }

    /**
     * Verifies that paths referencing local JSON files parse into local file targets preserving node ID references.
     */
    @Test
    @DisplayName("parse identifies local json files and preserves optional nodeId")
    fun `parse identifies local json files`(@TempDir tempDir: Path) {
        val dummyJson = tempDir.resolve("screen_1_65.json")
        Files.writeString(dummyJson, "{}")

        val target = FigmaTargetParser.parse(dummyJson.toString(), nodeId = "1-65")

        assertIs<FigmaTarget.LocalFile>(target)
        assertEquals(dummyJson, target.jsonPath)
        assertEquals("1:65", target.nodeId)
    }

    /**
     * Verifies that blank or whitespace-only target strings throw [IllegalArgumentException].
     */
    @Test
    @DisplayName("parse throws when rawTarget is blank")
    fun `parse throws when rawTarget is blank`() {
        assertFailsWith<IllegalArgumentException> {
            FigmaTargetParser.parse("   ")
        }
    }

    /**
     * Verifies that parseLink reads the file key with or without a node ID.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "https://www.figma.com/design/abc123/App, abc123, ",
        "https://www.figma.com/design/abc123/App?node-id=108-559, abc123, 108:559",
        "https://www.figma.com/design/abc123/branch/br456/App, br456, "
    )
    fun `parseLink reads the file key and an optional node ID`(url: String, fileKey: String, nodeId: String?) {
        assertEquals(FigmaTargetParser.FigmaLink(fileKey, nodeId), FigmaTargetParser.parseLink(url))
    }
}
