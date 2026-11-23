package alanna.compose.parser

import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * Utility functions for navigating, querying, and unpacking Kotlin PSI AST expressions.
 * Provides unified handling across direct expressions, dot-qualified chains, argument lookups,
 * and lambda resolution across the Compose parser pipeline.
 */
object PsiExpressionUtils {

    /**
     * Resolves the initializer of one visible, immutable local variable (`val`).
     * Returns the original expression when there is no matching declaration.
     */
    internal fun resolveLocalValInitializer(expression: KtExpression?): KtExpression? {
        val value = expression?.let(KtPsiUtil::deparenthesize) ?: return null
        if (value !is KtNameReferenceExpression) return value
        val declaration = resolveSameFileDeclaration(value) ?: return value
        // Follow val anchor = Alignment.Center once. A parameter, member, or var stays unknown.
        val property = declaration as? KtProperty ?: return null
        if (!property.isLocal || property.isVar) return null
        return property.initializer?.let(KtPsiUtil::deparenthesize)
    }

    /**
     * Reads the member name of a constant on the requested Kotlin owner.
     * Accepts qualified names and matching imports, including imported aliases.
     */
    internal fun readConstantName(expression: KtExpression?, owner: String): String? {
        return when (val value = resolveLocalValInitializer(expression)) {
            // In Alignment.Bottom, only read Bottom when it belongs to Alignment.
            is KtDotQualifiedExpression -> {
                if (value.receiverExpression.text !in setOf(owner, owner.substringAfterLast('.'))) return null
                (value.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            }
            is KtNameReferenceExpression -> {
                val name = value.getReferencedName()
                val imports = value.containingKtFile.importDirectives.mapNotNull { it.importPath }
                val direct = imports.singleOrNull {
                    !it.isAllUnder && (it.alias?.asString() ?: it.fqName.shortName().asString()) == name
                }
                when {
                    direct != null -> direct.fqName.shortName().asString()
                        .takeIf { direct.fqName.parent().asString() == owner }
                    imports.any { it.isAllUnder && it.fqName.asString() == owner } -> name
                    else -> null
                }
            }
            else -> null
        }
    }

    /**
     * Looks up a name in the same Kotlin file, using the nearest visible declaration.
     * Also handles qualified properties such as `Palette.badge`.
     */
    internal fun resolveSameFileDeclaration(reference: KtExpression): KtNamedDeclaration? = when (reference) {
        is KtNameReferenceExpression -> findVisibleDeclaration(reference)
        is KtDotQualifiedExpression -> {
            // For Palette.badge, first find Palette and then look for badge inside it.
            val name = (reference.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            val members = when (val owner = resolveSameFileDeclaration(reference.receiverExpression)) {
                is KtObjectDeclaration -> owner.declarations
                is KtClass -> owner.companionObjects.singleOrNull()?.declarations.orEmpty()
                else -> emptyList()
            }
            members.singleOrNull { (it as? KtNamedDeclaration)?.name == name } as? KtNamedDeclaration
        }
        else -> null
    }

    /**
     * Searches from the innermost scope outward for a visible declaration with the same name.
     * A declaration later in the same block is outside the search.
     */
    private fun findVisibleDeclaration(reference: KtNameReferenceExpression): KtNamedDeclaration? {
        val name = reference.getReferencedName()
        val offset = reference.textRange.startOffset
        // Look in the nearest block first, then move outward.
        for (scope in generateSequence(reference.parent) { it.parent }) {
            val declarations: List<KtDeclaration> = when (scope) {
                // A local name only counts once its declaration has ended.
                is KtBlockExpression -> scope.statements.filterIsInstance<KtDeclaration>()
                    .filter { it.textRange.endOffset <= offset }
                is KtFunction -> scope.valueParameters
                is KtForExpression -> listOfNotNull(scope.loopParameter, scope.destructuringDeclaration)
                is KtCatchClause -> listOfNotNull(scope.catchParameter)
                is KtClassBody -> scope.declarations + (scope.parent as? KtClass)?.primaryConstructorParameters.orEmpty()
                is KtFile -> scope.declarations
                else -> continue
            }
            val matches = declarations.flatMap { declaration ->
                when (declaration) {
                    // A declaration like val (first, second) adds both names.
                    is KtDestructuringDeclaration -> declaration.entries
                    is KtParameter -> declaration.destructuringDeclaration?.entries ?: listOf(declaration)
                    is KtNamedDeclaration -> listOf(declaration)
                    else -> emptyList()
                }
            }.filter { it.name == name }
            if (matches.isNotEmpty()) {
                // Inside a block, take the closest earlier match. Elsewhere, require one match.
                return if (scope is KtBlockExpression) matches.last() else matches.singleOrNull()
            }
        }
        return null
    }

    /**
     * Extracts a [KtCallExpression] whether it is invoked directly or as the selector
     * of a dot-qualified expression.
     */
    fun extractCallExpression(expr: KtExpression?): KtCallExpression? = when (expr) {
        is KtCallExpression -> expr
        is KtDotQualifiedExpression -> expr.selectorExpression as? KtCallExpression
        else -> null
    }

    /**
     * Extracts the simple identifier name from an expression (reference, call, or dot-qualified selector).
     */
    fun extractIdentifierName(expr: KtExpression?): String? = when (expr) {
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
    fun extractArgumentName(arg: KtValueArgument): String? =
        arg.getArgumentName()?.asName?.asString()

    /**
     * Finds a named argument or an unnamed argument at [positionalIndex].
     */
    fun findArgument(
        call: KtCallExpression,
        paramName: String,
        positionalIndex: Int? = null
    ): KtValueArgument? {
        val named = call.valueArguments.find { extractArgumentName(it) == paramName }
        if (named != null || positionalIndex == null) return named

        // In FlowRow(Modifier) { ... }, the block is outside the parentheses and has no argument index here.
        return call.valueArgumentList?.arguments?.getOrNull(positionalIndex)?.takeIf {
            extractArgumentName(it) == null
        }
    }

    /**
     * Resolves the expression for a parameter, checking named arguments first ([paramName]),
     * and optionally falling back to a positional argument at [positionalIndex] ONLY if
     * that argument is unnamed.
     *
     * Unwraps outer parentheses automatically so callers receive the underlying expression directly.
     */
    fun findArgumentExpression(
        call: KtCallExpression,
        paramName: String,
        positionalIndex: Int? = null
    ): KtExpression? {
        val expr = findArgument(call, paramName, positionalIndex)?.getArgumentExpression() ?: return null
        return KtPsiUtil.deparenthesize(expr) ?: expr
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
                val name = extractArgumentName(arg)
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
     * Extracts a literal string value from an expression, resolving string templates
     * or single-variable local constant references. Returns null if the expression
     * is not a statically resolvable string literal.
     */
    fun extractStringLiteral(expr: KtExpression?): String? {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        if (unwrapped is KtStringTemplateExpression) {
            val entries = unwrapped.entries
            if (entries.isEmpty()) return ""
            if (!unwrapped.hasInterpolation()) {
                return entries.joinToString("") { it.text }
            }
            return null
        }
        val constant = resolveLocalValInitializer(unwrapped)
        if (constant != null && constant != unwrapped) {
            return extractStringLiteral(constant)
        }
        val text = unwrapped.text
        if (text.startsWith("\"") && text.endsWith("\"") && text.length >= 2) {
            return text.substring(1, text.length - 1)
        }
        return null
    }
}
