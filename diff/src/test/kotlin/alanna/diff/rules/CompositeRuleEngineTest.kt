package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit tests for [LayoutValidationRule] and [CompositeRuleEngine], verifying polymorphic rule
 * orchestration, deterministic ordering, defensive immutability, Fail-Fast ruleId validation,
 * and integration with [ConformanceDiffEngine] (NFR-06).
 */
class CompositeRuleEngineTest {

    /**
     * Creates a rule with [id] whose result comes from [body].
     */
    private fun stubRule(
        id: String,
        body: (LayoutNode, LayoutNode, ValidationContext) -> List<LayoutDiagnostic>
    ): LayoutValidationRule = object : LayoutValidationRule {
        override val ruleId: String = id
        /**
         * Returns the diagnostics from the stub body.
         */
        override fun evaluate(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext
        ): List<LayoutDiagnostic> = body(figma, compose, context)
    }

    /**
     * Builds a 14 sp text node with a Figma id, a name and a source line.
     */
    private fun sampleText(
        text: String = "Hello",
        id: String? = "1:10",
        name: String? = "Greeting",
        line: Int = 10
    ): TextNode = TextNode(
        text = text,
        fontSizeSp = IrValue.Known(14f),
        id = id,
        name = name,
        sourceLocation = SourceLocation("Screen.kt", line, 5)
    )

    /**
     * Verifies that CompositeRuleEngine executes all registered rules polymorphically in
     * declaration order and aggregates their emitted diagnostics deterministically.
     */
    @Test
    fun `evaluates multiple polymorphic rules in deterministic registration order`() {
        val executionOrder = mutableListOf<String>()
        val firstRule = stubRule("RULE_ONE") { figma, compose, _ ->
            executionOrder.add("RULE_ONE")
            listOf(
                LayoutDiagnostic(
                    ruleId = "RULE_ONE",
                    severity = DiagnosticSeverity.ERROR,
                    message = "First finding"
                ).withNodes(figma, compose)
            )
        }
        val silentRule = stubRule("RULE_SILENT") { _, _, _ ->
            executionOrder.add("RULE_SILENT")
            emptyList()
        }
        val secondRule = stubRule("RULE_TWO") { figma, compose, _ ->
            executionOrder.add("RULE_TWO")
            listOf(
                LayoutDiagnostic(
                    ruleId = "RULE_TWO",
                    severity = DiagnosticSeverity.WARNING,
                    message = "Second finding A"
                ).withNodes(figma, compose),
                LayoutDiagnostic(
                    ruleId = "RULE_TWO",
                    severity = DiagnosticSeverity.ERROR,
                    message = "Second finding B"
                ).withNodes(figma, compose)
            )
        }

        val engine = CompositeRuleEngine(firstRule, silentRule, secondRule)
        val diagnostics = engine.evaluate(sampleText(), sampleText(), ValidationContext())

        assertEquals(listOf("RULE_ONE", "RULE_SILENT", "RULE_TWO"), executionOrder)
        assertEquals(3, diagnostics.size)
        assertEquals(listOf("First finding", "Second finding A", "Second finding B"), diagnostics.map { it.message })
    }

