package alanna.compose.parser

import alanna.compose.parser.ComposeModifierParser.LAYOUT_NEUTRAL_MODIFIERS
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.GradientOrientation
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtThisExpression

/**
 * Parser for Jetpack Compose modifier chains (`Modifier.*`).
 *
 * Traverses nested `KtDotQualifiedExpression` and `KtCallExpression` AST nodes from left to right,
 * extracting padding (with additive accumulation), dimensional constraints (size, width, height, fill, weight),
 * visual styling (background, border, corner radius / clip), and detecting code-smells (hardcoded offsets jf. FR-07).
 */
object ComposeModifierParser {

    /**
     * Parses the modifier chain from the given composable [call], if present.
     */
    fun parse(call: KtCallExpression): ModifierValues {
        val modifierExpr = findModifierExpression(call) ?: return ModifierValues()
        return parseExpression(modifierExpr)
    }

    /**
     * Parses a modifier expression (e.g. `Modifier.padding(16.dp).fillMaxWidth()`).
     */
    fun parse(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): ModifierValues {
        val modifierExpr = findModifierExpression(call, localDeclarations)
        return parseExpression(modifierExpr, localDeclarations, themeTokens)
    }

    /**
     * Parses a modifier expression chain directly.
     */
    fun parseExpression(
        modifierExpr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): ModifierValues = parseExpression(modifierExpr, localDeclarations, themeTokens, null)

    /** Parses a composable's modifier using the active project's source lookup, when available. */
    internal fun parse(call: KtCallExpression, context: TransformContext): ModifierValues {
        val declarations = context.effectiveDeclarations
        return parseExpression(findModifierExpression(call, declarations), declarations, context.themeTokens, context)
    }

