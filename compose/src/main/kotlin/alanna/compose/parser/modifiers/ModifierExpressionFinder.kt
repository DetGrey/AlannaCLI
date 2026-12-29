package alanna.compose.parser.modifiers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.ModifierExpressionFinder.LAYOUT_NEUTRAL_MODIFIERS
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression

/**
 * Finds the modifier chain of a composable call and checks which parts of it can be read statically.
 *
 * It locates the `modifier` argument, follows local values and parameters, unrolls a chain such as
 * `Modifier.padding(8.dp).fillMaxWidth()` into single calls, and reports whether any part of the chain
 * is unreadable or only layout-neutral.
 */
internal object ModifierExpressionFinder {

    /**
     * Finds the modifier argument written on a composable, including supported positional forms.
     */
    internal fun findModifierExpression(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): KtExpression? {
        // 1. Explicit named argument: modifier = ...
        val named = PsiExpressionUtils.findArgumentExpression(call, "modifier")
        if (named != null) return resolveModifierExpression(named, localDeclarations) ?: named

        // 2. Positional argument starting with Modifier or matching local val
        for (arg in call.valueArguments) {
            val expr = arg.getArgumentExpression() ?: continue
            resolveModifierExpression(expr, localDeclarations)?.let { return it }
        }
        // Standard containers put modifier first, even when its expression cannot be inspected.
        return if (PsiExpressionUtils.extractIdentifierName(call) in STANDARD_CONTAINER_NAMES) {
            PsiExpressionUtils.findArgumentExpression(call, "modifier", 0)
        } else null
    }

    /**
     * Returns [expression] when it is a modifier chain, or the chain of the local value it names, e.g.
     * `rowStyle` after `val rowStyle = Modifier.padding(8.dp)`. Other expressions give `null`.
     */
    private fun resolveModifierExpression(expression: KtExpression, localDeclarations: Map<String, KtExpression>): KtExpression? {
        if (isModifierExpression(expression)) return expression
        val resolved = localDeclarations[PsiExpressionUtils.extractIdentifierName(expression)] ?: return null
        return if (isModifierExpression(resolved)) resolved else null
    }

    /** Standard container composables whose first parameter is typically the modifier. */
    private val STANDARD_CONTAINER_NAMES: Set<String> = setOf(
        "Box",
        "Row",
        "Column",
        "FlowRow",
        "FlowColumn",
        "LazyRow",
        "LazyColumn"
    )

    /**
     * Standard Jetpack Compose modifier extension methods that strictly affect interaction,
     * semantics, accessibility, or testing without altering layout geometry (size, padding) or visual style.
     */
    private val LAYOUT_NEUTRAL_MODIFIERS: Set<String> = setOf(
        "clickable",
        "combinedClickable",
        "toggleable",
        "triStateToggleable",
        "selectable",
        "selectableGroup",
        "focusable",
        "focusRequester",
        "onFocusChanged",
        "focusTarget",
        "pointerInput",
        "testTag",
        "semantics",
        "clearAndSetSemantics",
        "menuAnchor"
    )

    /**
     * Known modifiers whose effect is not read, because they move no other element and keep the measured
     * size, or because it depends on the device, such as the window insets.
     */
    private val RECOGNISED_MODIFIERS: Set<String> = setOf(
        // Styling and decoration
        "alpha",
        "zIndex",

        // Drawing, transforms and animation that move no other element and keep the measured size
        "graphicsLayer",
        "rotate",
        "scale",
        "drawBehind",
        "drawWithCache",
        "drawWithContent",
        "blur",
        "animateContentSize",

        // Scroll and container gestures
        "verticalScroll",
        "scrollable",

        // Official platform Window Insets padding and consumption
        "imePadding",
        "systemBarsPadding",
        "navigationBarsPadding",
        "statusBarsPadding",
        "captionBarPadding",
        "waterfallPadding",
        "displayCutoutPadding",
        "safeDrawingPadding",
        "safeGesturesPadding",
        "safeContentPadding",
        "systemGesturesPadding",
        "mandatorySystemGesturesPadding",
        "windowInsetsPadding",
        "consumeWindowInsets",
        "imeNestedScroll"
    )

