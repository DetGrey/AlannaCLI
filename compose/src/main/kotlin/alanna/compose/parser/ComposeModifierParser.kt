package alanna.compose.parser

import alanna.compose.parser.ComposeModifierParser.applyHeightBounds
import alanna.compose.parser.ModifierExpressionFinder.findModifierExpression
import alanna.compose.parser.ModifierExpressionFinder.hasUnreadableModifier
import alanna.compose.parser.ModifierExpressionFinder.unrollModifierCalls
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
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Parser for Jetpack Compose modifier chains (`Modifier.*`).
 *
 * Traverses nested `KtDotQualifiedExpression` and `KtCallExpression` AST nodes from left to right,
 * extracting padding (with additive accumulation), dimensional constraints (size, width, height, fill, weight),
 * visual styling (background, border, corner radius / clip), and detecting code-smells (hardcoded offsets jf. FR-07).
 */
object ComposeModifierParser {

    /**
     * Modifiers that start the painted area of an element. Padding before the first of them, as in
     * `Modifier.padding(8.dp).border(...)`, lies outside that area and is read as margin.
     */
    private val PAINT_MODIFIERS: Set<String> = setOf("background", "border", "clip", "maskClip")

    /**
     * Parses the modifier chain from the given composable [call], if present.
     *
     * @param material3 Material 3 default values of the project's version, e.g. for
     * `Modifier.clip(MaterialTheme.shapes.large)`.
     */
    fun parse(call: KtCallExpression, material3: Material3Defaults): ModifierValues {
        val modifierExpr = findModifierExpression(call) ?: return ModifierValues()
        return parseExpression(modifierExpr, material3)
    }

    /**
     * Parses a modifier expression (e.g. `Modifier.padding(16.dp).fillMaxWidth()`).
     *
     * @param material3 Material 3 default values of the project's version.
     */
    fun parse(
        call: KtCallExpression,
        material3: Material3Defaults,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): ModifierValues {
        val modifierExpr = findModifierExpression(call, localDeclarations)
        return parseExpression(modifierExpr, material3, localDeclarations, themeTokens)
    }

    /**
     * Parses a modifier expression chain directly.
     *
     * @param material3 Material 3 default values of the project's version.
     */
    fun parseExpression(
        modifierExpr: KtExpression?,
        material3: Material3Defaults,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): ModifierValues = parseExpression(modifierExpr, localDeclarations, themeTokens, material3, null)

    /** Parses a composable's modifier using the active project's source lookup, when available. */
    internal fun parse(call: KtCallExpression, context: TransformContext): ModifierValues {
        val declarations = context.effectiveDeclarations
        return parseExpression(findModifierExpression(call, declarations), declarations, context.themeTokens, context.material3, context)
    }