    /** Reads built-in operations and preserves constraints through verified neutral extensions. */
    private fun parseExpression(
        modifierExpr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        themeTokens: ThemeTokensMap,
        context: TransformContext?
    ): ModifierValues {
        if (modifierExpr == null) return ModifierValues()

        val calls = unrollModifierCalls(modifierExpr, localDeclarations)
        var hasPaddingCall = false
        var accumulatedPadding = PaddingValues()
        var horizontalSizing: IrValue<SizingRule>? = null
        var verticalSizing: IrValue<SizingRule>? = null
        var weight: LayoutWeight? = null
        var background: IrValue<BackgroundStyle>? = null
        var cornerRadius: IrValue<CornerRadius>? = null
        var border: IrValue<BorderStroke>? = null
        var elevation: IrValue<Float>? = null
        var aspectRatio: IrValue<Float>? = null
        var offset: IrValue<LayoutOffset>? = null
        var hasSelfAlignment = false
        var clipsContent = false
        var minimumInteractiveSizeDp: IrValue<Float> = IrValue.Absent
        var hasHorizontalScroll = false
        var matchHeightConstraintsFirst = false

        for (call in calls) {
            val name = PsiExpressionUtils.extractIdentifierName(call) ?: continue
            when (name) {
                "padding" -> {
                    hasPaddingCall = true
                    accumulatedPadding += parsePadding(call, localDeclarations, themeTokens.dimensions)
                }
                "size" -> {
                    val (w, h) = parseSize(call, localDeclarations)
                    if (w != null) horizontalSizing = IrValue.Known(w)
                    if (h != null) verticalSizing = IrValue.Known(h)
                }
                "width" -> {
                    val w = parseSingleDimension(call, "width", localDeclarations)
                    if (w != null) horizontalSizing = IrValue.Known(w)
                }
                "height" -> {
                    val h = parseSingleDimension(call, "height", localDeclarations)
                    if (h != null) verticalSizing = IrValue.Known(h)
                }
                "heightIn" -> {
                    if (verticalSizing == null) verticalSizing = IrValue.Unknown("Height depends on heightIn bounds")
                }
                "fillMaxWidth" -> {
                    val fraction = parseFraction(call)
                    horizontalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
                }
                "fillMaxHeight" -> {
                    val fraction = parseFraction(call)
                    verticalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
                }
                "fillMaxSize" -> {
                    val fraction = parseFraction(call)
                    horizontalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
                    verticalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
                }
                "horizontalScroll" -> hasHorizontalScroll = true
                "minimumInteractiveComponentSize" -> minimumInteractiveSizeDp =
                    IrValue.Unknown("Minimum interactive size depends on Material composition locals")
                "weight" -> {
                    if (weight == null) weight = parseWeight(call)
                }
                "wrapContentWidth" -> {
                    horizontalSizing = parseWrappingWidth(call)
                }
                "wrapContentHeight" -> {
                    verticalSizing = IrValue.Known(SizingRule.HUG)
                }
                "wrapContentSize" -> {
                    horizontalSizing = parseWrappingWidth(call)
                    verticalSizing = IrValue.Known(SizingRule.HUG)
                }
                "background" -> {
                    val (bg, shapeRadius) = parseBackground(call, themeTokens, localDeclarations)
                    background = if (background == null) bg else IrValue.Unknown("Multiple background paints")
                    if (shapeRadius != null) cornerRadius = shapeRadius
                }
                "border" -> {
                    val (b, shapeRadius) = parseBorder(call, themeTokens, localDeclarations)
                    border = b
                    if (shapeRadius != null) cornerRadius = shapeRadius
                }
                "clipToBounds" -> clipsContent = true
                "clip" -> {
                    val clipRadius = parseClip(call, themeTokens)
                    cornerRadius = clipRadius
                }
                "shadow" -> {
                    val value = PsiExpressionUtils.findArgumentExpression(call, "elevation", 0)
                    elevation = ComposeValueParser.extractDp(value, localDeclarations)
                }
                "offset", "absoluteOffset" -> {
                    offset = mergeOffset(offset, parseOffset(call, localDeclarations))
                }
                "align" -> {
                    hasSelfAlignment = true
                }
                "aspectRatio" -> {
                    val ratioExpr = PsiExpressionUtils.findArgumentExpression(call, "ratio", 0)
                    val ratioSource = PsiExpressionUtils.resolveLocalValInitializer(ratioExpr) ?: ratioExpr
                    val ratio = ComposeValueParser.extractFloat(ratioSource, localDeclarations)
                    aspectRatio = if (ratio != null && ratio.isFinite() && ratio > 0f) {
                        IrValue.Known(ratio)
                    } else {
                        IrValue.Unknown("Aspect ratio could not be read")
                    }

                    val matchHeightExpr = PsiExpressionUtils.findArgumentExpression(call, "matchHeightConstraintsFirst", 1)
                    val matchHeightConstant = matchHeightExpr?.let { PsiExpressionUtils.resolveLocalValInitializer(it) ?: it } as? KtConstantExpression
                    matchHeightConstraintsFirst = matchHeightConstant?.text?.toBooleanStrictOrNull() ?: false
                }
                else -> {
                    // Non-layout modifiers (e.g. clickable, testTag) are safely ignored
                }
            }
        }

        // Statically derive missing fixed dimension if aspectRatio and one fixed literal dimension are known
        val knownRatio = aspectRatio?.knownValue()
        if (knownRatio != null && knownRatio > 0f) {
            val hFixedDp = horizontalSizing.fixedLiteralDp
            val vFixedDp = verticalSizing.fixedLiteralDp

            fun deriveHeight() {
                if (hFixedDp != null && (verticalSizing == null || verticalSizing == IrValue.Absent)) {
                    verticalSizing = IrValue.Known(SizingRule.FIXED(hFixedDp / knownRatio))
                }
            }
            fun deriveWidth() {
                if (vFixedDp != null && (horizontalSizing == null || horizontalSizing == IrValue.Absent)) {
                    horizontalSizing = IrValue.Known(SizingRule.FIXED(vFixedDp * knownRatio))
                }
            }

            if (!matchHeightConstraintsFirst) {
                deriveHeight()
                deriveWidth()
            } else {
                deriveWidth()
                deriveHeight()
            }
        }

        val unreadable = if (hasUnreadableModifier(modifierExpr, localDeclarations, mutableSetOf(), context)) {
            IrValue.Unknown("Modifier chain could not be fully read")
        } else null
        return ModifierValues(
            // Only a visible padding call can justify adding a synthetic padding wrapper.
            padding = if (unreadable != null && hasPaddingCall) {
                accumulatedPadding + unknownPadding("Modifier padding is incomplete")
            } else accumulatedPadding,
            horizontalSizing = unreadable ?: horizontalSizing,
            verticalSizing = unreadable ?: verticalSizing,
            background = background,
            cornerRadius = cornerRadius,
            border = border,
            elevationDp = elevation,
            weight = weight,
            aspectRatio = aspectRatio,
            offset = offset,
            hasSelfAlignment = hasSelfAlignment,
            hasHorizontalScroll = hasHorizontalScroll,
            minimumInteractiveSizeDp = minimumInteractiveSizeDp,
            clipsContent = clipsContent,
            unreadableChain = unreadable
        )
    }

