package alanna.diff.rules

import alanna.core.ir.LayoutNode
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext

/**
 * Contract for a decoupled, stateless layout validation rule evaluated against a matched
 * `(figma, compose)` canonical IR node pair (A.19 §4.1, §4.4.6).
 *
 * Separating validation rules from tree traversal (`IRConformanceDiffVisitor`) keeps rule
 * evaluation decoupled from traversal mechanics and allows new rules to be registered
 * polymorphically in [CompositeRuleEngine] without modifying the engine core.
 */
interface LayoutValidationRule {

    /**
     * Stable, non-blank machine-readable identifier uniquely naming this validation rule
     * (e.g. `"TOPOLOGY"`, `"SPACING_TOLERANCE"`, `"SIZING_CONSTRAINT"`, or `"STYLE_TOKEN"`).
     */
    val ruleId: String

    /**
     * Evaluates a matched pair of canonical IR nodes under [context] and returns all detected
     * layout deviations in deterministic order (NFR-06).
     *
     * Implementations must be pure and side-effect-free so repeated runs (such as `--watch`)
     * remain deterministic and thread-safe.
     *
     * @param figma Concrete Figma IR node acting as the design specification.
     * @param compose Matched Compose IR node extracted from Kotlin source code.
     * @param context Active validation context carrying dp tolerance, pre-diff warnings, and parent info.
     * @return Ordered list of [LayoutDiagnostic] findings, or an empty list when conforming.
     */
    fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic>
}
