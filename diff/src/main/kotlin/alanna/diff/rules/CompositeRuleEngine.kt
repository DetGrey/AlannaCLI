package alanna.diff.rules

import alanna.core.ir.LayoutNode
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.NodePairEvaluator
import alanna.diff.engine.ValidationContext

/**
 * Orchestrates a polymorphic, ordered collection of active [LayoutValidationRule] instances
 * across every matched `(figma, compose)` node pair (A.19 §4.4.6).
 *
 * Implements [NodePairEvaluator] directly so it plugs cleanly into `IRConformanceDiffVisitor`
 * and `ConformanceDiffEngine` while preserving an acyclic `rules -> engine -> core-ir`
 * package dependency direction.
 *
 * Enforces Fail-Fast configuration integrity at construction time by rejecting blank or
 * duplicate [LayoutValidationRule.ruleId] values, and defensively copies the supplied rule
 * list to guarantee immutability and deterministic execution across repeated runs (NFR-06).
 */
class CompositeRuleEngine(
    rules: List<LayoutValidationRule>
) : NodePairEvaluator {

    /** Immutable snapshot of active validation rules in deterministic evaluation order. */
    val rules: List<LayoutValidationRule> = rules.toList()

    /**
     * Convenience constructor accepting an ordered vararg sequence of active [rules].
     *
     * @param rules Active validation rules evaluated sequentially for each matched node pair.
     */
    constructor(vararg rules: LayoutValidationRule) : this(rules.toList())

    init {
        // Fail-fast check: every registered rule must carry a unique, non-blank ruleId
        val seenIds = HashSet<String>(this.rules.size)
        for (rule in this.rules) {
            require(rule.ruleId.isNotBlank()) {
                "LayoutValidationRule ruleId must not be blank."
            }
            require(seenIds.add(rule.ruleId)) {
                "Duplicate LayoutValidationRule ruleId registered: '${rule.ruleId}'."
            }
        }
    }

    /**
     * Evaluates every active rule in [rules] sequentially against `(figma, compose)` under
     * [context] and aggregates all emitted diagnostics in deterministic registration order.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context containing tolerances, pre-diff warnings, and parent info.
     * @return Immutable list of diagnostics aggregated across all active rules.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> {
        if (rules.isEmpty()) {
            return emptyList()
        }
        return buildList {
            for (rule in rules) {
                addAll(rule.evaluate(figma, compose, context))
            }
        }
    }
}