    /**
     * Standard Jetpack Compose modifier extension methods used to identify modifier call chains.
     * Includes layout sizing/spacing, styling, and official platform/runtime modifiers
     * (window insets, scroll, and interaction) that are safe to acknowledge without invalidating layout.
     * Every modifier the parser reads is included.
     */
    private val KNOWN_MODIFIER_METHODS: Set<String> =
        ComposeModifierParser.READ_MODIFIERS + LAYOUT_NEUTRAL_MODIFIERS + RECOGNISED_MODIFIERS

    /**
     * Checks whether an expression looks like a modifier or modifier chain.
     */
    private fun isModifierExpression(expr: KtExpression): Boolean {
        // 1. Fast-path: Traverse to the root receiver and check naming convention (Modifier, modifier, boxModifier, etc.)
        var base: KtExpression = expr
        while (base is KtDotQualifiedExpression) {
            base = base.receiverExpression
        }
        val baseName = base.text.orEmpty()
        if (baseName.endsWith("modifier", ignoreCase = true)) {
            return true
        }

        // 2. Slow-path fallback: If base has an arbitrary identifier (e.g. 'm'), inspect chained method calls
        var current: KtExpression? = expr
        while (current is KtDotQualifiedExpression) {
            val selectorCall = PsiExpressionUtils.extractCallExpression(current.selectorExpression)
            val methodName = PsiExpressionUtils.extractIdentifierName(selectorCall)
            if (methodName != null && methodName in KNOWN_MODIFIER_METHODS) {
                return true
            }
            current = current.receiverExpression
        }

        return false
    }

    /**
     * Unpacks a branch expression by stripping parentheses and extracting the trailing expression
     * from a block, matching Kotlin expression semantics.
     *
     * @param expr The raw expression or block from an if or else branch.
     * @return The unwrapped result expression, or null if empty.
     */
    private fun unwrapBranchExpression(expr: KtExpression?): KtExpression? {
        val deparenthesized = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        if (deparenthesized is KtBlockExpression) {
            val lastStatement = deparenthesized.statements.lastOrNull() ?: return null
            return unwrapBranchExpression(lastStatement)
        }
        return deparenthesized
    }

    private fun isBaseModifierReference(expr: KtExpression): Boolean {
        if (expr is KtNameReferenceExpression) {
            return expr.getReferencedName() == "Modifier"
        }
        return expr is KtDotQualifiedExpression &&
            expr.selectorExpression is KtNameReferenceExpression &&
            expr.text == "androidx.compose.ui.Modifier"
    }

    /** Checks whether [expr] names a function parameter that receives the caller's modifier. */
    private fun isIncomingModifier(expr: KtExpression): Boolean {
        val isReference = expr is KtNameReferenceExpression ||
            (expr is KtDotQualifiedExpression && expr.selectorExpression is KtNameReferenceExpression)
        if (!isReference) return false
        val declaration = PsiExpressionUtils.resolveSameFileDeclaration(expr)
        return declaration is KtParameter && isModifierParameter(declaration)
    }

