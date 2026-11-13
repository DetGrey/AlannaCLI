package alanna.compose.psi

import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * Encapsulates the resolved target `@Composable` function and all non-preview composable
 * declarations within the same Kotlin file for intra-file lookup.
 *
 * @property target The selected main `@Composable` function to transform into canonical IR.
 * @property intraFileComposables Lookup map associating simple function names with their AST nodes
 *                                for all non-preview composables defined in the file.
 * @property allCandidates All valid non-preview `@Composable` functions identified in the file.
 */
data class TargetComposableResolution(
    val target: KtNamedFunction,
    val intraFileComposables: Map<String, KtNamedFunction>,
    val allCandidates: List<KtNamedFunction>
)
