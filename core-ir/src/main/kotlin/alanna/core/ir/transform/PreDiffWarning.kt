package alanna.core.ir.transform

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue

/**
 * Non-fatal diagnostic signals collected during pre-diff IR normalization and inspection
 * (FR-10, FR-11, FR-13).
 *
 * Designed as an immutable, `:core-ir`-owned contract so normalization passes, the CLI orchestrator,
 * and downstream `:diff` validation rules share a uniform warning representation (ADR-05).
 */
sealed interface PreDiffWarning {
    val sourceLocation: SourceLocation?

    /**
     * Emitted when a redundant single-child `Box` wrapper without visual or geometric effect
     * is flattened from the layout tree (Yang & Li, 2024 / FR-13).
     *
     * @property sourceLocation Precise source location of the pruned wrapper `Box`.
     */
    data class RedundantBoxWrapper(
        override val sourceLocation: SourceLocation
    ) : PreDiffWarning

    /**
     * Emitted when a dimension token could not be read from the project's theme, but its name
     * suggests a usual value (`suggestedDp`), e.g. 16dp for `medium`. The value is not compared.
     *
     * @property tokenName Simple or qualified name of the unresolved spacing/dimension token.
     * @property suggestedDp Approximate fallback value in dp inferred from standard token naming.
     * @property sourceLocation Source location of the layout node referencing the token, if available.
     */
    data class SuggestedDimensionToken(
        val tokenName: String,
        val suggestedDp: Float,
        override val sourceLocation: SourceLocation?
    ) : PreDiffWarning
}

/**
 * Pure return value of an immutable IR transformation pass that may also emit [PreDiffWarning]s.
 *
 * @property node The transformed [LayoutNode] root.
 * @property warnings Ordered list of pre-diff warnings collected during the pass.
 */
data class IrPassResult(
    val node: LayoutNode,
    val warnings: List<PreDiffWarning> = emptyList()
)

/**
 * Collects deduplicated [PreDiffWarning.SuggestedDimensionToken] warnings directly referenced on
 * this single [LayoutNode] without descending into children or inactive choice branches.
 *
 * @return Suggested-token warnings declared directly on this node.
 */
fun LayoutNode.collectDirectSuggestedTokenWarnings(): List<PreDiffWarning.SuggestedDimensionToken> = buildList {
    directDimensionTokens()
        .filter { it.isSuggested && it.suggestedDp != null }
        .distinctBy { it.name to it.suggestedDp }
        .forEach { token ->
            val suggestedDp = token.suggestedDp ?: return@forEach
            add(PreDiffWarning.SuggestedDimensionToken(token.name, suggestedDp, sourceLocation))
        }
}

/**
 * Traverses this [LayoutNode] tree in document order and collects [PreDiffWarning.SuggestedDimensionToken]
 * warnings for every unresolved [DimensionValue.TokenRef] carrying a `suggestedDp` approximation.
 *
 * Deduplicates identical `(tokenName, suggestedDp)` pairs on the same node (for example when
 * uniform `Modifier.padding(Spacing.medium)` populates all four edges with the same token).
 *
 * @return Ordered list of suggested-token warnings across the tree.
 */
fun LayoutNode.collectSuggestedTokenWarnings(): List<PreDiffWarning.SuggestedDimensionToken> = buildList {
    fun visit(node: LayoutNode) {
        addAll(node.collectDirectSuggestedTokenWarnings())
        node.directChildren().forEach(::visit)
    }
    visit(this@collectSuggestedTokenWarnings)
}

/**
 * Lazily yields all [DimensionValue.TokenRef] instances referenced directly by this node's
 * sizing constraints, coordinate offset, spacing, padding, scroll insets, or flow line spacing.
 */
private fun LayoutNode.directDimensionTokens(): Sequence<DimensionValue.TokenRef> = sequence {
    suspend fun SequenceScope<DimensionValue.TokenRef>.yieldDimension(value: IrValue<DimensionValue>) {
        val token = value.knownValue() as? DimensionValue.TokenRef ?: return
        yield(token)
    }

    suspend fun SequenceScope<DimensionValue.TokenRef>.yieldSpacing(value: IrValue<Spacing>) {
        when (val spacing = value.knownValue()) {
            is Spacing.Token -> yield(spacing.token)
            is Spacing.WithSpacers -> yieldSpacing(spacing.base)
            else -> Unit
        }
    }

    suspend fun SequenceScope<DimensionValue.TokenRef>.yieldPadding(value: IrValue<PaddingValues>) {
        val padding = value.knownValue() ?: return
        for (terms in padding.contributions.values) {
            for (term in terms) yieldDimension(term)
        }
    }

    (constraints.horizontal.knownValue() as? SizingRule.FIXED)?.let { yieldDimension(it.measure) }
    (constraints.vertical.knownValue() as? SizingRule.FIXED)?.let { yieldDimension(it.measure) }
    constraints.offset.knownValue()?.let { offset ->
        yieldDimension(offset.x)
        yieldDimension(offset.y)
    }

    if (this@directDimensionTokens is ContainerNode) {
        yieldSpacing(spacing)
        yieldPadding(padding)
        yieldPadding(scrollContentInsets)
        flow?.let { yieldSpacing(it.lineSpacing) }
    }
}

/**
 * Returns the immediate nested [LayoutNode]s inside containers, choice branches, or repeat templates.
 */
private fun LayoutNode.directChildren(): List<LayoutNode> = when (this) {
    is ContainerNode -> children
    is ChoiceNode -> branches.flatMap { it.nodes }
    is RepeatNode -> nodes
    is TextNode, is LeafNode -> emptyList()
}