    /**
     * Recursively verifies that an expression consists solely of layout-neutral modifiers
     * (e.g. [LAYOUT_NEUTRAL_MODIFIERS] or base `Modifier`), ensuring it cannot affect
     * sizing constraints, padding, or visual properties in the IR.
     *
     * @param expression The expression to check.
     * @param locals Map of in-scope local variable declarations.
     * @param visited Mutable set of currently active AST expressions to prevent infinite recursion.
     * @return `true` if the expression is provably layout-neutral, `false` otherwise.
     */
    private fun isLayoutNeutralModifier(
        expression: KtExpression?,
        locals: Map<String, KtExpression>,
        visited: MutableSet<KtExpression>
    ): Boolean {
        if (expression == null || expression in visited) return false
        val unwrapped = unwrapBranchExpression(expression) ?: return false

        // Base Modifier or fully qualified androidx.compose.ui.Modifier receiver
        if (isBaseModifierReference(unwrapped)) return true

        // Function parameter forwarding an incoming modifier
        if (isIncomingModifier(unwrapped)) return true

        if (unwrapped != expression && unwrapped in visited) return false
        val addedExpr = visited.add(expression)
        val addedUnwrapped = visited.add(unwrapped)
        try {
            // Chained dot-qualified call (e.g. Modifier.clickable { })
            if (unwrapped is KtDotQualifiedExpression) {
                val call = PsiExpressionUtils.extractCallExpression(unwrapped.selectorExpression) ?: return false
                val name = PsiExpressionUtils.extractIdentifierName(call) ?: return false
                return when (name) {
                    "then" -> {
                        val other = PsiExpressionUtils.findArgumentExpression(call, "other", 0) ?: return false
                        isLayoutNeutralModifier(other, locals, visited) &&
                            isLayoutNeutralModifier(unwrapped.receiverExpression, locals, visited)
                    }
                    in LAYOUT_NEUTRAL_MODIFIERS -> {
                        isLayoutNeutralModifier(unwrapped.receiverExpression, locals, visited)
                    }
                    else -> false
                }
            }

            // Nested if-else expression (e.g. else if cascade)
            if (unwrapped is KtIfExpression) {
                val thenExpr = unwrapBranchExpression(unwrapped.then) ?: return false
                val elseExpr = unwrapBranchExpression(unwrapped.`else`) ?: return false
                return isLayoutNeutralModifier(thenExpr, locals, visited) &&
                    isLayoutNeutralModifier(elseExpr, locals, visited)
            }

            // Local variable reference resolving to a modifier expression
            val initializer = (unwrapped as? KtNameReferenceExpression)?.let { PsiExpressionUtils.findValue(it, locals) }
            return initializer != null && initializer != unwrapped && isLayoutNeutralModifier(initializer, locals, visited)
        } finally {
            if (addedUnwrapped) visited.remove(unwrapped)
            if (addedExpr) visited.remove(expression)
        }
    }

    /**
     * Checks whether a modifier chain contains code that could change the values we extracted.
     */
    internal fun hasUnreadableModifier(
        expression: KtExpression,
        locals: Map<String, KtExpression>,
        visited: MutableSet<KtExpression>,
        context: TransformContext?
    ): Boolean {
        if (expression in visited) return true
        val unwrapped = unwrapBranchExpression(expression) ?: expression
        if (isBaseModifierReference(unwrapped)) return false
        if (isIncomingModifier(unwrapped)) return false
        if (unwrapped != expression && unwrapped in visited) return true

        val addedExpr = visited.add(expression)
        val addedUnwrapped = visited.add(unwrapped)
        try {
            // If the expression is an if-else construct, check whether both branches are provably layout-neutral
            if (unwrapped is KtIfExpression) {
                val thenExpr = unwrapBranchExpression(unwrapped.then)
                val elseExpr = unwrapBranchExpression(unwrapped.`else`)
                return !(thenExpr != null && elseExpr != null &&
                    isLayoutNeutralModifier(thenExpr, locals, visited) &&
                    isLayoutNeutralModifier(elseExpr, locals, visited))
            }

            if (unwrapped is KtDotQualifiedExpression) {
                val call = PsiExpressionUtils.extractCallExpression(unwrapped.selectorExpression) ?: return true
                val name = PsiExpressionUtils.extractIdentifierName(call)
                if (name == "then") {
                    val other = PsiExpressionUtils.findArgumentExpression(call, "other", 0) ?: return true
                    if (hasUnreadableModifier(other, locals, visited, context)) return true
                } else if (name !in KNOWN_MODIFIER_METHODS &&
                    !isNeutralProjectExtension(call, name, context) &&
                    resolveDrawBehindCall(call, name, context) == null
                ) {
                    return true
                }
                return hasUnreadableModifier(unwrapped.receiverExpression, locals, visited, context)
            }
            val initializer = (unwrapped as? KtNameReferenceExpression)?.let { PsiExpressionUtils.findValue(it, locals) }
            return initializer == null || initializer == unwrapped ||
                hasUnreadableModifier(initializer, locals, visited, context)
        } finally {
            if (addedUnwrapped) visited.remove(unwrapped)
            if (addedExpr) visited.remove(expression)
        }
    }