    /** Reads built-in operations and preserves constraints through verified neutral extensions. */
    private fun parseExpression(
        modifierExpr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        themeTokens: ThemeTokensMap,
        material3: Material3Defaults,
        context: TransformContext?
    ): ModifierValues {
        if (modifierExpr == null) return ModifierValues()

        val state = ModifierAccumulator()
        for (call in unrollModifierCalls(modifierExpr, localDeclarations)) {
            val name = PsiExpressionUtils.extractIdentifierName(call) ?: continue
            state.currentLocation = context?.locateInFile(call)
            val horizontalBefore = state.horizontalSizing
            val verticalBefore = state.verticalSizing
            // Each call belongs to at most one group. Non-layout modifiers such as `clickable` match none.
            if (applySizingCall(state, name, call, localDeclarations)) {
                // Remember the line of the call that set each axis, e.g. `.height(40.dp)` on its own line.
                if (state.horizontalSizing !== horizontalBefore) state.widthLocation = state.currentLocation
                if (state.verticalSizing !== verticalBefore) state.heightLocation = state.currentLocation
                continue
            }
            if (applyStyleCall(state, name, call, localDeclarations, themeTokens, material3)) continue
            applyPlacementCall(state, name, call, localDeclarations, themeTokens)
        }
        deriveAspectRatioSizes(state)
        // `Modifier.padding(8.dp).border(...)`: the padding before the first paint lies outside the
        // painted area. Without a paint, as in `Modifier.padding(8.dp)`, all padding stays inside.
        val (innerPadding, margin) = if (state.hasPaint) state.padding to state.leadingPadding
            else state.leadingPadding + state.padding to PaddingValues()
        val paddingLocations = if (state.hasPaint) state.paddingLocations
            else mergeLocations(state.leadingPaddingLocations, state.paddingLocations)

        val unreadable = if (hasUnreadableModifier(modifierExpr, localDeclarations, mutableSetOf(), context)) {
            IrValue.Unknown("Modifier chain could not be fully read")
        } else null
        return ModifierValues(
            // Only a visible padding call can justify adding a synthetic padding wrapper.
            padding = if (unreadable != null && state.hasPaddingCall) {
                innerPadding + unknownPadding("Modifier padding is incomplete")
            } else innerPadding,
            margin = margin,
            horizontalSizing = unreadable ?: state.horizontalSizing,
            verticalSizing = unreadable ?: state.verticalSizing,
            background = state.background,
            cornerRadius = state.cornerRadius,
            border = state.border,
            elevationDp = state.elevation,
            weight = state.weight,
            aspectRatio = state.aspectRatio,
            offset = state.offset,
            hasSelfAlignment = state.hasSelfAlignment,
            hasHorizontalScroll = state.hasHorizontalScroll,
            minimumInteractiveSizeDp = state.minimumInteractiveSizeDp,
            clipsContent = state.clipsContent,
            minHeight = state.minHeight,
            maxHeight = state.maxHeight,
            minWidth = state.minWidth,
            maxWidth = state.maxWidth,
            widthLocation = state.widthLocation,
            heightLocation = state.heightLocation,
            paddingLocations = paddingLocations,
            unreadableChain = unreadable
        )
    }

    /** Joins the source locations of two padding groups edge by edge, keeping their order. */
    private fun mergeLocations(
        first: Map<PaddingEdge, List<SourceLocation>>,
        second: Map<PaddingEdge, List<SourceLocation>>
    ): Map<PaddingEdge, List<SourceLocation>> =
        (first.keys + second.keys).associateWith { edge -> first[edge].orEmpty() + second[edge].orEmpty() }

    /**
     * Values collected while walking one modifier chain from left to right.
     * A null field means no modifier in the chain set it.
     */
    private class ModifierAccumulator {
        var hasPaddingCall = false
        // Padding read before the first background, border or clip, and padding read after it.
        var leadingPadding = PaddingValues()
        var padding = PaddingValues()
        var hasPaint = false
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
        var minHeight: IrValue<DimensionValue> = IrValue.Absent
        var maxHeight: IrValue<DimensionValue> = IrValue.Absent
        var minWidth: IrValue<DimensionValue> = IrValue.Absent
        var maxWidth: IrValue<DimensionValue> = IrValue.Absent
        // Source location of the call being read, and of the calls that set each value.
        var currentLocation: SourceLocation? = null
        var widthLocation: SourceLocation? = null
        var heightLocation: SourceLocation? = null
        val leadingPaddingLocations = mutableMapOf<PaddingEdge, List<SourceLocation>>()
        val paddingLocations = mutableMapOf<PaddingEdge, List<SourceLocation>>()
        var hasHorizontalScroll = false
        var matchHeightConstraintsFirst = false
    }

