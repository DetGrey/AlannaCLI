package alanna.compose.parser.values

import alanna.compose.parser.values.PsiExpressionUtils.findValue
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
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
     * Finds the value behind a name, e.g. `RoundedCornerShape(8.dp)` for `shape` in a component called
     * with `Cell(shape = RoundedCornerShape(8.dp))`. The name's own local `val` comes first, so a caller's
     * `val size = 8.dp` is not mixed up with a `size` parameter of the component it is passed to.
     *
     * @param reference The name to look up.
     * @param declarations Named values visible at the call: parameters bound to call-site arguments and `val`s.
     * @return The value, or `null` for a `var`, a parameter without a known argument, or an unknown name.
     */
    internal fun findValue(reference: KtNameReferenceExpression, declarations: Map<String, KtExpression>): KtExpression? {
        val declaration = resolveSameFileDeclaration(reference)
        val value = if (declaration is KtProperty && declaration.isLocal) {
            if (declaration.isVar) null else declaration.initializer
        } else {
            declarations[reference.getReferencedName()]
        }
        return value?.let { KtPsiUtil.deparenthesize(it) ?: it }?.takeIf { it != reference }
    }

    /**
     * Follows a name one step to its value with [findValue]. Every parser that reads an argument uses this,
     * so a value written at the call and a value passed as a parameter are read the same way.
     *
     * @param expression The argument, e.g. `2f` or `share` in `Modifier.weight(share)`.
     * @param declarations Named values visible at the call.
     * @return The value without parentheses, or the name itself when its value is not known.
     */
    internal fun resolveValue(expression: KtExpression, declarations: Map<String, KtExpression>): KtExpression {
        val unwrapped = KtPsiUtil.deparenthesize(expression) ?: expression
        return (unwrapped as? KtNameReferenceExpression)?.let { findValue(it, declarations) } ?: unwrapped
    }

    /**
     * Checks that a property always has the value it is declared with, e.g. `val Blue = Color(0xFF0000FF)`.
     * A `var`, a property with a getter and an `open` property can have another value when the app runs.
     *
     * @param property Property whose initializer is about to be read.
     */
    internal fun hasFixedValue(property: KtProperty): Boolean =
        !property.isVar && property.getter == null && !property.hasModifier(KtTokens.OPEN_KEYWORD)

    /**
     * Collects the immutable `val`s declared directly in [block], e.g. `gap` in `{ val gap = 8.dp; ... }`.
     *
     * @return Value expressions by name. A `var` and a value without initializer are left out.
     */
    internal fun collectFixedValues(block: KtBlockExpression): Map<String, KtExpression> = buildMap {
        for (property in block.statements.filterIsInstance<KtProperty>()) {
            if (!hasFixedValue(property)) continue
            put(property.name ?: continue, property.initializer ?: continue)
        }
    }

    /**
     * Reads the member name of a constant on the requested Kotlin owner.
     * Accepts qualified names and matching imports, including imported aliases.
     *
     * @param expression The constant, e.g. `Alignment.End`, or a name that stands for it.
     * @param owner Full name of the Kotlin object the constant belongs to.
     * @param declarations Named values visible at the call.
     * @return The member name, e.g. `End`, or `null` when the expression is no constant on [owner].
     */
    internal fun resolveConstantName(expression: KtExpression?, owner: String, declarations: Map<String, KtExpression>): String? {
        return when (val value = expression?.let { resolveValue(it, declarations) }) {
            // In Alignment.Bottom or Arrangement.Absolute.Left, match the full owner or a capitalized suffix.
            is KtDotQualifiedExpression -> {
                val receiver = value.receiverExpression.text
                val matchesOwner = receiver == owner ||
                    (receiver.firstOrNull()?.isUpperCase() == true && owner.endsWith(".$receiver"))
                if (!matchesOwner) return null
                (value.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            }
            is KtNameReferenceExpression -> {
                // A parameter or `var` that shares its name with an imported constant is not that constant.
                if (resolveSameFileDeclaration(value) != null) return null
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
        // Walk upward without allocating intermediate sequences, statement arrays, or declaration lists.
        var scope: PsiElement? = reference.parent
        while (scope != null) {
            if (scope is KtBlockExpression) {
                val match = findLatestInBlock(scope, name, reference)
                if (match != null) return match
            } else {
                var matchCount = 0
                var singleMatch: KtNamedDeclaration? = null
                forEachScopeDeclaration(scope) { declaration ->
                    forEachDeclaredName(declaration) { named ->
                        if (named.name == name) {
                            matchCount++
                            singleMatch = named
                        }
                    }
                }
                if (matchCount > 0) {
                    return if (matchCount == 1) singleMatch else null
                }
                if (scope is KtFile) return null
            }
            scope = scope.parent
        }
        return null
    }

    /**
     * Walks direct children of [block] via sibling pointers and returns the closest matching
     * declaration ending at or before [reference]'s start offset.
     */
    private fun findLatestInBlock(
        block: KtBlockExpression,
        name: String,
        reference: KtNameReferenceExpression
    ): KtNamedDeclaration? {
        var refOffset = -1
        var latestMatch: KtNamedDeclaration? = null
        var child: PsiElement? = block.firstChild
        while (child != null) {
            if (child is KtDeclaration) {
                forEachDeclaredName(child) { named ->
                    if (named.name == name) {
                        if (refOffset < 0) refOffset = reference.textRange.startOffset
                        if (child.textRange.endOffset <= refOffset) {
                            latestMatch = named
                        }
                    }
                }
            }
            child = child.nextSibling
        }
        return latestMatch
    }

    /**
     * Visits every declaration directly introduced by a non-block Kotlin [scope].
     */
    private inline fun forEachScopeDeclaration(
        scope: PsiElement,
        action: (KtDeclaration) -> Unit
    ) {
        when (scope) {
            is KtFunction -> for (param in scope.valueParameters) action(param)
            is KtForExpression -> {
                scope.loopParameter?.let { action(it) }
                scope.destructuringDeclaration?.let { action(it) }
            }
            is KtCatchClause -> scope.catchParameter?.let { action(it) }
            is KtClassBody -> {
                for (declaration in scope.declarations) action(declaration)
                val primaryParams = (scope.parent as? KtClass)?.primaryConstructorParameters
                if (primaryParams != null) {
                    for (param in primaryParams) action(param)
                }
            }
            is KtFile -> for (declaration in scope.declarations) action(declaration)
        }
    }

    /**
     * Unpacks a [declaration] into its visible named entries (including destructuring declarations).
     */
    private inline fun forEachDeclaredName(
        declaration: KtDeclaration,
        action: (KtNamedDeclaration) -> Unit
    ) {
        when (declaration) {
            is KtDestructuringDeclaration -> for (entry in declaration.entries) action(entry)
            is KtParameter -> {
                val destructuring = declaration.destructuringDeclaration
                if (destructuring != null) {
                    for (entry in destructuring.entries) action(entry)
                } else {
                    action(declaration)
                }
            }
            is KtNamedDeclaration -> action(declaration)
        }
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
     * Unwraps a lambda expression across parenthesized, labeled, annotated, or local `val` wrappers.
     */
    fun unwrapLambda(expr: KtExpression?): KtLambdaExpression? = when (expr) {
        is KtLambdaExpression -> expr
        is KtAnnotatedExpression -> unwrapLambda(expr.baseExpression)
        is KtLabeledExpression -> unwrapLambda(expr.baseExpression)
        is KtParenthesizedExpression -> unwrapLambda(expr.expression)
        is KtNameReferenceExpression -> {
            // Follow `val content: @Composable () -> Unit = { ... }` declared in the same scope.
            val initializer = resolveLocalValInitializer(expr)
            if (initializer != null && initializer !== expr) unwrapLambda(initializer) else null
        }
        else -> null
    }

    /**
     * Extracts a literal string value from an expression, resolving string templates
     * or single-variable local constant references. Returns null if the expression
     * is not a statically resolvable string literal.
     *
     * @param expr The expression to read.
     * @param declarations Named values visible at the call, used to follow a name one step.
     */
    fun extractStringLiteral(expr: KtExpression?, declarations: Map<String, KtExpression> = emptyMap()): String? {
        val unwrapped = expr?.let { resolveValue(it, declarations) } ?: return null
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
