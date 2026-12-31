package alanna.compose.parser.modifiers

import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtParameter

/**
 * Finds the modifier chain of a composable call.
 *
 * It locates the `modifier` argument and lists the Compose modifiers that are known.
 * [ModifierChainReader] reads the chain itself.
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
        "progressSemantics",
        "menuAnchor",

        // Gestures, keys, focus and hover
        "hoverable",
        "indication",
        "draggable",
        "draggableHandle",
        "longPressDraggableHandle",
        "anchoredDraggable",
        "transformable",
        "nestedScroll",
        "pullToRefresh",
        "onKeyEvent",
        "onPreviewKeyEvent",
        "focusProperties",
        "bringIntoViewRequester",

        // Callbacks and markers that report or label the layout without changing it
        "onSizeChanged",
        "onGloballyPositioned",
        "onPlaced",
        "layoutId",
        "keepScreenOn"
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
        "dropShadow",
        "innerShadow",
        "animateContentSize",

        // Transitions that only change the element while they run, e.g. when a list item moves
        "animateItem",
        "animateEnterExit",
        "animateItemPlacement",
        "sharedElement",
        "sharedBounds",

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
    internal val KNOWN_MODIFIER_METHODS: Set<String> =
        ComposeModifierParser.READ_MODIFIERS + LAYOUT_NEUTRAL_MODIFIERS + RECOGNISED_MODIFIERS

    /** Known modifiers whose calls set a value in the IR. The other known modifiers set nothing. */
    internal val VALUE_MODIFIERS: Set<String> = ComposeModifierParser.READ_MODIFIERS + DRAW_BEHIND_NAME

    /**
     * Checks whether an expression looks like a modifier or modifier chain. An `if` does when one of its
     * branches does, e.g. `if (active) Modifier else Modifier.padding(8.dp)`.
     */
    private fun isModifierExpression(expr: KtExpression): Boolean {
        if (expr is KtIfExpression) return listOfNotNull(expr.then, expr.`else`).any(::isModifierExpression)
        if (expr is KtBlockExpression) return expr.statements.lastOrNull()?.let(::isModifierExpression) == true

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
     * Gives one image leaf for every `drawImage(...)` call inside [call], a `drawBehind { ... }` modifier.
     *
     * @param location Line the images are reported on, or `null`.
     */
    internal fun extractDrawnBackdropImages(call: KtCallExpression, location: SourceLocation?): List<LeafNode> {
        val lambdaBody = PsiExpressionUtils.findLambda(call, "onDraw")?.bodyExpression ?: return emptyList()
        val drawImageCount = PsiTreeUtil.findChildrenOfType(lambdaBody, KtCallExpression::class.java)
            .count { PsiExpressionUtils.extractIdentifierName(it) == "drawImage" }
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

    /** Modifier that can draw images behind the content of an element. */
    internal const val DRAW_BEHIND_NAME: String = "drawBehind"
    private const val DRAW_BEHIND_SIZE_REASON: String = "Size is computed inside drawBehind"

    /**
     * Checks whether a function parameter serves as an incoming Jetpack Compose modifier receiver.
     */
    internal fun isModifierParameter(parameter: KtParameter): Boolean {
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
}
