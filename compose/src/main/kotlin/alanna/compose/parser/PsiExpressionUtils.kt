package alanna.compose.parser

import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * Utility functions for navigating, querying, and unpacking Kotlin PSI AST expressions.
 * Provides unified handling across direct expressions, dot-qualified chains, argument lookups,
 * and lambda resolution across the Compose parser pipeline.
 */
object PsiExpressionUtils {

    /**
     * Unpacks a [KtCallExpression] whether it is invoked directly or as the selector
     * of a dot-qualified expression.
     */
    fun unpackCall(expr: KtExpression?): KtCallExpression? = when (expr) {
        is KtCallExpression -> expr
        is KtDotQualifiedExpression -> expr.selectorExpression as? KtCallExpression
        else -> null
    }

    /**
     * Extracts the simple identifier name from an expression (reference, call, or dot-qualified selector).
     */
    fun unpackName(expr: KtExpression?): String? = when (expr) {
        is KtNameReferenceExpression -> expr.getReferencedName()
        is KtCallExpression -> expr.calleeExpression?.text
        is KtDotQualifiedExpression -> {
            when (val selector = expr.selectorExpression) {
                is KtCallExpression -> selector.calleeExpression?.text
                is KtNameReferenceExpression -> selector.getReferencedName()
                else -> selector?.text
            }
        }
        else -> expr?.text
    }

    /**
     * Extracts the parameter name from a value argument, or null if unnamed or positional.
     */
    fun getArgumentName(arg: KtValueArgument): String? =
        arg.getArgumentName()?.asName?.asString()

    /**
     * Finds a named value argument on a call matching [paramName].
     */
    fun findArgument(call: KtCallExpression, paramName: String): KtValueArgument? =
        call.valueArguments.find { getArgumentName(it) == paramName }

    /**
     * Resolves the expression for a parameter, checking named arguments first ([paramName]),
     * and optionally falling back to a positional argument at [positionalIndex] ONLY if
     * that argument is unnamed.
     */
    fun findArgumentExpression(
        call: KtCallExpression,
        paramName: String,
        positionalIndex: Int? = null
    ): KtExpression? {
        val named = findArgument(call, paramName)
        if (named != null) return named.getArgumentExpression()

        if (positionalIndex != null && positionalIndex in call.valueArguments.indices) {
            val arg = call.valueArguments[positionalIndex]
            if (arg.getArgumentName() == null) {
                return arg.getArgumentExpression()
            }
        }
        return null
    }

    /**
     * Resolves an explicitly named lambda parameter on a call (e.g. `topBar = { ... }`, `placeholder = { ... }`).
     * Does not fall back to trailing lambdas.
     */
    fun findNamedLambda(
        call: KtCallExpression,
        paramName: String
    ): KtLambdaExpression? {
        val namedArg = findArgument(call, paramName)
        return unwrapLambda(namedArg?.getArgumentExpression())
    }

    /**
     * Resolves a trailing lambda or a content lambda passed via value arguments.
     *
     * Resolution order:
     * 1. Trailing lambda argument (e.g. `Container(...) { ... }`).
     * 2. Explicit named parameter match ([paramName]) if specified.
     * 3. Standard Compose content parameter names ("content", "itemContent").
     * 4. Fallback to the last lambda expression in the argument list (in Compose/Kotlin DSLs,
     *    the UI content lambda is conventionally the final parameter).
     */
    fun findLambda(
        call: KtCallExpression,
        paramName: String? = null
    ): KtLambdaExpression? {
        // 1. Trailing lambda argument
        val trailing = call.lambdaArguments.firstOrNull()?.getLambdaExpression()
        if (trailing != null) return trailing

        // 2. Explicit named parameter match if requested
        if (paramName != null) {
            val namedArg = findArgument(call, paramName)
            val lambda = unwrapLambda(namedArg?.getArgumentExpression())
            if (lambda != null) return lambda
        }

        // 3. Known Compose content parameter names
        for (candidateName in listOf("content", "itemContent")) {
            val arg = findArgument(call, candidateName)
            val lambda = unwrapLambda(arg?.getArgumentExpression())
            if (lambda != null) return lambda
        }

        // 4. Fallback: last lambda in value arguments (excluding event callbacks like onClick, onLeftClick, etc.)
        return call.valueArguments
            .reversed()
            .filter { arg ->
                val name = getArgumentName(arg)
                name == null || !(name.startsWith("on") && name.length > 2 && name[2].isUpperCase())
            }
            .firstNotNullOfOrNull { unwrapLambda(it.getArgumentExpression()) }
    }

    /**
     * Unwraps a lambda expression across parenthesized, labeled, or annotated wrappers.
     */
    fun unwrapLambda(expr: KtExpression?): KtLambdaExpression? = when (expr) {
        is KtLambdaExpression -> expr
        is KtAnnotatedExpression -> unwrapLambda(expr.baseExpression)
        is KtLabeledExpression -> unwrapLambda(expr.baseExpression)
        is KtParenthesizedExpression -> unwrapLambda(expr.expression)
        else -> null
    }

    /**
     * Extracts a literal string value from an expression, stripping surrounding quotes
     * and handling string templates if present.
     */
    fun extractStringLiteral(expr: KtExpression?): String? {
        if (expr == null) return null
        if (expr is KtStringTemplateExpression) {
            val entries = expr.entries
            if (entries.size == 1) {
                return entries.first().text
            }
        }
        return expr.text.removeSurrounding("\"")
    }
}
