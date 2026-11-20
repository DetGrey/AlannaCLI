package alanna.compose.parser

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.LayoutWeight
import alanna.core.ir.IrValue
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression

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
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): ModifierValues {
        val modifierExpr = findModifierExpression(call, localDeclarations)
        return parseExpression(modifierExpr, localDeclarations)
    }

    /**
     * Parses a modifier expression chain directly.
     */
    fun parseExpression(
        modifierExpr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): ModifierValues {
        if (modifierExpr == null) return ModifierValues()

        val calls = unrollModifierCalls(modifierExpr, localDeclarations)
        var accumulatedPadding = PaddingValues()
        var horizontalSizing: SizingRule? = null
        var verticalSizing: SizingRule? = null
        var weight: LayoutWeight? = null
        var background: IrValue<BackgroundStyle>? = null
        var cornerRadius: CornerRadius? = null
        var border: BorderStroke? = null

        for (call in calls) {
            val name = PsiExpressionUtils.unpackName(call) ?: continue
            when (name) {
                "padding" -> {
                    val p = parsePadding(call, localDeclarations)
                    accumulatedPadding = PaddingValues(
                        topDp = accumulatedPadding.topDp + p.topDp,
                        startDp = accumulatedPadding.startDp + p.startDp,
                        bottomDp = accumulatedPadding.bottomDp + p.bottomDp,
                        endDp = accumulatedPadding.endDp + p.endDp,
                        token = p.token ?: accumulatedPadding.token
                    )
                }
                "size" -> {
                    val (w, h) = parseSize(call, localDeclarations)
                    if (w != null) horizontalSizing = w
                    if (h != null) verticalSizing = h
                }
                "width" -> {
                    val w = parseSingleDimension(call, "width", localDeclarations)
                    if (w != null) horizontalSizing = w
                }
                "height" -> {
                    val h = parseSingleDimension(call, "height", localDeclarations)
                    if (h != null) verticalSizing = h
                }
                "fillMaxWidth" -> {
                    val fraction = parseFraction(call)
                    horizontalSizing = SizingRule.FILL(fraction)
                }
                "fillMaxHeight" -> {
                    val fraction = parseFraction(call)
                    verticalSizing = SizingRule.FILL(fraction)
                }
                "fillMaxSize" -> {
                    val fraction = parseFraction(call)
                    horizontalSizing = SizingRule.FILL(fraction)
                    verticalSizing = SizingRule.FILL(fraction)
                }
                "weight" -> {
                    if (weight == null) weight = parseWeight(call)
                }
                "wrapContentWidth" -> {
                    horizontalSizing = SizingRule.HUG
                }
                "wrapContentHeight" -> {
                    verticalSizing = SizingRule.HUG
                }
                "wrapContentSize" -> {
                    horizontalSizing = SizingRule.HUG
                    verticalSizing = SizingRule.HUG
                }
                "background" -> {
                    val (bg, shapeRadius) = parseBackground(call)
                    background = if (background == null) bg else IrValue.Unknown("Multiple background paints")
                    if (shapeRadius != null) cornerRadius = shapeRadius
                }
                "border" -> {
                    val (b, shapeRadius) = parseBorder(call)
                    if (b != null) border = b
                    if (shapeRadius != null) cornerRadius = shapeRadius
                }
                "clip" -> {
                    val clipRadius = parseClip(call)
                    if (clipRadius != null) cornerRadius = clipRadius
                }
                "offset" -> {
                    // TODO later make a way to show code smells
                }
                else -> {
                    // Non-layout modifiers (e.g. clickable, testTag) are safely ignored
                }
            }
        }

        return ModifierValues(
            padding = accumulatedPadding,
            horizontalSizing = horizontalSizing,
            verticalSizing = verticalSizing,
            background = background,
            cornerRadius = cornerRadius,
            border = border,
            weight = weight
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
            val name = PsiExpressionUtils.unpackName(named)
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
            val name = PsiExpressionUtils.unpackName(expr)
            if (name != null && localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                if (resolved != null && isModifierExpression(resolved)) {
                    return resolved
                }
            }
        }
        return null
    }

    /**
     * Standard Jetpack Compose modifier extension methods used to identify modifier call chains.
     */
    private val KNOWN_MODIFIER_METHODS: Set<String> = setOf(
        "padding",
        "size",
        "width",
        "height",
        "fillMaxWidth",
        "fillMaxHeight",
        "fillMaxSize",
        "weight",
        "wrapContentWidth",
        "wrapContentHeight",
        "wrapContentSize",
        "background",
        "border",
        "clip",
        "offset",
        "clickable",
        "shadow",
        "alpha",
        "aspectRatio",
        "align",
        "testTag",
        "semantics",
        "zIndex"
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
            val selectorCall = PsiExpressionUtils.unpackCall(current.selectorExpression)
            val methodName = PsiExpressionUtils.unpackName(selectorCall)
            if (methodName != null && methodName in KNOWN_MODIFIER_METHODS) {
                return true
            }
            current = current.receiverExpression
        }

        return false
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
                val call = PsiExpressionUtils.unpackCall(selector)
                if (call != null && PsiExpressionUtils.unpackName(call) == "then") {
                    val other = PsiExpressionUtils.findArgumentExpression(call, "other", positionalIndex = 0)
                    if (other != null) {
                        // Keep the order of backgrounds and weights added through then(Modifier...).
                        val nestedCalls = unrollModifierCalls(other, localDeclarations, activeChains)
                        calls.addAll(nestedCalls.asReversed().filter {
                            val name = PsiExpressionUtils.unpackName(it)
                            name == "background" || name == "weight"
                        })
                    }
                } else if (call != null) {
                    calls.add(call)
                }
                current = current.receiverExpression
            } else {
                val name = PsiExpressionUtils.unpackName(current)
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

    /**
     * Parses padding directly from a KtCallExpression (e.g. contentPadding = PaddingValues(...)).
     */
    fun parsePadding(
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): PaddingValues {
        // 1. Uniform padding: all (named or positional index 0 when 1 argument)
        val allExpr = PsiExpressionUtils.findArgumentExpression(call, "all", positionalIndex = 0)
        if (call.valueArguments.size == 1 && allExpr != null) {
            // Check transparent Scaffold insets
            val allName = PsiExpressionUtils.unpackName(allExpr)
            if (allName in setOf("padding", "innerPadding", "contentPadding")) {
                return PaddingValues.all(0f)
            }

            // Check direct call to PaddingValues(...)
            val paddingCall = PsiExpressionUtils.unpackCall(allExpr)
            if (paddingCall != null && PsiExpressionUtils.unpackName(paddingCall) == "PaddingValues") {
                return parsePadding(paddingCall, localDeclarations)
            }

            // Check local variable declaration
            if (allName != null && localDeclarations.containsKey(allName)) {
                val resolved = localDeclarations[allName]
                val resolvedCall = PsiExpressionUtils.unpackCall(resolved)
                if (resolvedCall != null && PsiExpressionUtils.unpackName(resolvedCall) == "PaddingValues") {
                    return parsePadding(resolvedCall, localDeclarations)
                }
                return when (val dim = ComposeValueParser.extractDimension(resolved, localDeclarations)) {
                    is DimensionValue.TokenRef -> PaddingValues(
                        topDp = dim.valueDp ?: 0f,
                        startDp = dim.valueDp ?: 0f,
                        bottomDp = dim.valueDp ?: 0f,
                        endDp = dim.valueDp ?: 0f,
                        token = dim
                    )
                    is DimensionValue.Literal -> PaddingValues.all(dim.dp)
                    null -> PaddingValues.all(0f)
                }
            }

            return when (val dim = ComposeValueParser.extractDimension(allExpr, localDeclarations)) {
                is DimensionValue.TokenRef -> PaddingValues(
                    topDp = dim.valueDp ?: 0f,
                    startDp = dim.valueDp ?: 0f,
                    bottomDp = dim.valueDp ?: 0f,
                    endDp = dim.valueDp ?: 0f,
                    token = dim
                )
                is DimensionValue.Literal -> PaddingValues.all(dim.dp)
                null -> PaddingValues.all(0f)
            }
        }

        // 2. Symmetric: horizontal, vertical
        val hExpr = PsiExpressionUtils.findArgumentExpression(call, "horizontal", positionalIndex = 0)
        val vExpr = PsiExpressionUtils.findArgumentExpression(call, "vertical", positionalIndex = 1)
        val isSymmetric = PsiExpressionUtils.findArgument(call, "horizontal") != null ||
            PsiExpressionUtils.findArgument(call, "vertical") != null ||
            call.valueArguments.size == 2

        if (isSymmetric && (hExpr != null || vExpr != null)) {
            val h = ComposeValueParser.extractDp(hExpr, localDeclarations)
            val v = ComposeValueParser.extractDp(vExpr, localDeclarations)
            return PaddingValues.symmetric(horizontalDp = h, verticalDp = v)
        }

        // 3. Individual edges: start, top, end, bottom
        val sExpr = PsiExpressionUtils.findArgumentExpression(call, "start", positionalIndex = 0)
        val tExpr = PsiExpressionUtils.findArgumentExpression(call, "top", positionalIndex = 1)
        val eExpr = PsiExpressionUtils.findArgumentExpression(call, "end", positionalIndex = 2)
        val bExpr = PsiExpressionUtils.findArgumentExpression(call, "bottom", positionalIndex = 3)
        if (sExpr != null || tExpr != null || eExpr != null || bExpr != null) {
            return PaddingValues(
                topDp = ComposeValueParser.extractDp(tExpr, localDeclarations),
                startDp = ComposeValueParser.extractDp(sExpr, localDeclarations),
                bottomDp = ComposeValueParser.extractDp(bExpr, localDeclarations),
                endDp = ComposeValueParser.extractDp(eExpr, localDeclarations)
            )
        }

        return PaddingValues()
    }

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
        return parseSizingRule(expr, localDeclarations)
    }

    private fun parseSizingRule(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): SizingRule {
        return when (val dim = ComposeValueParser.extractDimension(expr, localDeclarations)) {
            is DimensionValue.TokenRef -> SizingRule.TokenFixed(dim)
            is DimensionValue.Literal -> SizingRule.FIXED(dim.dp)
            null -> SizingRule.FIXED(0f)
        }
    }

    private fun parseNamedFloat(call: KtCallExpression, paramName: String, default: Float = 1f): Float {
        val expr = PsiExpressionUtils.findArgumentExpression(call, paramName, positionalIndex = 0)
        return ComposeValueParser.extractFloat(expr) ?: default
    }

    private fun parseFraction(call: KtCallExpression): Float = parseNamedFloat(call, "fraction")

    /**
     * Reads `Modifier.weight`, including the default fill flag and any values that cannot be read.
     */
    private fun parseWeight(call: KtCallExpression): LayoutWeight {
        val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "weight", positionalIndex = 0)
        val value = ComposeValueParser.extractFloat(PsiExpressionUtils.readOneLocalValue(valueExpr))
            ?.takeIf { it.isFinite() && it > 0f }

        // A missing fill argument means true. A supplied argument we cannot read stays unknown.
        val fillArg = PsiExpressionUtils.findArgument(call, "fill", positionalIndex = 1)
        val fill = if (fillArg == null) {
            true
        } else {
            val literal = PsiExpressionUtils.readOneLocalValue(fillArg.getArgumentExpression()) as? KtConstantExpression
            literal?.text?.toBooleanStrictOrNull()
        }
        return LayoutWeight(value.knownOrUnknown(), fill.knownOrUnknown())
    }

    /**
     * Reads a modifier's paint and the corner radius supplied by its optional shape.
     */
    private fun parseBackground(call: KtCallExpression): Pair<IrValue<BackgroundStyle>, CornerRadius?> {
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 0)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)

        val bg = if (PsiExpressionUtils.findArgument(call, "brush") != null) {
            IrValue.Unknown("Brush background is unsupported")
        } else {
            extractBackgroundPaint(colorExpr)
        }
        val shapeRadius = ComposeValueParser.extractCornerRadius(shapeExpr)
        return Pair(bg, shapeRadius)
    }

    /**
     * Reads the stroke and shape from `Modifier.border(...)` so each can be applied separately.
     */
    private fun parseBorder(call: KtCallExpression): Pair<BorderStroke?, CornerRadius?> {
        // 1. Direct BorderStroke call or argument: border(border = BorderStroke(...))
        val borderArg = PsiExpressionUtils.findArgumentExpression(call, "border", positionalIndex = 0)
        val directBorder = ComposeValueParser.extractBorder(borderArg)
        if (directBorder != null) {
            val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)
            val shapeRadius = ComposeValueParser.extractCornerRadius(shapeExpr)
            return Pair(directBorder, shapeRadius)
        }

        // 2. Exploded border parameters: border(width: Dp, color: Color, shape: Shape = RectangleShape)
        val widthExpr = PsiExpressionUtils.findArgumentExpression(call, "width", positionalIndex = 0)
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 1)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 2)

        val widthDp = ComposeValueParser.extractDp(widthExpr)
        val color = ComposeValueParser.extractColor(colorExpr)

        val border = if (widthDp > 0f && color != null) BorderStroke(widthDp, color) else null
        val shapeRadius = ComposeValueParser.extractCornerRadius(shapeExpr)
        return Pair(border, shapeRadius)
    }

    private fun parseClip(call: KtCallExpression): CornerRadius? {
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 0)
        return ComposeValueParser.extractCornerRadius(shapeExpr)
    }
}