    /**
     * Applies a size modifier, e.g. `Modifier.width(120.dp)`, `fillMaxWidth()` or `weight(1f)`.
     *
     * @return True when [name] is a size modifier.
     */
    private fun applySizingCall(
        state: ModifierAccumulator,
        name: String,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>
    ): Boolean {
        when (name) {
            "size", "requiredSize" -> {
                val (width, height) = parseSize(call, localDeclarations)
                if (width != null) state.horizontalSizing = IrValue.Known(width)
                if (height != null) state.verticalSizing = IrValue.Known(height)
            }
            "width", "requiredWidth" -> {
                val width = parseSingleDimension(call, "width", localDeclarations)
                if (width != null) state.horizontalSizing = IrValue.Known(width)
            }
            "height", "requiredHeight" -> {
                val height = parseSingleDimension(call, "height", localDeclarations)
                if (height != null) state.verticalSizing = IrValue.Known(height)
            }
            "heightIn" -> applyHeightBounds(state, call, localDeclarations)
            "widthIn" -> applyWidthBounds(state, call, localDeclarations)
            "sizeIn" -> {
                applyWidthBounds(state, call, localDeclarations, minName = "minWidth", maxName = "maxWidth", maxIndex = 2)
                applyHeightBounds(state, call, localDeclarations, minName = "minHeight", maxName = "maxHeight", minIndex = 1, maxIndex = 3)
            }
            // A default minimum only applies when the parent sets none, so it is read like a lower bound.
            "defaultMinSize" -> {
                applyWidthBounds(state, call, localDeclarations, minName = "minWidth", maxName = null)
                applyHeightBounds(state, call, localDeclarations, minName = "minHeight", maxName = null, minIndex = 1)
            }
            // `windowInsetsTopHeight(WindowInsets.statusBars)` depends on the device, but sets no width or padding.
            "windowInsetsTopHeight", "windowInsetsBottomHeight" ->
                state.verticalSizing = IrValue.Unknown("Height comes from the window insets")
            "fillMaxWidth" -> state.horizontalSizing = IrValue.Known(SizingRule.FILL(fraction = parseFraction(call)))
            "fillMaxHeight" -> state.verticalSizing = IrValue.Known(SizingRule.FILL(fraction = parseFraction(call)))
            "fillMaxSize" -> {
                val fraction = parseFraction(call)
                state.horizontalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
                state.verticalSizing = IrValue.Known(SizingRule.FILL(fraction = fraction))
            }
            // `Modifier.matchParentSize()` in a `Box` takes the box's size, like `fillMaxSize()`,
            // but without making the box larger, e.g. a background `Canvas` behind the content.
            "matchParentSize" -> {
                state.horizontalSizing = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f)))
                state.verticalSizing = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f)))
            }
            "wrapContentWidth" -> state.horizontalSizing = parseWrappingWidth(call)
            "wrapContentHeight" -> state.verticalSizing = IrValue.Known(SizingRule.HUG)
            "wrapContentSize" -> {
                state.horizontalSizing = parseWrappingWidth(call)
                state.verticalSizing = IrValue.Known(SizingRule.HUG)
            }
            // Only the first weight call counts, as in Compose.
            "weight" -> if (state.weight == null) state.weight = parseWeight(call)
            "minimumInteractiveComponentSize" -> state.minimumInteractiveSizeDp =
                IrValue.Unknown("Minimum interactive size depends on Material composition locals")
            "aspectRatio" -> applyAspectRatio(state, call, localDeclarations)
            else -> return false
        }
        return true
    }

    /**
     * Reads `Modifier.aspectRatio(ratio, matchHeightConstraintsFirst)` into [state].
     */
    private fun applyAspectRatio(
        state: ModifierAccumulator,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>
    ) {
        val ratioExpr = PsiExpressionUtils.findArgumentExpression(call, "ratio", 0)
        val ratioSource = PsiExpressionUtils.resolveLocalValInitializer(ratioExpr) ?: ratioExpr
        val ratio = ComposeValueParser.extractFloat(ratioSource, localDeclarations)
        state.aspectRatio = if (ratio != null && ratio.isFinite() && ratio > 0f) {
            IrValue.Known(ratio)
        } else {
            IrValue.Unknown("Aspect ratio could not be read")
        }

        val matchHeightExpr = PsiExpressionUtils.findArgumentExpression(call, "matchHeightConstraintsFirst", 1)
        val matchHeightConstant = matchHeightExpr?.let { PsiExpressionUtils.resolveLocalValInitializer(it) ?: it } as? KtConstantExpression
        state.matchHeightConstraintsFirst = matchHeightConstant?.text?.toBooleanStrictOrNull() ?: false
    }

    /**
     * Applies a paint or shape modifier, e.g. `Modifier.background(Color.Red, CircleShape)` or `clip(shape)`.
     * [material3] gives the theme shapes the theme does not define, e.g. `MaterialTheme.shapes.large`.
     *
     * @return True when [name] is a paint or shape modifier.
     */
    private fun applyStyleCall(
        state: ModifierAccumulator,
        name: String,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>,
        themeTokens: ThemeTokensMap,
        material3: Material3Defaults
    ): Boolean {
        if (name in PAINT_MODIFIERS) state.hasPaint = true
        when (name) {
            "background" -> {
                val (background, shapeRadius) = parseBackground(call, themeTokens, localDeclarations, material3)
                // Two background calls paint on top of each other, which one IR paint cannot describe.
                state.background = if (state.background == null) background else IrValue.Unknown("Multiple background paints")
                if (shapeRadius != null) state.cornerRadius = shapeRadius
            }
            "border" -> {
                val (border, shapeRadius) = parseBorder(call, themeTokens, localDeclarations, material3)
                state.border = border
                if (shapeRadius != null) state.cornerRadius = shapeRadius
            }
            "clipToBounds" -> state.clipsContent = true
            "clip", "maskClip" -> state.cornerRadius = parseClip(call, themeTokens, material3)
            "shadow" -> {
                val value = PsiExpressionUtils.findArgumentExpression(call, "elevation", 0)
                state.elevation = ComposeValueParser.extractDp(value, localDeclarations)
            }
            else -> return false
        }
        return true
    }

    /**
     * Applies a modifier that places the content, e.g. `Modifier.padding(16.dp)`, `offset(x = 4.dp)`,
     * `align(Alignment.End)` or `horizontalScroll(state)`. Other names are ignored.
     */
    private fun applyPlacementCall(
        state: ModifierAccumulator,
        name: String,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>,
        themeTokens: ThemeTokensMap
    ) {
        when (name) {
            "padding" -> {
                state.hasPaddingCall = true
                val padding = parsePadding(call, localDeclarations, themeTokens.dimensions)
                if (state.hasPaint) state.padding += padding else state.leadingPadding += padding
                // Point each edge the call sets at its line, e.g. `.padding(horizontal = 16.dp)` gives start and end.
                val location = state.currentLocation
                if (location != null) {
                    val locations = if (state.hasPaint) state.paddingLocations else state.leadingPaddingLocations
                    for (edge in PaddingEdge.entries) {
                        if (padding.baseLiteralDp(edge) != 0f || !padding.contributions[edge].isNullOrEmpty()) {
                            locations[edge] = locations[edge].orEmpty() + location
                        }
                    }
                }
            }
            "offset", "absoluteOffset" -> state.offset = mergeOffset(state.offset, parseOffset(call, localDeclarations))
            "align" -> state.hasSelfAlignment = true
            "horizontalScroll" -> state.hasHorizontalScroll = true
        }
    }

    /**
     * Derives a missing fixed side from a known aspect ratio and the other fixed side,
     * e.g. `Modifier.width(100.dp).aspectRatio(2f)` gives a fixed height of 50 dp.
     * With `matchHeightConstraintsFirst = true` the width is derived first, as in Compose.
     */
    private fun deriveAspectRatioSizes(state: ModifierAccumulator) {
        val knownRatio = state.aspectRatio?.knownValue() ?: return
        if (knownRatio <= 0f) return
        val hFixedDp = state.horizontalSizing.fixedLiteralDp
        val vFixedDp = state.verticalSizing.fixedLiteralDp

        fun deriveHeight() {
            if (hFixedDp != null && (state.verticalSizing == null || state.verticalSizing == IrValue.Absent)) {
                state.verticalSizing = IrValue.Known(SizingRule.FIXED(hFixedDp / knownRatio))
            }
        }
        fun deriveWidth() {
            if (vFixedDp != null && (state.horizontalSizing == null || state.horizontalSizing == IrValue.Absent)) {
                state.horizontalSizing = IrValue.Known(SizingRule.FIXED(vFixedDp * knownRatio))
            }
        }

        if (!state.matchHeightConstraintsFirst) {
            deriveHeight()
            deriveWidth()
        } else {
            deriveWidth()
            deriveHeight()
        }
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
        // `padding(16.dp)` passes one unnamed argument for all four edges.
        val positional = if (argument != null && PsiExpressionUtils.extractArgumentName(argument) == null) {
            argument.getArgumentExpression()
        } else {
            null
        }
        val uniform = all ?: positional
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
        val dimension = ComposeValueParser.extractDimension(expr, locals, dimensionTokens)
        if (dimension is DimensionValue.Literal && dimension.dp < 0f) {
            return IrValue.Unknown("Padding value is negative (${dimension.dp})")
        }
        return dimension.knownOrUnknown("Padding value could not be read")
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

    /**
     * Reads `Modifier.heightIn(min = 48.dp, max = 56.dp)`, and the height part of `sizeIn` and
     * `defaultMinSize`. The height still follows the content, so it is stored as `HUG` with the bounds
     * the call gives. An earlier exact height wins, as in Compose: `Modifier.height(40.dp).heightIn(min = 48.dp)`
     * stays 40dp. A bound that cannot be read, such as `heightIn(min = minHeight())`, is stored as
     * unknown so the height is not compared.
     *
     * @param state Values collected so far from the chain.
     * @param call The `heightIn`, `sizeIn` or `defaultMinSize` call.
     * @param localDeclarations Local values the bounds may refer to.
     * @param minName Name of the lower-bound argument.
     * @param maxName Name of the upper-bound argument, or `null` when the call has none. Only
     *   `defaultMinSize(minWidth, minHeight)` has no upper bound; every supported call has a lower one.
     * @param minIndex Position of the lower bound when it is passed without a name.
     * @param maxIndex Position of the upper bound when it is passed without a name.
     */
    private fun applyHeightBounds(
        state: ModifierAccumulator,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>,
        minName: String = "min",
        maxName: String? = "max",
        minIndex: Int = 0,
        maxIndex: Int = 1
    ) {
        if (state.verticalSizing != null) return
        val min = PsiExpressionUtils.findArgumentExpression(call, minName, positionalIndex = minIndex)
        val max = maxName?.let { PsiExpressionUtils.findArgumentExpression(call, it, positionalIndex = maxIndex) }
        if (min == null && max == null) return
        state.verticalSizing = IrValue.Known(SizingRule.HUG)
        if (min != null) state.minHeight = parseSizeBound(min, localDeclarations)
        if (max != null) state.maxHeight = parseSizeBound(max, localDeclarations)
    }

    /**
     * Reads `Modifier.widthIn(min = 112.dp, max = 280.dp)`, and the width part of `sizeIn` and
     * `defaultMinSize`, like [applyHeightBounds] does for the height. The width is stored as `HUG`
     * with the bounds. An earlier exact width, such as `width(120.dp)` or `fillMaxWidth()`, wins.
     *
     * @param state Values collected so far from the chain.
     * @param call The `widthIn`, `sizeIn` or `defaultMinSize` call.
     * @param localDeclarations Local values the bounds may refer to.
     * @param minName Name of the lower-bound argument.
     * @param maxName Name of the upper-bound argument, or `null` when the call has none. Only
     *   `defaultMinSize(minWidth, minHeight)` has no upper bound; every supported call has a lower one.
     * @param maxIndex Position of the upper bound when it is passed without a name.
     */
    private fun applyWidthBounds(
        state: ModifierAccumulator,
        call: KtCallExpression,
        localDeclarations: Map<String, KtExpression>,
        minName: String = "min",
        maxName: String? = "max",
        maxIndex: Int = 1
    ) {
        if (state.horizontalSizing != null) return
        val min = PsiExpressionUtils.findArgumentExpression(call, minName, positionalIndex = 0)
        val max = maxName?.let { PsiExpressionUtils.findArgumentExpression(call, it, positionalIndex = maxIndex) }
        if (min == null && max == null) return
        state.horizontalSizing = IrValue.Known(SizingRule.HUG)
        if (min != null) state.minWidth = parseSizeBound(min, localDeclarations)
        if (max != null) state.maxWidth = parseSizeBound(max, localDeclarations)
    }

    /**
     * Reads one size bound, e.g. `48.dp` or a theme token such as `sizing.touchTarget`, which the
     * theme pass resolves later. A negative literal or an expression that cannot be read gives an
     * unknown value.
     */
    private fun parseSizeBound(expr: KtExpression, localDeclarations: Map<String, KtExpression>): IrValue<DimensionValue> {
        val dimension = ComposeValueParser.extractDimension(expr, localDeclarations)
        return if (dimension != null && (dimension !is DimensionValue.Literal || dimension.dp >= 0f)) {
            IrValue.Known(dimension)
        } else {
            IrValue.Unknown("Size bound could not be read")
        }
    }

    /**
     * Reads a fixed size argument, e.g. `Modifier.width(120.dp)`. A height given by an `if`
     * expression is read as a conditional height.
     */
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

    /**
     * Builds a fixed sizing rule from a dimension expression. A negative or unreadable value
     * gives an unknown measure.
     */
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
        val value: IrValue<Float> = when {
            rawWeight == null -> IrValue.Unknown("Weight could not be read")
            !rawWeight.isFinite() -> IrValue.Unknown("Weight is non-finite ($rawWeight)")
            rawWeight <= 0f -> IrValue.Unknown("Weight is not positive ($rawWeight)")
            else -> IrValue.Known(rawWeight)
        }

        // A missing fill argument means true. A supplied argument we cannot read stays unknown.
        val fillArg = PsiExpressionUtils.findArgument(call, "fill", positionalIndex = 1)
        val fill = if (fillArg == null) {
            true
        } else {
            val literal = PsiExpressionUtils.resolveLocalValInitializer(fillArg.getArgumentExpression()) as? KtConstantExpression
            literal?.text?.toBooleanStrictOrNull()
        }
        return LayoutWeight(value, fill.knownOrUnknown("Weight fill flag could not be read"))
    }

    /**
     * Reads a modifier's paint and the corner radius supplied by its optional shape.
     */
    private fun parseBackground(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap,
        localDeclarations: Map<String, KtExpression>,
        material3: Material3Defaults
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
                val known = ComposeColorParser.extractVisualColor(paintExpr, themeTokens, localDeclarations).knownValue()
                if (known?.hexValue?.knownValue() == null) original else IrValue.Known(BackgroundStyle.Solid(known))
            }
        }
        val shapeRadius = shapeExpr?.let {
            ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations, material3 = material3).knownOrUnknown("Shape could not be read")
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
        val bound = localDeclarations[reference.getReferencedName()]
        if (bound == null || bound == reference) return null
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
            ComposeColorParser.extractVisualColor(it.getArgumentExpression(), themeTokens, locals).knownValue()
                ?: return IrValue.Unknown("Gradient color could not be resolved")
        }
        return IrValue.Known(BackgroundStyle.Gradient(colors, orientation))
    }

    /**
     * Reads the stroke and shape from `Modifier.border(...)` so each can be applied separately.
     */
    private fun parseBorder(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap,
        localDeclarations: Map<String, KtExpression>,
        material3: Material3Defaults
    ): Pair<IrValue<BorderStroke>, IrValue<CornerRadius>?> {
        // 1. Direct BorderStroke call or argument: border(border = BorderStroke(...))
        val borderArg = PsiExpressionUtils.findArgumentExpression(call, "border", positionalIndex = 0)
        val directBorder = ComposeValueParser.extractBorder(borderArg, themeTokens, localDeclarations)
        if (directBorder != null) {
            val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)
            val shapeRadius = shapeExpr?.let {
                ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations, material3 = material3).knownOrUnknown("Shape could not be read")
            }
            return Pair(IrValue.Known(directBorder), shapeRadius)
        }

        // 2. Exploded border parameters: border(width: Dp, color: Color, shape: Shape = RectangleShape)
        val widthExpr = PsiExpressionUtils.findArgumentExpression(call, "width", positionalIndex = 0)
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 1)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 2)

        val widthDp = ComposeValueParser.extractDp(widthExpr, localDeclarations)
        val color = ComposeColorParser.extractVisualColor(colorExpr, themeTokens, localDeclarations)

        val border = if (colorExpr != null) IrValue.Known(BorderStroke(widthDp, color))
        else IrValue.Unknown("Border could not be read")
        val shapeRadius = shapeExpr?.let {
            ComposeValueParser.extractCornerRadius(it, themeTokens, localDeclarations, material3 = material3).knownOrUnknown("Shape could not be read")
        }
        return Pair(border, shapeRadius)
    }

    /**
     * Reads the corner radius of `Modifier.clip(shape)`, e.g. `clip(MaterialTheme.shapes.large)`.
     */
    private fun parseClip(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap,
        material3: Material3Defaults
    ): IrValue<CornerRadius> {
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 0)
        return ComposeValueParser.extractCornerRadius(shapeExpr, themeTokens, material3 = material3).knownOrUnknown("Clip shape could not be read")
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

    /**
     * Adds two offsets on one axis, e.g. from `Modifier.offset(x = 4.dp).offset(x = 8.dp)`.
     * A zero offset is skipped, and offsets that cannot be added become unknown.
     */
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
