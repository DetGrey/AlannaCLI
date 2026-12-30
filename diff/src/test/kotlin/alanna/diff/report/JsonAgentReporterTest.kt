package alanna.diff.report

import alanna.core.ir.SourceLocation
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.Material3Info
import alanna.diff.shared.NotComparedValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [JsonAgentReporter], verifying compact token-efficient JSON schemas,
 * 3-state top-level status, conditional `message` omission, normalized relative source paths,
 * optional field omission, pretty printing, sink streaming, and determinism (FR-11, NFR-03, NFR-06).
 */
class JsonAgentReporterTest {

    private val baseDir = Path.of("project-root").toAbsolutePath()
    private val reporter = JsonAgentReporter(baseDir = baseDir)

    /**
     * Verifies that an empty diagnostic list yields compact single-line ok JSON with zero counts.
     */
    @Test
    fun `formats empty diagnostics list as compact ok JSON`() {
        val output = reporter.format(emptyList())

        assertEquals("""{"status":"ok","errors":0,"warnings":0,"notCompared":0,"diagnostics":[]}""", output)
        assertFalse(output.contains('\n'))
    }

    /**
     * Verifies that warnings without errors yield top-level status warning and accurate counts.
     */
    @Test
    fun `sets top-level status to warning when only warnings are present`() {
        val diagnostics = listOf(
            LayoutDiagnostic(
                ruleId = "HARDCODED_TEXT_DP_WARNING",
                severity = DiagnosticSeverity.WARNING,
                message = "Text uses hardcoded dp size.",
                expected = "16sp",
                actual = "16dp",
                sourceLocation = SourceLocation(baseDir.resolve("ui/Card.kt").toString(), 14, 9)
            )
        )

        val root = Json.parseToJsonElement(reporter.format(diagnostics)).jsonObject

        assertEquals(JsonAgentReporter.STATUS_WARNING, root.getValue("status").jsonPrimitive.content)
        assertEquals("0", root.getValue("errors").jsonPrimitive.content)
        assertEquals("1", root.getValue("warnings").jsonPrimitive.content)
        assertEquals(1, root.getValue("diagnostics").jsonArray.size)
    }

    /**
     * Verifies that mixed error and warning diagnostics yield status fail and preserve incoming order.
     */
    @Test
    fun `sets top-level status to fail and preserves diagnostic ordering`() {
        val diagnostics = listOf(
            LayoutDiagnostic(
                ruleId = "REDUNDANT_BOX_WARNING",
                severity = DiagnosticSeverity.WARNING,
                message = "Redundant single-child wrapper container was flattened.",
                sourceLocation = SourceLocation("ui/Screen.kt", 8, 5)
            ),
            LayoutDiagnostic(
                ruleId = "SPACING_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Expected 16dp spacing, found 24dp.",
                expected = "16dp",
                actual = "24dp",
                sourceLocation = SourceLocation("ui/Screen.kt", 12, 9),
                figmaNodeId = "1:46",
                figmaNodeName = "HeaderRow"
            )
        )

        val root = Json.parseToJsonElement(reporter.format(diagnostics)).jsonObject
        val items = root.getValue("diagnostics").jsonArray

        assertEquals(JsonAgentReporter.STATUS_FAIL, root.getValue("status").jsonPrimitive.content)
        assertEquals("1", root.getValue("errors").jsonPrimitive.content)
        assertEquals("1", root.getValue("warnings").jsonPrimitive.content)
        assertEquals("REDUNDANT_BOX_WARNING", items[0].jsonObject.getValue("rule").jsonPrimitive.content)
        assertEquals("SPACING_MISMATCH", items[1].jsonObject.getValue("rule").jsonPrimitive.content)
    }