    /** Checks whether a project extension returns its receiver with a known Compose interaction modifier. */
    private fun isNeutralProjectExtension(call: KtCallExpression, name: String?, context: TransformContext?): Boolean {
        val extension = resolveVerifiedModifierExtension(call, name, context) ?: return false
        val body = extension.bodyExpression ?: return false
        val operation = unwrapReceiverCall(body) ?: return false
        val operationName = PsiExpressionUtils.extractIdentifierName(operation) ?: return false
        if (operationName !in LAYOUT_NEUTRAL_MODIFIERS) return false
        return hasComposeImport(extension.containingKtFile, operationName, "androidx.compose.")
    }

    /**
     * Extracts image leaves for every `drawImage(...)` call inside a direct `drawBehind { ... }`
     * modifier or a resolved project `Modifier` extension that returns `drawBehind { ... }`.
     */
    internal fun extractDrawnBackdropImages(
        call: KtCallExpression,
        name: String,
        context: TransformContext?
    ): List<LeafNode> {
        val drawBehindCall = resolveDrawBehindCall(call, name, context) ?: return emptyList()
        val lambdaBody = PsiExpressionUtils.findLambda(drawBehindCall, "onDraw")?.bodyExpression ?: return emptyList()
        val drawImageCount = PsiTreeUtil.findChildrenOfType(lambdaBody, KtCallExpression::class.java)
            .count { PsiExpressionUtils.extractIdentifierName(it) == "drawImage" }
        if (drawImageCount == 0) return emptyList()
        val location = context?.locateInFile(call)
        val unknownSize = IrValue.Unknown(DRAW_BEHIND_SIZE_REASON)
        return List(drawImageCount) {
            LeafNode(
                kind = LeafKind.IMAGE,
                sourceLocation = location,
                constraints = SizingConstraints(horizontal = unknownSize, vertical = unknownSize),
                isFreeDrawing = true
            )
        }
    }

    /**
     * Returns the underlying `drawBehind` call for either a direct `drawBehind` modifier or a
     * verified project `Modifier` extension that returns a Compose `drawBehind` call.
     */
    private fun resolveDrawBehindCall(
        call: KtCallExpression,
        name: String?,
        context: TransformContext?
    ): KtCallExpression? {
        if (name == null) return null
        if (name == DRAW_BEHIND_NAME) return call
        val extension = resolveVerifiedModifierExtension(call, name, context) ?: return null
        val returned = findReturnedModifierExpression(extension) ?: return null
        val returnedCall = unwrapReceiverCall(returned) ?: return null
        if (PsiExpressionUtils.extractIdentifierName(returnedCall) != DRAW_BEHIND_NAME) return null
        return if (hasComposeImport(extension.containingKtFile, DRAW_BEHIND_NAME, "androidx.compose.ui.draw")) {
            returnedCall
        } else null
    }

    /** Resolves a project `Modifier` extension declared for [call] and verifies its `Modifier` receiver. */
    private fun resolveVerifiedModifierExtension(
        call: KtCallExpression,
        name: String?,
        context: TransformContext?
    ): KtNamedFunction? {
        if (name == null || context == null) return null
        val caller = context.parsedFile ?: return null
        if (call.containingKtFile !== caller.ktFile) return null
        val extension = context.externalLookupSession?.resolveModifierExtension(name, caller) ?: return null
        val receiver = extension.receiverTypeReference?.text
        val isModifierReceiver = receiver == "androidx.compose.ui.Modifier" ||
            (receiver == "Modifier" && extension.containingKtFile.importDirectives.any {
                it.importedFqName?.asString() == "androidx.compose.ui.Modifier"
            })
        return if (isModifierReceiver) extension else null
    }