    /**
     * Finds the modifier argument written on a composable, including supported positional forms.
     */
    private fun findModifierExpression(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): KtExpression? {
        // 1. Explicit named argument: modifier = ...
        val named = PsiExpressionUtils.findArgumentExpression(call, "modifier")
        if (named != null) {
            if (isModifierExpression(named)) return named
            val name = PsiExpressionUtils.extractIdentifierName(named)
            if (name != null && localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                if (resolved != null && isModifierExpression(resolved)) {
                    return resolved
                }
            }
            return named
        }

        // 2. Positional argument starting with Modifier or matching local val
        for (arg in call.valueArguments) {
            val expr = arg.getArgumentExpression() ?: continue
            if (isModifierExpression(expr)) {
                return expr
            }
            val name = PsiExpressionUtils.extractIdentifierName(expr)
            if (name != null && localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                if (resolved != null && isModifierExpression(resolved)) {
                    return resolved
                }
            }
        }
        // Standard containers put modifier first, even when its expression cannot be inspected.
        return if (PsiExpressionUtils.extractIdentifierName(call) in STANDARD_CONTAINER_NAMES) {
            PsiExpressionUtils.findArgumentExpression(call, "modifier", 0)
        } else null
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
     * Standard Jetpack Compose modifier extension methods used to identify modifier call chains.
     * Includes layout sizing/spacing, styling, and official platform/runtime modifiers
     * (window insets, scroll, and interaction) that are safe to acknowledge without invalidating layout.
     */
    private val KNOWN_MODIFIER_METHODS: Set<String> = setOf(
        // Sizing and alignment constraints (FR-07)
        "padding",
        "size",
        "width",
        "height",
        "heightIn",
        "fillMaxWidth",
        "fillMaxHeight",
        "fillMaxSize",
        "weight",
        "wrapContentWidth",
        "wrapContentHeight",
        "wrapContentSize",
        "aspectRatio",
        "align",

        // Styling and decoration
        "background",
        "border",
        "clip",
        "clipToBounds",
        "offset",
        "absoluteOffset",
        "shadow",
        "alpha",
        "zIndex",

        // Scroll and container gestures
        "verticalScroll",
        "minimumInteractiveComponentSize",
        "horizontalScroll",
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
        "imeNestedScroll",

        // Interaction, accessibility, and testing
        "clickable",
        "combinedClickable",
        "toggleable",
        "triStateToggleable",
        "selectable",
        "selectableGroup",
        "focusable",
        "focusRequester",
        "focusTarget",
        "pointerInput",
        "testTag",
        "semantics",
        "clearAndSetSemantics"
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
        "focusTarget",
        "pointerInput",
        "testTag",
        "semantics",
        "clearAndSetSemantics"
    )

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

    private fun isReferenceCandidate(expr: KtExpression): Boolean =
        expr is KtNameReferenceExpression ||
            (expr is KtDotQualifiedExpression && expr.selectorExpression is KtNameReferenceExpression)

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
        if (isReferenceCandidate(unwrapped)) {
            val declaration = PsiExpressionUtils.resolveSameFileDeclaration(unwrapped)
            if (declaration is KtParameter && isModifierParameter(declaration)) return true
        }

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
            val refName = (unwrapped as? KtNameReferenceExpression)?.getReferencedName()
            val initializer = (if (refName != null) locals[refName] else null)
                ?: PsiExpressionUtils.resolveLocalValInitializer(unwrapped)
            return initializer != null && initializer != unwrapped && isLayoutNeutralModifier(initializer, locals, visited)
        } finally {
            if (addedUnwrapped) visited.remove(unwrapped)
            if (addedExpr) visited.remove(expression)
        }
    }

    /**
     * Checks whether a modifier chain contains code that could change the values we extracted.
     */
    private fun hasUnreadableModifier(
        expression: KtExpression,
        locals: Map<String, KtExpression>,
        visited: MutableSet<KtExpression>,
        context: TransformContext?
    ): Boolean {
        if (expression in visited) return true
        val unwrapped = unwrapBranchExpression(expression) ?: expression
        if (isBaseModifierReference(unwrapped)) return false
        if (isReferenceCandidate(unwrapped)) {
            val declaration = PsiExpressionUtils.resolveSameFileDeclaration(unwrapped)
            if (declaration is KtParameter && isModifierParameter(declaration)) return false
        }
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
                } else if (name !in KNOWN_MODIFIER_METHODS && !isNeutralProjectExtension(call, name, context)) {
                    return true
                }
                return hasUnreadableModifier(unwrapped.receiverExpression, locals, visited, context)
            }
            val refName = (unwrapped as? KtNameReferenceExpression)?.getReferencedName()
            val initializer = (if (refName != null) locals[refName] else null)
                ?: PsiExpressionUtils.resolveLocalValInitializer(unwrapped)
            return initializer == null || initializer == unwrapped ||
                hasUnreadableModifier(initializer, locals, visited, context)
        } finally {
            if (addedUnwrapped) visited.remove(unwrapped)
            if (addedExpr) visited.remove(expression)
        }
    }

    /** Checks whether a project extension returns its receiver with a known Compose interaction modifier. */
    private fun isNeutralProjectExtension(call: KtCallExpression, name: String?, context: TransformContext?): Boolean {
        if (name == null || context == null) return false
        val caller = context.parsedFile ?: return false
        if (call.containingKtFile !== caller.ktFile) return false
        val extension = context.externalLookupSession?.resolveModifierExtension(name, caller) ?: return false
        val file = extension.containingKtFile
        val receiver = extension.receiverTypeReference?.text
        if (receiver != "androidx.compose.ui.Modifier" &&
            (receiver != "Modifier" || file.importDirectives.none { it.importedFqName?.asString() == "androidx.compose.ui.Modifier" })
        ) return false
        val body = extension.bodyExpression ?: return false
        val operation = when (body) {
            is KtCallExpression -> body
            is KtDotQualifiedExpression if body.receiverExpression is KtThisExpression ->
                body.selectorExpression as? KtCallExpression
            else -> null
        } ?: return false
        val operationName = PsiExpressionUtils.extractIdentifierName(operation) ?: return false
        if (operationName !in LAYOUT_NEUTRAL_MODIFIERS) return false
        return file.importDirectives.any { directive ->
            val imported = directive.importedFqName ?: return@any false
            directive.aliasName == null && imported.shortName().asString() == operationName &&
                imported.asString().startsWith("androidx.compose.")
        }
    }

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
    private fun unrollModifierCalls(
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

    /** Marks a wrapping modifier that can remove the finite horizontal constraint. */
    private fun parseWrappingWidth(call: KtCallExpression): IrValue<SizingRule> {
        val unbounded = PsiExpressionUtils.findArgumentExpression(call, "unbounded", 1) ?: return IrValue.Known(SizingRule.HUG)
        if (unbounded.text == "false") return IrValue.Known(SizingRule.HUG)
        return IrValue.Unknown("Wrapping modifier can allow unbounded width")
    }
    /**
     * Parses padding directly from a KtCallExpression (e.g. contentPadding = PaddingValues(...)).
     */
    fun parsePadding(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        dimensionTokens: Map<String, Float> = emptyMap()
    ): PaddingValues = parsePadding(call, localDeclarations, dimensionTokens, emptySet())

    /**
     * Reads all, symmetric, or per-edge padding and keeps tokens on the edges they affect.
     */
    private fun parsePadding(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>,
        dimensionTokens: Map<String, Float>,
        visited: Set<KtCallExpression>
    ): PaddingValues {
        if (call in visited) return unknownPadding("Padding refers to itself")
        val all = PsiExpressionUtils.findArgumentExpression(call, "all")
        val argument = call.valueArguments.singleOrNull()
        val uniform = all ?: argument?.takeIf { PsiExpressionUtils.extractArgumentName(it) == null }?.getArgumentExpression()
        if (uniform != null) {
            val bound = (uniform as? KtNameReferenceExpression)?.getReferencedName()?.let(localDeclarations::get)
            val source = bound ?: PsiExpressionUtils.resolveLocalValInitializer(uniform) ?: uniform
            val constructor = PsiExpressionUtils.extractCallExpression(source)
            if (constructor != null && PsiExpressionUtils.extractIdentifierName(constructor) == "PaddingValues") {
                return parsePadding(constructor, localDeclarations, dimensionTokens, visited + call)
            }
            val value = parsePaddingDimension(source, localDeclarations, dimensionTokens)
            return PaddingEdge.entries.fold(PaddingValues()) { padding, edge ->
                padding.withContribution(edge, value)
            }
        }

        // Two positional arguments use horizontal and vertical padding.
        val symmetric = listOf("horizontal", "vertical").any { PsiExpressionUtils.findArgument(call, it) != null } ||
            (call.valueArguments.size == 2 && call.valueArguments.all { PsiExpressionUtils.extractArgumentName(it) == null })
        if (symmetric) {
            val horizontal = parsePaddingDimension(PsiExpressionUtils.findArgumentExpression(call, "horizontal", 0), localDeclarations, dimensionTokens)
            val vertical = parsePaddingDimension(PsiExpressionUtils.findArgumentExpression(call, "vertical", 1), localDeclarations, dimensionTokens)
            return PaddingValues()
                .withContribution(PaddingEdge.START, horizontal)
                .withContribution(PaddingEdge.END, horizontal)
                .withContribution(PaddingEdge.TOP, vertical)
                .withContribution(PaddingEdge.BOTTOM, vertical)
        }

        // The per-edge overload lists start, top, end, and bottom in that order.
        val edges = listOf(PaddingEdge.START, PaddingEdge.TOP, PaddingEdge.END, PaddingEdge.BOTTOM)
        return edges.foldIndexed(PaddingValues()) { index, padding, edge ->
            val expression = PsiExpressionUtils.findArgumentExpression(call, edge.name.lowercase(), index)
            padding.withContribution(edge, parsePaddingDimension(expression, localDeclarations, dimensionTokens))
        }
    }

    /**
     * Resolves a single padding edge dimension expression, rejecting unbound runtime parameters
     * (such as `Scaffold`'s `innerPadding`) while allowing parameters bound at an inlined call site.
     *
     * @param expr Padding edge argument expression, or `null` when omitted.
     * @param locals Effective local `val` and bound parameter declarations in scope.
     * @param dimensionTokens Resolved dimensions from the source theme.
     * @return [IrValue.Absent] if omitted, [IrValue.Known] when a valid non-negative dimension resolves, or [IrValue.Unknown].
     */
    private fun parsePaddingDimension(
        expr: KtExpression?,
        locals: Map<String, KtExpression>,
        dimensionTokens: Map<String, Float>
    ): IrValue<DimensionValue> {
        if (expr == null) return IrValue.Absent
        // Reject unbound runtime parameters (e.g. Scaffold innerPadding), but allow parameters bound at inlined call sites.
        val paramName = (expr as? KtNameReferenceExpression)?.getReferencedName()
        if (PsiExpressionUtils.resolveSameFileDeclaration(expr) is KtParameter && (paramName == null || paramName !in locals)) {
            return IrValue.Unknown("Padding comes from a runtime parameter")
        }
        return ComposeValueParser.extractDimension(expr, locals, dimensionTokens)
            ?.takeUnless { it is DimensionValue.Literal && it.dp < 0f }
            .knownOrUnknown("Padding value could not be read")
    }

    private fun unknownPadding(reason: String): PaddingValues =
        PaddingValues(contributions = PaddingEdge.entries.associateWith { listOf(IrValue.Unknown(reason)) })

    /**
     * Reads the horizontal and vertical rules written on a size modifier.
     */
    private fun parseSize(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Pair<SizingRule?, SizingRule?> {
        val wExpr = PsiExpressionUtils.findArgumentExpression(call, "width", positionalIndex = 0)
        val hExpr = PsiExpressionUtils.findArgumentExpression(call, "height", positionalIndex = 1)
        if (wExpr != null && hExpr != null && (call.valueArguments.size == 2 || PsiExpressionUtils.findArgument(call, "width") != null)) {
            val w = parseSizingRule(wExpr, localDeclarations)
            val h = parseSizingRule(hExpr, localDeclarations)
            return Pair(w, h)
        }

        val sExpr = PsiExpressionUtils.findArgumentExpression(call, "size", positionalIndex = 0)
        if (sExpr != null) {
            val rule = parseSizingRule(sExpr, localDeclarations)
            return Pair(rule, rule)
        }

        return Pair(null, null)
    }

    private fun parseSingleDimension(
        call: KtCallExpression,
        paramName: String,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): SizingRule? {
        val expr = PsiExpressionUtils.findArgumentExpression(call, paramName, positionalIndex = 0) ?: return null
        if (paramName == "height" && KtPsiUtil.deparenthesize(expr) is KtIfExpression) {
            return parseConditionalHeight(expr, localDeclarations)
        }
        return parseSizingRule(expr, localDeclarations)
    }

    private fun parseSizingRule(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): SizingRule {
        val dimension = ComposeValueParser.extractDimension(expr, localDeclarations)
        val measure = if (dimension != null && (dimension !is DimensionValue.Literal || dimension.dp >= 0f)) {
            IrValue.Known(dimension)
        } else {
            IrValue.Unknown("Fixed measure could not be read")
        }
        return SizingRule.FIXED(measure)
    }

    /** Reads `.height(if (compact) 24.dp else 28.dp)` using the reachable branches. */
    private fun parseConditionalHeight(expr: KtExpression, localDeclarations: Map<String, KtExpression>): SizingRule {
        val dimensions = ComposeValueParser.resolveConditionalValues(expr, localDeclarations) { leaf ->
            val dimension = ComposeValueParser.extractDimension(leaf, localDeclarations)
            if (dimension is DimensionValue.Literal && dimension.dp < 0f) null else dimension
        }.distinct()
        val dimension = dimensions.singleOrNull()
        if (dimension != null) return SizingRule.FIXED(IrValue.Known(dimension))

        val candidates = buildSet {
            for (alternative in dimensions) {
                val value = alternative.valueDp.knownValue() ?: return SizingRule.FIXED(
                    IrValue.Unknown("Conditional fixed measure could not be fully resolved")
                )
                add(value)
            }
        }
        return SizingRule.FIXED(IrValue.Unknown("Fixed measure depends on a condition or could not be read"), candidates)
    }

    private fun parseFraction(call: KtCallExpression): IrValue<Float> {
        val argument = PsiExpressionUtils.findArgument(call, "fraction", positionalIndex = 0)
            ?: return IrValue.Known(1f)
        val fraction = ComposeValueParser.extractFloat(PsiExpressionUtils.resolveLocalValInitializer(argument.getArgumentExpression()))
        return if (fraction != null && fraction in 0f..1f) {
            IrValue.Known(fraction)
        } else {
            IrValue.Unknown("Fill fraction could not be read")
        }
    }

    /**
     * Reads `Modifier.weight`, including the default fill flag and any values that cannot be read.
     */
    private fun parseWeight(call: KtCallExpression): LayoutWeight {
        val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "weight", positionalIndex = 0)
        val rawWeight = ComposeValueParser.extractFloat(PsiExpressionUtils.resolveLocalValInitializer(valueExpr))
        val value = if (rawWeight != null && rawWeight.isFinite() && rawWeight > 0f) {
            IrValue.Known(rawWeight)
        } else {
            IrValue.Unknown()
        }

        // A missing fill argument means true. A supplied argument we cannot read stays unknown.
        val fillArg = PsiExpressionUtils.findArgument(call, "fill", positionalIndex = 1)
        val fill = if (fillArg == null) {
            true
        } else {
            val literal = PsiExpressionUtils.resolveLocalValInitializer(fillArg.getArgumentExpression()) as? KtConstantExpression
            literal?.text?.toBooleanStrictOrNull()
        }
        return LayoutWeight(value, fill.knownOrUnknown())
    }

    /**
     * Reads a modifier's paint and the corner radius supplied by its optional shape.
     */
    private fun parseBackground(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Pair<IrValue<BackgroundStyle>, IrValue<CornerRadius>?> {
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 0)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)

        val brush = PsiExpressionUtils.findArgumentExpression(call, "brush") ?: colorExpr
        val gradient = parseLinearGradient(brush, themeTokens, localDeclarations)
        val bg = gradient ?: if (PsiExpressionUtils.findArgument(call, "brush") != null) {
            IrValue.Unknown("Brush background is unsupported")
        } else {
            val original = extractBackgroundPaint(colorExpr, localDeclarations)
            // A colour parameter, e.g. `.background(iconBackground)` in a cell called with
            // `iconBackground = AppColors.Blue`, is read from its call-site argument.
            val paintExpr = boundArgument(colorExpr, localDeclarations) ?: colorExpr
            if (original is IrValue.Known || paintExpr !is KtDotQualifiedExpression) original
            else {
                val known = ComposeValueParser.extractVisualColor(paintExpr, themeTokens, localDeclarations).knownValue()
                if (known?.hexValue?.knownValue() == null) original else IrValue.Known(BackgroundStyle.Solid(known))
            }
        }
        val shapeRadius = shapeExpr?.let {
            ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations).knownOrUnknown("Shape could not be read")
        }
        return Pair(bg, shapeRadius)
    }

    /**
     * Returns the call-site argument bound to a parameter name, e.g. `AppColors.Blue` for
     * `iconBackground` in a component called with `iconBackground = AppColors.Blue`.
     *
     * @param expression Expression that may name a parameter.
     * @param localDeclarations Parameters bound to call-site arguments and local `val`s.
     * @return The bound argument, or `null` when [expression] is not a bound parameter.
     */
    private fun boundArgument(expression: KtExpression?, localDeclarations: Map<String, KtExpression>): KtExpression? {
        val reference = expression?.let(KtPsiUtil::deparenthesize) as? KtNameReferenceExpression ?: return null
        if (PsiExpressionUtils.resolveSameFileDeclaration(reference) !is KtParameter) return null
        val bound = localDeclarations[reference.getReferencedName()]?.takeIf { it != reference } ?: return null
        return KtPsiUtil.deparenthesize(bound) ?: bound
    }

    /**
     * Reads a vertical or horizontal Compose gradient with a written list of colours, e.g.
     * `Brush.verticalGradient(listOf(Color.Black, Color.White))`. A gradient with its own stops or
     * start and end positions is left unknown.
     *
     * @param expression The `brush` argument, or the first argument of `background(...)`.
     * @param themeTokens Theme colours used to read named colours.
     * @param locals In-scope local `val`s and parameters bound to call-site arguments.
     * @return The gradient, an unknown value when it cannot be read, or `null` when [expression] is no
     *   vertical or horizontal `Brush` gradient.
     */
    private fun parseLinearGradient(
        expression: KtExpression?,
        themeTokens: ThemeTokensMap,
        locals: Map<String, KtExpression>
    ): IrValue<BackgroundStyle>? {
        val qualified = expression?.let(KtPsiUtil::deparenthesize) as? KtDotQualifiedExpression ?: return null
        if (!qualified.receiverExpression.text.endsWith("Brush")) return null
        val brush = PsiExpressionUtils.extractCallExpression(qualified.selectorExpression) ?: return null
        val orientation = when (PsiExpressionUtils.extractIdentifierName(brush)) {
            "verticalGradient" -> GradientOrientation.VERTICAL
            "horizontalGradient" -> GradientOrientation.HORIZONTAL
            else -> return null
        }
        if (brush.valueArguments.size != 1) return IrValue.Unknown("Gradient stops or start and end positions are not read")
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(brush, "colors", 0)
        val list = PsiExpressionUtils.extractCallExpression(colorsExpr)
        if (list == null || PsiExpressionUtils.extractIdentifierName(list) != "listOf" || list.valueArguments.size < 2) {
            return IrValue.Unknown("Gradient colors are not available as a literal list")
        }
        val colors = list.valueArguments.map {
            ComposeValueParser.extractVisualColor(it.getArgumentExpression(), themeTokens, locals).knownValue()
                ?: return IrValue.Unknown("Gradient color could not be resolved")
        }
        return IrValue.Known(BackgroundStyle.Gradient(colors, orientation))
    }

    /**
     * Reads the stroke and shape from `Modifier.border(...)` so each can be applied separately.
     */
    private fun parseBorder(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Pair<IrValue<BorderStroke>, IrValue<CornerRadius>?> {
        // 1. Direct BorderStroke call or argument: border(border = BorderStroke(...))
        val borderArg = PsiExpressionUtils.findArgumentExpression(call, "border", positionalIndex = 0)
        val directBorder = ComposeValueParser.extractBorder(borderArg, themeTokens, localDeclarations)
        if (directBorder != null) {
            val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)
            val shapeRadius = shapeExpr?.let {
                ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations).knownOrUnknown("Shape could not be read")
            }
            return Pair(IrValue.Known(directBorder), shapeRadius)
        }

        // 2. Exploded border parameters: border(width: Dp, color: Color, shape: Shape = RectangleShape)
        val widthExpr = PsiExpressionUtils.findArgumentExpression(call, "width", positionalIndex = 0)
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 1)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 2)

        val widthDp = ComposeValueParser.extractDp(widthExpr, localDeclarations)
        val color = ComposeValueParser.extractVisualColor(colorExpr, themeTokens, localDeclarations)

        val border = if (colorExpr != null) IrValue.Known(BorderStroke(widthDp, color))
        else IrValue.Unknown("Border could not be read")
        val shapeRadius = shapeExpr?.let {
            ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations).knownOrUnknown("Shape could not be read")
        }
        return Pair(border, shapeRadius)
    }

    private fun parseClip(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): IrValue<CornerRadius> {
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 0)
        return ComposeValueParser.extractCornerRadius(shapeExpr, themeTokens).knownOrUnknown("Clip shape could not be read")
    }

    /**
     * Parses `Modifier.offset(x, y)`, `Modifier.absoluteOffset(x, y)`, and dynamic lambda overloads
     * such as `Modifier.offset { IntOffset(x, y) }` (FR-07).
     *
     * @param call The offset modifier call expression.
     * @param localDeclarations Map of in-scope local variable initializers.
     * @return [IrValue.Known] containing a [LayoutOffset] for static coordinate offsets, or
     *         [IrValue.Unknown] for dynamic lambda offsets.
     */
    private fun parseOffset(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>
    ): IrValue<LayoutOffset> {
        val xExpr = PsiExpressionUtils.findArgumentExpression(call, "x", positionalIndex = 0)
        // Lambda overload: Modifier.offset { IntOffset(x, y) } or Modifier.offset(offset = { ... })
        val isLambdaOffset = call.lambdaArguments.isNotEmpty() ||
            PsiExpressionUtils.findArgumentExpression(call, "offset") != null ||
            PsiExpressionUtils.unwrapLambda(xExpr) != null
        if (isLambdaOffset) {
            return IrValue.Unknown("Dynamic lambda offset")
        }

        // Static dp overload: Modifier.offset(x: Dp = 0.dp, y: Dp = 0.dp)
        val yExpr = PsiExpressionUtils.findArgumentExpression(call, "y", positionalIndex = 1)
        val x = parseOffsetDimension(xExpr, localDeclarations)
        val y = parseOffsetDimension(yExpr, localDeclarations)
        return IrValue.Known(LayoutOffset(x = x, y = y))
    }

    /**
     * Parses a single axis argument of `Modifier.offset(x, y)`. Omitted axes default to `0.dp` in Compose.
     */
    private fun parseOffsetDimension(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>
    ): IrValue<DimensionValue> {
        if (expr == null) return IrValue.Known(DimensionValue.Literal(0f))
        if (PsiExpressionUtils.resolveSameFileDeclaration(expr) is KtParameter) {
            return IrValue.Unknown("Offset comes from a runtime parameter")
        }
        return ComposeValueParser.extractDimension(expr, localDeclarations)
            .knownOrUnknown("Offset value could not be read")
    }

    /**
     * Combines consecutive `.offset(...)` calls in the same modifier chain into a single [LayoutOffset].
     */
    private fun mergeOffset(
        existing: IrValue<LayoutOffset>?,
        next: IrValue<LayoutOffset>
    ): IrValue<LayoutOffset> {
        if (existing == null) return next
        if (existing !is IrValue.Known || next !is IrValue.Known) {
            return IrValue.Unknown("Multiple offsets include a dynamic or unreadable offset")
        }
        return IrValue.Known(
            LayoutOffset(
                x = combineOffsetAxis(existing.value.x, next.value.x),
                y = combineOffsetAxis(existing.value.y, next.value.y)
            )
        )
    }

    private fun combineOffsetAxis(
        first: IrValue<DimensionValue>,
        second: IrValue<DimensionValue>
    ): IrValue<DimensionValue> {
        val firstVal = first.knownValue() ?: return first
        val secondVal = second.knownValue() ?: return second
        if (firstVal is DimensionValue.Literal && firstVal.dp == 0f) return second
        if (secondVal is DimensionValue.Literal && secondVal.dp == 0f) return first
        if (firstVal is DimensionValue.Literal && secondVal is DimensionValue.Literal) {
            val sum = firstVal.dp + secondVal.dp
            return if (sum.isFinite()) {
                IrValue.Known(DimensionValue.Literal(sum))
            } else {
                IrValue.Unknown("Combined offset is non-finite")
            }
        }
        return IrValue.Unknown("Combined offset could not be simplified")
    }

    private val IrValue<SizingRule>?.fixedLiteralDp: Float?
        get() = ((this?.knownValue() as? SizingRule.FIXED)?.measure?.knownValue() as? DimensionValue.Literal)?.dp
}