    /**
     * Verifies that natural-language message is omitted whenever expected or actual is present, and kept only when both are null.
     */
    @ParameterizedTest(name = "expected={0}, actual={1} includesMessage={2}")
    @CsvSource(
        "16dp, 24dp, false",
        "text, , false",
        ", HeaderCard, false",
        ", , true"
    )
    fun `includes message only when both expected and actual are null`(
        expected: String?,
        actual: String?,
        expectMessageIncluded: Boolean
    ) {
        val diagnostic = LayoutDiagnostic(
            ruleId = "TEST_RULE",
            severity = DiagnosticSeverity.WARNING,
            message = "Descriptive fallback message.",
            expected = expected,
            actual = actual
        )

        val entry = Json.parseToJsonElement(reporter.format(listOf(diagnostic)))
            .jsonObject.getValue("diagnostics")
            .jsonArray.single()
            .jsonObject

        if (expectMessageIncluded) {
            assertEquals("Descriptive fallback message.", entry.getValue("message").jsonPrimitive.content)
        } else {
            assertFalse("message" in entry)
        }
    }

    /**
     * Verifies that absent optional fields and blank Figma metadata are completely omitted from JSON entries.
     */
    @Test
    fun `omits null sourceLocation expected actual and blank Figma fields from JSON entries`() {
        val diagnostic = LayoutDiagnostic(
            ruleId = "EXTRA_NODE_WARNING",
            severity = DiagnosticSeverity.WARNING,
            message = "Compose child has no matching Figma node.",
            expected = null,
            actual = "'Badge' (leaf)",
            sourceLocation = null,
            figmaNodeId = "   ",
            figmaNodeName = ""
        )

        val entry = Json.parseToJsonElement(reporter.format(listOf(diagnostic)))
            .jsonObject.getValue("diagnostics")
            .jsonArray.single()
            .jsonObject

        assertEquals("EXTRA_NODE_WARNING", entry.getValue("rule").jsonPrimitive.content)
        assertEquals("WARNING", entry.getValue("severity").jsonPrimitive.content)
        assertEquals("'Badge' (leaf)", entry.getValue("actual").jsonPrimitive.content)
        assertNull(entry["file"])
        assertNull(entry["line"])
        assertNull(entry["col"])
        assertNull(entry["expected"])
        assertNull(entry["message"])
        assertNull(entry["designId"])
        assertNull(entry["designName"])
    }

    /**
     * Verifies that file paths are relativized against baseDir with forward slashes and design metadata is trimmed.
     */
    @Test
    fun `normalizes source paths relative to baseDir and preserves design metadata`() {
        val windowsStyleRelative = "app\\src\\ui\\HomeScreen.kt"
        val diagnostic = LayoutDiagnostic(
            ruleId = "TOPOLOGY_DIRECTION_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected HORIZONTAL, found VERTICAL.",
            expected = "HORIZONTAL",
            actual = "VERTICAL",
            sourceLocation = SourceLocation(baseDir.resolve(windowsStyleRelative).toString(), 42, 13),
            figmaNodeId = " 2:10 ",
            figmaNodeName = " ActionRow "
        )

        val entry = Json.parseToJsonElement(reporter.format(listOf(diagnostic)))
            .jsonObject.getValue("diagnostics")
            .jsonArray.single()
            .jsonObject

        assertEquals("app/src/ui/HomeScreen.kt", entry.getValue("file").jsonPrimitive.content)
        assertEquals("42", entry.getValue("line").jsonPrimitive.content)
        assertEquals("13", entry.getValue("col").jsonPrimitive.content)
        assertEquals("2:10", entry.getValue("designId").jsonPrimitive.content)
        assertEquals("ActionRow", entry.getValue("designName").jsonPrimitive.content)
    }

    /**
     * Verifies that prettyPrint formats multi-line JSON structurally equivalent to compact single-line JSON.
     */
    @Test
    fun `supports prettyPrint without altering JSON structure`() {
        val diagnostic = LayoutDiagnostic(
            ruleId = "FONT_SIZE_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected font size 16sp, found 18sp.",
            expected = "16sp",
            actual = "18sp"
        )
        val compact = JsonAgentReporter(baseDir = baseDir, prettyPrint = false).format(listOf(diagnostic))
        val pretty = JsonAgentReporter(baseDir = baseDir, prettyPrint = true).format(listOf(diagnostic))

        assertFalse(compact.contains('\n'))
        assertTrue(pretty.contains('\n'))
        assertEquals(Json.parseToJsonElement(compact), Json.parseToJsonElement(pretty))
    }

