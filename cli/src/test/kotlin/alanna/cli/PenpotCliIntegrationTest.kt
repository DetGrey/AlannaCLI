package alanna.cli

import com.github.ajalt.clikt.testing.test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end CLI integration tests verifying local Penpot JSON auto-detection,
 * `--dump-ir=design`, and full conformance validation against Jetpack Compose.
 */
class PenpotCliIntegrationTest {

    /**
     * Verifies that a conforming Compose screen paired with a local Penpot JSON file exits with 0
     * and emits provider "penpot" in JSON output.
     */
    @Test
    fun `alanna check validates conforming Compose screen against local Penpot JSON`(@TempDir tempDir: Path) {
        val screenFile = tempDir.resolve("LoginButtonScreen.kt")
        val penpotFile = tempDir.resolve("login_button.json")
        Files.writeString(
            screenFile,
            """
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.ui.unit.sp

            @Composable
            fun LoginButtonScreen() {
                Column(
                    modifier = Modifier.background(Color(0xFF7E1E80)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "Welcome", fontSize = 20.sp, color = Color(0xFFFFFFFF))
                    Text(text = "Sign in", fontSize = 14.sp, color = Color(0xFFE2DCE6))
                }
            }
            """.trimIndent()
        )
        Files.writeString(penpotFile, samplePenpotColumnJson(gapDp = 8))

        val result = CheckCommand(baseDir = tempDir, ansiEnabled = false)
            .test(listOf(screenFile.toString(), penpotFile.toString(), "--json"))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode, result.stderr + result.stdout)
        val report = Json.parseToJsonElement(result.stdout.trim()).jsonObject
        assertEquals("ok", report.getValue("status").jsonPrimitive.content)
        assertEquals("penpot", report.getValue("provider").jsonPrimitive.content)
        assertEquals(0, report.getValue("diagnostics").jsonArray.size)
    }

    /**
     * Verifies that a spacing discrepancy against a local Penpot JSON file fails with exit code 1
     * and reports designId, designName, and provider "penpot".
     */
    @Test
    fun `alanna check reports spacing mismatch against local Penpot JSON with designId`(@TempDir tempDir: Path) {
        val screenFile = tempDir.resolve("LoginButtonScreen.kt")
        val penpotFile = tempDir.resolve("login_button.json")
        Files.writeString(
            screenFile,
            """
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.ui.unit.sp

            @Composable
            fun LoginButtonScreen() {
                Column(
                    modifier = Modifier.background(Color(0xFF7E1E80)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    Text(text = "Welcome", fontSize = 20.sp, color = Color(0xFFFFFFFF))
                    Text(text = "Sign in", fontSize = 14.sp, color = Color(0xFFE2DCE6))
                }
            }
            """.trimIndent()
        )
        Files.writeString(penpotFile, samplePenpotColumnJson(gapDp = 8))

        val result = CheckCommand(baseDir = tempDir, ansiEnabled = false)
            .test(listOf(screenFile.toString(), penpotFile.toString(), "--json"))

        assertEquals(AlannaCommand.EXIT_CODE_VALIDATION_ERROR, result.statusCode, result.stderr + result.stdout)
        val report = Json.parseToJsonElement(result.stdout.trim()).jsonObject
        assertEquals("fail", report.getValue("status").jsonPrimitive.content)
        assertEquals("penpot", report.getValue("provider").jsonPrimitive.content)
        val spacingError = report.getValue("diagnostics").jsonArray
            .map { it.jsonObject }
            .firstOrNull { it.getValue("rule").jsonPrimitive.content == "SPACING_MISMATCH" }
        assertNotNull(spacingError, result.stdout)
        assertEquals("board-root", spacingError.getValue("designId").jsonPrimitive.content)
        assertEquals("LoginCard", spacingError.getValue("designName").jsonPrimitive.content)
    }

    /**
     * Verifies that `--dump-ir=design --json` extracts the Penpot IR under the "design" key.
     */
    @Test
    fun `alanna check dump-ir design extracts local Penpot JSON`(@TempDir tempDir: Path) {
        val penpotFile = tempDir.resolve("login_button.json")
        Files.writeString(penpotFile, samplePenpotColumnJson(gapDp = 8))

        val result = CheckCommand(baseDir = tempDir, ansiEnabled = false)
            .test(listOf("-f", penpotFile.toString(), "--dump-ir=design", "--json"))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode, result.stderr + result.stdout)
        val root = Json.parseToJsonElement(result.stdout.trim()).jsonObject
        assertNotNull(root["design"])
        assertTrue(result.stdout.contains("LoginCard"))
    }

    /**
     * Verifies that `alanna fetch` accepts a Penpot workspace URL and saves the downloaded board JSON.
     */
    @Test
    fun `alanna fetch downloads a Penpot board URL to disk`(@TempDir tempDir: Path) {
        val outputFile = tempDir.resolve("penpot/login.json")
        val command = FetchCommand(
            downloadPenpotBoard = { target, token ->
                assertEquals("file-1", target.fileId)
                assertEquals("page-1", target.pageId)
                assertEquals("board-1", target.boardId)
                assertEquals("my-token", token)
                """{"id":"page-1","objects":{"board-1":{"id":"board-1","type":"frame"}}}"""
            }
        )

        val result = command.test(
            listOf(
                "https://design.penpot.app/?screen=workspace&file-id=file-1&page-id=page-1&board-id=board-1",
                outputFile.toString(),
                "--token",
                "my-token"
            )
        )

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode, result.stderr + result.stdout)
        assertTrue(Files.isRegularFile(outputFile))
        assertTrue(result.stdout.contains("Saved Penpot board board-1"))
    }

    /**
     * Verifies that `alanna cache clear` recognizes a Penpot workspace URL and resolves PenpotBoard scope.
     */
    @Test
    fun `alanna cache clear resolves PenpotBoard scope from Penpot URL`(@TempDir tempDir: Path) {
        var capturedScope: ClearCacheCommand.CacheScope? = null
        val clearCommand = ClearCacheCommand { scope ->
            capturedScope = scope
            1 to tempDir
        }

        val result = clearCommand.test(
            listOf("https://design.penpot.app/?file-id=file-1&page-id=page-1&board-id=board-1")
        )

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode, result.stderr + result.stdout)
        val boardScope = assertIs<ClearCacheCommand.CacheScope.PenpotBoard>(capturedScope)
        assertEquals("file-1", boardScope.fileId)
        assertEquals("page-1", boardScope.pageId)
        assertEquals("board-1", boardScope.boardId)
        assertTrue(result.stdout.contains("Deleted 1 cached Penpot response"))
    }

    /**
     * Verifies that Penpot appliedTokens surface the token name alongside the resolved hex
     * in color mismatch diagnostics while still matching resolved values cleanly.
     */
    @Test
    fun `alanna check includes Penpot color token name in mismatch diagnostic`(@TempDir tempDir: Path) {
        val screenFile = tempDir.resolve("TokenScreen.kt")
        val penpotFile = tempDir.resolve("token_card.json")
        Files.writeString(
            screenFile,
            """
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.ui.unit.sp

            @Composable
            fun TokenScreen() {
                Column(
                    modifier = Modifier.background(Color(0xFF000000)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "Welcome", fontSize = 20.sp, color = Color(0xFFFFFFFF))
                    Text(text = "Sign in", fontSize = 14.sp, color = Color(0xFFE2DCE6))
                }
            }
            """.trimIndent()
        )
        val jsonWithTokens = samplePenpotColumnJson(gapDp = 8).replace(
            """"fills": [{ "fillColor": "#7e1e80", "fillOpacity": 1 }],""",
            """"fills": [{ "fillColor": "#7e1e80", "fillOpacity": 1 }], "appliedTokens": { "fill": "color.primary" },"""
        )
        Files.writeString(penpotFile, jsonWithTokens)

        val result = CheckCommand(baseDir = tempDir, ansiEnabled = false)
            .test(listOf(screenFile.toString(), penpotFile.toString(), "--json"))

        assertEquals(AlannaCommand.EXIT_CODE_VALIDATION_ERROR, result.statusCode, result.stderr + result.stdout)
        val report = Json.parseToJsonElement(result.stdout.trim()).jsonObject
        val bgError = report.getValue("diagnostics").jsonArray
            .map { it.jsonObject }
            .firstOrNull { it.getValue("rule").jsonPrimitive.content == "BACKGROUND_COLOR_MISMATCH" }
        assertNotNull(bgError, result.stdout)
        assertEquals("color.primary (#FF7E1E80)", bgError.getValue("expected").jsonPrimitive.content)
        assertEquals("#FF000000", bgError.getValue("actual").jsonPrimitive.content)
    }

    /**
     * Verifies that a Penpot CSS Grid reports GRID_SPAN_COUNT_MISMATCH against a Compose
     * LazyVerticalGrid with a different fixed column count.
     */
    @Test
    fun `alanna check reports GRID_SPAN_COUNT_MISMATCH for Penpot CSS Grid against LazyVerticalGrid`(
        @TempDir tempDir: Path
    ) {
        val screenFile = tempDir.resolve("GridScreen.kt")
        val penpotFile = tempDir.resolve("grid.json")
        Files.writeString(
            screenFile,
            """
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.lazy.grid.GridCells
            import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
            import androidx.compose.foundation.lazy.grid.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun GridScreen(days: List<String>) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(days) { day ->
                        Text(text = day)
                    }
                }
            }
            """.trimIndent()
        )
        Files.writeString(
            penpotFile,
            """
            {
              "id": "page-1",
              "objects": {
                "grid-root": {
                  "id": "grid-root",
                  "name": "DaysGrid",
                  "type": "frame",
                  "parentId": "00000000-0000-0000-0000-000000000000",
                  "selrect": { "x": 0, "y": 0, "width": 320, "height": 200 },
                  "layout": "grid",
                  "layoutGridDir": "row",
                  "layoutGridColumns": [
                    { "type": "flex", "value": 1 },
                    { "type": "flex", "value": 1 },
                    { "type": "flex", "value": 1 }
                  ],
                  "layoutGap": { "rowGap": 12, "columnGap": 8 },
                  "shapes": ["d1", "d2"]
                },
                "d1": {
                  "id": "d1",
                  "name": "Day1",
                  "type": "text",
                  "parentId": "grid-root",
                  "content": { "type": "root", "children": [{ "type": "paragraph-set", "children": [{ "type": "paragraph", "textAlign": "left", "children": [{ "text": "1", "fontSize": "14" }] }] }] }
                },
                "d2": {
                  "id": "d2",
                  "name": "Day2",
                  "type": "text",
                  "parentId": "grid-root",
                  "content": { "type": "root", "children": [{ "type": "paragraph-set", "children": [{ "type": "paragraph", "textAlign": "left", "children": [{ "text": "2", "fontSize": "14" }] }] }] }
                }
              }
            }
            """.trimIndent()
        )

        val result = CheckCommand(baseDir = tempDir, ansiEnabled = false)
            .test(listOf(screenFile.toString(), penpotFile.toString(), "--json"))

        assertEquals(AlannaCommand.EXIT_CODE_VALIDATION_ERROR, result.statusCode, result.stderr + result.stdout)
        val report = Json.parseToJsonElement(result.stdout.trim()).jsonObject
        val gridError = report.getValue("diagnostics").jsonArray
            .map { it.jsonObject }
            .firstOrNull { it.getValue("rule").jsonPrimitive.content == "GRID_SPAN_COUNT_MISMATCH" }
        assertNotNull(gridError, result.stdout)
        assertEquals("3", gridError.getValue("expected").jsonPrimitive.content)
        assertEquals("2", gridError.getValue("actual").jsonPrimitive.content)
    }

    private fun samplePenpotColumnJson(gapDp: Int): String = """
        {
          "id": "page-1",
          "name": "Auth",
          "objects": {
            "board-root": {
              "id": "board-root",
              "name": "LoginCard",
              "type": "frame",
              "parentId": "00000000-0000-0000-0000-000000000000",
              "selrect": { "x": 0, "y": 0, "width": 320, "height": 120 },
              "layout": "flex",
              "layoutFlexDir": "column",
              "layoutPadding": { "p1": 16, "p2": 16, "p3": 16, "p4": 16 },
              "layoutGap": { "rowGap": $gapDp, "columnGap": 0 },
              "layoutItemHSizing": "auto",
              "layoutItemVSizing": "auto",
              "fills": [{ "fillColor": "#7e1e80", "fillOpacity": 1 }],
              "strokes": [],
              "shapes": ["subtitle", "title"]
            },
            "title": {
              "id": "title",
              "name": "Welcome",
              "type": "text",
              "parentId": "board-root",
              "selrect": { "x": 16, "y": 16, "width": 120, "height": 24 },
              "layoutItemHSizing": "auto",
              "layoutItemVSizing": "auto",
              "content": {
                "type": "root",
                "children": [{
                  "type": "paragraph-set",
                  "children": [{
                    "type": "paragraph",
                    "textAlign": "left",
                    "children": [{
                      "text": "Welcome",
                      "fontSize": "20",
                      "fontWeight": "400",
                      "fills": [{ "fillColor": "#ffffff", "fillOpacity": 1 }]
                    }]
                  }]
                }]
              }
            },
            "subtitle": {
              "id": "subtitle",
              "name": "Sign in",
              "type": "text",
              "parentId": "board-root",
              "selrect": { "x": 16, "y": 48, "width": 120, "height": 18 },
              "layoutItemHSizing": "auto",
              "layoutItemVSizing": "auto",
              "content": {
                "type": "root",
                "children": [{
                  "type": "paragraph-set",
                  "children": [{
                    "type": "paragraph",
                    "textAlign": "left",
                    "children": [{
                      "text": "Sign in",
                      "fontSize": "14",
                      "fontWeight": "400",
                      "fills": [{ "fillColor": "#e2dce6", "fillOpacity": 1 }]
                    }]
                  }]
                }]
              }
            }
          }
        }
    """.trimIndent()
}