    /**
     * Extracts the single returned expression of a `Modifier` extension, supporting both expression
     * bodies (`= drawBehind { ... }`) and block bodies with one `return` statement.
     */
    private fun findReturnedModifierExpression(extension: KtNamedFunction): KtExpression? {
        val block = extension.bodyBlockExpression ?: return extension.bodyExpression
        val returns = PsiTreeUtil.findChildrenOfType(block, KtReturnExpression::class.java)
            .filter { it.getLabelName() == null }
        return returns.singleOrNull()?.returnedExpression
    }

    private fun unwrapReceiverCall(expr: KtExpression): KtCallExpression? = when (expr) {
        is KtCallExpression -> expr
        is KtDotQualifiedExpression if (expr.receiverExpression is KtThisExpression ||
                expr.receiverExpression.text == "Modifier") -> expr.selectorExpression as? KtCallExpression
        else -> null
    }

    private fun hasComposeImport(file: KtFile, symbolName: String, packagePrefix: String): Boolean =
        file.importDirectives.any { directive ->
            val importPath = directive.importPath ?: return@any false
            val fqName = importPath.fqName.asString()
            if (!fqName.startsWith(packagePrefix)) return@any false
            if (importPath.isAllUnder) true
            else directive.aliasName == null && importPath.fqName.shortName().asString() == symbolName
        }

    private const val DRAW_BEHIND_NAME: String = "drawBehind"
    private const val DRAW_BEHIND_SIZE_REASON: String = "Size is computed inside drawBehind"

    /**
     * Checks whether a function parameter serves as an incoming Jetpack Compose modifier receiver.
     */
    private fun isModifierParameter(parameter: KtParameter): Boolean {
        val type = parameter.typeReference?.text
        if (type != null && type in setOf("Modifier", "androidx.compose.ui.Modifier")) {
            return true
        }
        val defaultValue = parameter.defaultValue?.text
        if (defaultValue != null && defaultValue in setOf("Modifier", "androidx.compose.ui.Modifier")) {
            return true
        }
        val name = parameter.name.orEmpty()
        return name.endsWith("modifier", ignoreCase = true)
    }

    /**
     * Reads modifier calls in chain order and follows supported modifier variables and `then` arguments.
     */
    internal fun unrollModifierCalls(
        expr: KtExpression,
        localDeclarations: Map<String, KtExpression>,
        activeChains: MutableSet<KtExpression> = mutableSetOf()
    ): List<KtCallExpression> {
        if (!activeChains.add(expr)) return emptyList()
        val calls = mutableListOf<KtCallExpression>()
        var current: KtExpression? = expr
        val visitedNames = mutableSetOf<String>()

        while (current != null) {
            if (current is KtDotQualifiedExpression) {
                val selector = current.selectorExpression
                val call = PsiExpressionUtils.extractCallExpression(selector)
                if (call != null && PsiExpressionUtils.extractIdentifierName(call) == "then") {
                    val other = PsiExpressionUtils.findArgumentExpression(call, "other", positionalIndex = 0)
                    if (other != null) {
                        // Keep the order of backgrounds and weights added through then(Modifier...).
                        val nestedCalls = unrollModifierCalls(other, localDeclarations, activeChains)
                        calls.addAll(nestedCalls.asReversed())
                    }
                } else if (call != null) {
                    calls.add(call)
                }
                current = current.receiverExpression
            } else {
                val name = PsiExpressionUtils.extractIdentifierName(current)
                if (name != null && name !in visitedNames && localDeclarations.containsKey(name)) {
                    visitedNames.add(name)
                    current = localDeclarations[name]
                } else {
                    break
                }
            }
        }
        activeChains.remove(expr)
        return calls.asReversed()
    }
}
