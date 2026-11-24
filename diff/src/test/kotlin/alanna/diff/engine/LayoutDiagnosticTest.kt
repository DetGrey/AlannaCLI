package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Unit tests for [LayoutDiagnostic] and [DiagnosticSeverity], verifying required metadata fields,
 * default values, Fail-Fast invariants, and node-pair enrichment via [LayoutDiagnostic.withNodes]
 * (FR-10, FR-11, NFR-03).
 */
class LayoutDiagnosticTest {

    /**
     * Verifies that LayoutDiagnostic preserves all metadata fields including expected/actual values,
     * Compose source location, and Figma node references (id and name) for both severity levels.
     */
    @ParameterizedTest(name = "preserves full metadata for severity {0}")
    @EnumSource(DiagnosticSeverity::class)
    fun `preserves all fields including Figma node reference and source location`(
        severity: DiagnosticSeverity
    ) {
        val location = SourceLocation("ProfileScreen.kt", 42, 13)
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = severity,
            message = "Expected 16dp spacing, found 24dp",
            expected = "16dp",
            actual = "24dp",
            sourceLocation = location,
            figmaNodeId = "1:46",
            figmaNodeName = "HeaderColumn"
        )

        assertEquals("SPACING_MISMATCH", diagnostic.ruleId)
        assertEquals(severity, diagnostic.severity)
        assertEquals("Expected 16dp spacing, found 24dp", diagnostic.message)
        assertEquals("16dp", diagnostic.expected)
        assertEquals("24dp", diagnostic.actual)
        assertEquals(location, diagnostic.sourceLocation)
        assertEquals("1:46", diagnostic.figmaNodeId)
        assertEquals("HeaderColumn", diagnostic.figmaNodeName)
    }

    /**
     * Verifies that optional fields default to null when constructing a minimal LayoutDiagnostic.
     */
    @Test
    fun `defaults optional traceability and diff values to null`() {
        val diagnostic = LayoutDiagnostic(
            ruleId = "REDUNDANT_BOX",
            severity = DiagnosticSeverity.WARNING,
            message = "Redundant single-child Box wrapper flattened"
        )

        assertNull(diagnostic.expected)
        assertNull(diagnostic.actual)
        assertNull(diagnostic.sourceLocation)
        assertNull(diagnostic.figmaNodeId)
        assertNull(diagnostic.figmaNodeName)
    }

    /**
     * Verifies that LayoutDiagnostic rejects empty or whitespace-only ruleId values (Fail-Fast).
     */
    @ParameterizedTest(name = "rejects blank ruleId \"{0}\"")
    @ValueSource(strings = ["", " ", "   ", "\t\n"])
    fun `rejects blank ruleId`(blankRuleId: String) {
        assertFailsWith<IllegalArgumentException> {
            LayoutDiagnostic(
                ruleId = blankRuleId,
                severity = DiagnosticSeverity.ERROR,
                message = "Valid diagnostic message"
            )
        }
    }

    /**
     * Verifies that LayoutDiagnostic rejects empty or whitespace-only message values (Fail-Fast).
     */
    @ParameterizedTest(name = "rejects blank message \"{0}\"")
    @ValueSource(strings = ["", " ", "   ", "\t\n"])
    fun `rejects blank message`(blankMessage: String) {
        assertFailsWith<IllegalArgumentException> {
            LayoutDiagnostic(
                ruleId = "TOPOLOGY_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = blankMessage
            )
        }
    }

    /**
     * Verifies that withNodes populates Figma id/name and falls back to the Compose node's sourceLocation.
     */
    @Test
    fun `withNodes populates Figma traceability and falls back to Compose sourceLocation`() {
        val composeLocation = SourceLocation("LoginScreen.kt", 19, 9)
        val figmaNode = TextNode(
            text = "Sign In",
            fontSizeSp = IrValue.Known(16f),
            id = "4:21",
            name = "PrimaryTitle"
        )
        val composeNode = TextNode(
            text = "Sign In",
            fontSizeSp = IrValue.Known(14f),
            sourceLocation = composeLocation
        )

        val diagnostic = LayoutDiagnostic(
            ruleId = "FONT_SIZE_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16sp font size, found 14sp",
            expected = "16sp",
            actual = "14sp"
        ).withNodes(figmaNode, composeNode)

        assertEquals("FONT_SIZE_MISMATCH", diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
        assertEquals("16sp", diagnostic.expected)
        assertEquals("14sp", diagnostic.actual)
        assertEquals(composeLocation, diagnostic.sourceLocation)
        assertEquals("4:21", diagnostic.figmaNodeId)
        assertEquals("PrimaryTitle", diagnostic.figmaNodeName)
    }

    /**
     * Verifies that withNodes preserves an existing finer-grained sourceLocation (such as a specific
     * padding or spacing modifier line) while enriching Figma node metadata.
     */
    @Test
    fun `withNodes preserves explicit sourceLocation over Compose node location`() {
        val nodeLocation = SourceLocation("Card.kt", 10, 5)
        val modifierLocation = SourceLocation("Card.kt", 12, 13)
        val figmaContainer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "8:100",
            name = "CardContainer"
        )
        val composeContainer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            sourceLocation = nodeLocation
        )

        val diagnostic = LayoutDiagnostic(
            ruleId = "PADDING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp top padding, found 8dp",
            expected = "16dp",
            actual = "8dp",
            sourceLocation = modifierLocation
        ).withNodes(figmaContainer, composeContainer)

        assertEquals(modifierLocation, diagnostic.sourceLocation)
        assertEquals("8:100", diagnostic.figmaNodeId)
        assertEquals("CardContainer", diagnostic.figmaNodeName)
    }
}
