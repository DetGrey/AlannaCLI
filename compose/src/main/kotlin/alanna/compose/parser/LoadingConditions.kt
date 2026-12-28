package alanna.compose.parser

import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtWhenCondition
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression

/**
 * Recognises conditions that check for a loading state, such as `if (uiState.isLoading)` or
 * `is UiState.Loading ->`, so the branch can be marked as loading in the IR.
 */
internal object LoadingConditions {

    /** Standard Kotlin loading flag names such as `isLoading`, `uiState.isRecipesLoading`, or `loading`. */
    private val LOADING_CONDITION_REGEX: Regex = Regex("""(?i)(?:[A-Za-z0-9_?.]+\.)?(?:is[A-Za-z0-9_]*Loading|loading)""")

    /**
     * Classifies whether the `then` or `else` branch of an `if` represents a loading state based on
     * standard Kotlin naming (e.g. `if (uiState.isLoading)` or `if (!isLoading)`).
     */
    internal fun classifyIfLoadingBranches(condition: KtExpression?): Pair<Boolean, Boolean> {
        val unwrapped = condition?.let(KtPsiUtil::deparenthesize) ?: return false to false
        if (unwrapped is KtPrefixExpression && unwrapped.operationReference.text == "!") {
            return false to isPositiveLoadingCondition(unwrapped.baseExpression)
        }
        return isPositiveLoadingCondition(unwrapped) to false
    }

    /** Checks whether a `when` branch condition matches a loading state (e.g. `is UiState.Loading`). */
    internal fun isLoadingWhenCondition(condition: KtWhenCondition): Boolean = when (condition) {
        is KtWhenConditionIsPattern -> !condition.isNegated && matchesLoadingTypeName(condition.typeReference?.text)
        is KtWhenConditionWithExpression -> isPositiveLoadingCondition(condition.expression)
        else -> false
    }

    private fun isPositiveLoadingCondition(expr: KtExpression?): Boolean {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return false
        if (unwrapped is KtIsExpression) {
            return !unwrapped.isNegated && matchesLoadingTypeName(unwrapped.typeReference?.text)
        }
        return LOADING_CONDITION_REGEX.matches(unwrapped.text.trim())
    }

    private fun matchesLoadingTypeName(typeText: String?): Boolean {
        if (typeText.isNullOrBlank()) return false
        val simpleName = typeText.substringBefore('<').substringAfterLast('.').trim()
        return simpleName.endsWith("Loading")
    }
}