    /**
     * Verifies that an empty CompositeRuleEngine safely returns an empty diagnostic list.
     */
    @Test
    fun `returns empty list when no validation rules are registered`() {
        val engine = CompositeRuleEngine()
        val diagnostics = engine.evaluate(sampleText(), sampleText(), ValidationContext())

        assertTrue(engine.rules.isEmpty())
        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that CompositeRuleEngine rejects rules whose ruleId is empty or whitespace-only.
     */
    @ParameterizedTest(name = "rejects blank ruleId \"{0}\"")
    @ValueSource(strings = ["", " ", "   ", "\t\n"])
    fun `rejects rule with blank ruleId at construction time`(blankRuleId: String) {
        val invalidRule = stubRule(blankRuleId) { _, _, _ -> emptyList() }

        assertFailsWith<IllegalArgumentException> {
            CompositeRuleEngine(listOf(invalidRule))
        }
    }

    /**
     * Verifies that CompositeRuleEngine rejects duplicate ruleIds at construction time (Fail-Fast).
     */
    @Test
    fun `rejects duplicate ruleIds at construction time`() {
        val ruleA = stubRule("TOPOLOGY") { _, _, _ -> emptyList() }
        val ruleB = stubRule("TOPOLOGY") { _, _, _ -> emptyList() }

        val exception = assertFailsWith<IllegalArgumentException> {
            CompositeRuleEngine(listOf(ruleA, ruleB))
        }

        assertTrue(exception.message.orEmpty().contains("TOPOLOGY"))
    }

    /**
     * Verifies that mutating the caller's input list after constructing CompositeRuleEngine does
     * not alter the engine's active rule snapshot.
     */
    @Test
    fun `defensively copies input rule list to preserve immutability`() {
        val mutableRules = mutableListOf(
            stubRule("INITIAL_RULE") { figma, compose, _ ->
                listOf(
                    LayoutDiagnostic(
                        ruleId = "INITIAL_RULE",
                        severity = DiagnosticSeverity.WARNING,
                        message = "Initial finding"
                    ).withNodes(figma, compose)
                )
            }
        )
        val engine = CompositeRuleEngine(mutableRules)

        mutableRules.clear()
        mutableRules.add(stubRule("MUTATED_RULE") { _, _, _ -> emptyList() })

        assertEquals(listOf("INITIAL_RULE"), engine.rules.map { it.ruleId })
        val diagnostics = engine.evaluate(sampleText(), sampleText(), ValidationContext())
        assertEquals(1, diagnostics.size)
        assertEquals("INITIAL_RULE", diagnostics.single().ruleId)
    }

    /**
     * Verifies that CompositeRuleEngine plugs directly into ConformanceDiffEngine as a
     * NodePairEvaluator and receives updated ValidationContext (tolerance, parentDirection, nodePath)
     * across nested container traversal.
     */
    @Test
    fun `integrates directly with ConformanceDiffEngine and forwards nested ValidationContext`() {
        val observedScopes = mutableListOf<Triple<String?, IrValue<LayoutDirection>, List<String>>>()
        val scopeRule = stubRule("SCOPE_INSPECTOR") { figma, compose, context ->
            observedScopes.add(Triple(figma.name, context.parent.direction, context.parent.nodePath))
            if (figma is TextNode && compose is TextNode && !context.isWithinTolerance(16f, 20f)) {
                listOf(
                    LayoutDiagnostic(
                        ruleId = "SCOPE_INSPECTOR",
                        severity = DiagnosticSeverity.ERROR,
                        message = "Tolerance check failed on nested text",
                        expected = "16dp",
                        actual = "20dp"
                    ).withNodes(figma, compose)
                )
            } else {
                emptyList()
            }
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:1",
            name = "ScreenRoot",
            children = listOf(sampleText(text = "Title", id = "1:2", name = "TitleText"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ScreenColumn",
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            children = listOf(sampleText(text = "Title", id = null, name = "Text", line = 12))
        )

        val ruleEngine = CompositeRuleEngine(scopeRule)
        val diffEngine = ConformanceDiffEngine(ruleEngine)
        val diagnostics = diffEngine.diff(figmaRoot, composeRoot, ValidationContext(run = RunScope(toleranceDp = 1.0f)))

        assertEquals(2, observedScopes.size)
        assertEquals(Triple("ScreenRoot", IrValue.Absent, emptyList()), observedScopes[0])
        assertEquals(
            Triple("TitleText", IrValue.Known(LayoutDirection.VERTICAL), listOf("ScreenRoot")),
            observedScopes[1]
        )

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals("1:2", finding.figmaNodeId)
        assertEquals("TitleText", finding.figmaNodeName)
        assertEquals(SourceLocation("Screen.kt", 12, 5), finding.sourceLocation)
    }
}