    /**
     * Verifies that report streams directly into an Appendable sink matching format and remains deterministic (NFR-06).
     */
    @Test
    fun `streams identically to Appendable sink across repeated invocations`() {
        val diagnostics = listOf(
            LayoutDiagnostic(
                ruleId = "BORDER_WIDTH_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Expected 1dp border width, found 2dp.",
                expected = "1dp",
                actual = "2dp",
                sourceLocation = SourceLocation("Card.kt", 19, 9)
            )
        )
        val sink = StringBuilder()

        reporter.report(diagnostics, sink)

        val expected = reporter.format(diagnostics)
        assertEquals(expected, sink.toString())
        repeat(10) {
            assertEquals(expected, reporter.format(diagnostics))
        }
    }

    /**
     * Verifies that the JSON report always holds the not-compared count, and the list only when listing is on.
     */
    @ParameterizedTest(name = "listNotCompared={0}")
    @CsvSource("false, false", "true, true")
    fun `adds the not-compared count and lists the values only when listing is on`(listNotCompared: Boolean, listed: Boolean) {
        val value = NotComparedValue("text color", "Theme color 'primary' could not be resolved", SourceLocation("Screen.kt", 4, 2), "1:23", "Title")
        val reporter = JsonAgentReporter(baseDir = baseDir, listNotCompared = listNotCompared)

        val json = Json.parseToJsonElement(reporter.format(DiffReport(emptyList(), listOf(value)))).jsonObject

        assertEquals("1", json.getValue("notCompared").jsonPrimitive.content)
        assertEquals(listed, json.containsKey("notComparedValues"))
    }

    /**
     * Verifies the fields of one listed value that was not compared.
     */
    @Test
    fun `lists a value not compared with its property reason location and Figma node`() {
        val value = NotComparedValue("text color", "Theme color 'primary' could not be resolved", SourceLocation("Screen.kt", 4, 2), "1:23", "Title")
        val reporter = JsonAgentReporter(baseDir = baseDir, listNotCompared = true)

        val entry = Json.parseToJsonElement(reporter.format(DiffReport(emptyList(), listOf(value)))).jsonObject
            .getValue("notComparedValues").jsonArray.single().jsonObject

        assertEquals(
            mapOf(
                "property" to "text color",
                "reason" to "Theme color 'primary' could not be resolved",
                "file" to "Screen.kt",
                "line" to "4",
                "col" to "2",
                "designId" to "1:23",
                "designName" to "Title"
            ),
            entry.mapValues { it.value.jsonPrimitive.content }
        )
    }

    /**
     * Verifies that the optional top-level provider field is emitted when set on DiffReport.
     */
    @Test
    fun `includes optional top-level provider field when supplied`() {
        val output = reporter.format(DiffReport(emptyList(), provider = "penpot"))

        val root = Json.parseToJsonElement(output).jsonObject
        assertEquals("penpot", root.getValue("provider").jsonPrimitive.content)
    }

    /**
     * Verifies the `material3` object with the found version, the version used and the source.
     */
    @Test
    fun `adds the Material 3 version of the run`() {
        val material3 = Material3Info(found = "1.3.2", used = "1.3", source = "gradle", usesFoundVersion = true)

        val output = reporter.format(DiffReport(emptyList(), material3 = material3))

        assertEquals(
            """{"status":"ok","errors":0,"warnings":0,"notCompared":0,"diagnostics":[],"material3":{"found":"1.3.2","used":"1.3","source":"gradle"}}""",
            output
        )
    }

    /**
     * Verifies that `found` is left out when no Material 3 version was found.
     */
    @Test
    fun `leaves out the found version when none was found`() {
        val material3 = Material3Info(found = null, used = "1.4", source = "default", usesFoundVersion = false)

        val json = Json.parseToJsonElement(reporter.format(DiffReport(emptyList(), material3 = material3))).jsonObject

        assertEquals(setOf("used", "source"), json.getValue("material3").jsonObject.keys)
    }
}
