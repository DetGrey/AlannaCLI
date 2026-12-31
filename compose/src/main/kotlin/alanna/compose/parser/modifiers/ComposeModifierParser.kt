package alanna.compose.parser.modifiers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.modifiers.ModifierExpressionFinder.findModifierExpression
import alanna.compose.parser.values.ComposeAlignmentParser
import alanna.compose.parser.values.ComposeColorParser
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.GradientOrientation
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import alanna.core.ir.orElse
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * What the arguments of a modifier call are read with.
 *
 * @property locals Local `val`s and parameters bound at the call site.
 * @property themeTokens Colours, shapes and dimensions of the project's theme.
 * @property material3 Material 3 default values of the project's version.
 * @property context Context of the file being read, or `null` when a chain is read on its own.
 */
private class ModifierSource(
    val locals: Map<String, KtExpression>,
    val themeTokens: ThemeTokensMap,
    val material3: Material3Defaults,
    val context: TransformContext? = null
)

/**
 * Size collected for one axis: the sizing rule, its bounds, and the line of the call that set the rule.
 *
 * The first size in a chain wins, because it fixes the space the rest of the chain is measured in:
 * `Modifier.size(100.dp).size(60.dp)` is 100dp. Use [setFirst] for such sizes, [setAlways] for the modifiers
 * that ignore the size before them, and [setOpen] for a size that a later call can still replace.
 */
private class AxisSize {
    var sizing: IrValue<SizingRule> = IrValue.Absent
        private set
    var min: IrValue<DimensionValue> = IrValue.Absent
    var max: IrValue<DimensionValue> = IrValue.Absent
    var location: SourceLocation? = null
    private var isFixedByChain = false

    /** Sets [size] unless an earlier call already fixed the size, e.g. `width(60.dp)` after `width(100.dp)`. */
    fun setFirst(size: IrValue<SizingRule>) {
        if (!isFixedByChain) setAlways(size)
    }

    /** Sets [size] whatever came before it, e.g. `requiredWidth(60.dp)` after `width(100.dp)`. */
    fun setAlways(size: IrValue<SizingRule>) {
        sizing = size
        isFixedByChain = true
    }

    /** Sets [size] and lets a later call replace it, e.g. `wrapContentWidth()` before `width(60.dp)`. */
    fun setOpen(size: IrValue<SizingRule>) {
        sizing = size
        isFixedByChain = false
    }
}

/**
 * Values collected while walking one modifier chain from left to right.
 * An absent value means no modifier in the chain set it.
 */
private class ModifierAccumulator {
    // Padding read before the first background, border or clip, and padding read after it.
    var leadingPadding = PaddingValues()
    var padding = PaddingValues()
    var hasPaint = false
    val width = AxisSize()
    val height = AxisSize()
    val axes = listOf(width, height)
    var weight: IrValue<LayoutWeight> = IrValue.Absent
    var background: IrValue<BackgroundStyle> = IrValue.Absent
    var cornerRadius: IrValue<CornerRadius> = IrValue.Absent
    var border: IrValue<BorderStroke> = IrValue.Absent
    var elevation: IrValue<Float> = IrValue.Absent
    var aspectRatio: IrValue<Float> = IrValue.Absent
    var offset: IrValue<LayoutOffset> = IrValue.Absent
    var hasSelfAlignment = false
    var selfAlignment: IrValue<CounterAlignment> = IrValue.Absent
    var clipsContent = false
    var minimumInteractiveSizeDp: IrValue<Float> = IrValue.Absent
    // Source location of the call being read.
    var currentLocation: SourceLocation? = null
    val leadingPaddingLocations = mutableMapOf<PaddingEdge, List<SourceLocation>>()
    val paddingLocations = mutableMapOf<PaddingEdge, List<SourceLocation>>()
    var hasHorizontalScroll = false
    var matchHeightConstraintsFirst = false
    val drawnBackdropImages = mutableListOf<LeafNode>()
    // Set by `paint(painter)`, which can also give the element the picture's size.
    var paintsPicture = false
    // Set by `basicMarquee()`, which lets the content after it be wider than the element.
    var hasMarquee = false
}

/** Reads one modifier call into the values collected for its chain. */
private typealias ModifierReader = (ModifierAccumulator, KtCallExpression, ModifierSource) -> Unit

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
    private val PAINT_MODIFIERS: Set<String> = setOf("background", "border", "clip", "maskClip", "paint")

    /**
     * Parses the modifier chain from the given composable [call], if present,
     * e.g. `Modifier.padding(16.dp).fillMaxWidth()`.
     *
     * @param material3 Material 3 default values of the project's version, e.g. for
     * `Modifier.clip(MaterialTheme.shapes.large)`.
     */
    fun parse(
        call: KtCallExpression,
        material3: Material3Defaults,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeTokens: ThemeTokensMap = ThemeTokensMap()
    ): ModifierValues =
        parseExpression(findModifierExpression(call, localDeclarations), ModifierSource(localDeclarations, themeTokens, material3))

    /** Parses a composable's modifier using the active project's source lookup, when available. */
    internal fun parse(call: KtCallExpression, context: TransformContext): ModifierValues {
        val source = ModifierSource(context.effectiveDeclarations, context.themeTokens, context.material3, context)
        return parseExpression(findModifierExpression(call, source.locals), source)
    }

    /**
     * Reads the chain in [modifierExpr]. When an `if` or `when` in it can run in more than one way, a value
     * that depends on the branch is unknown and the others are read. When a part of the chain cannot be read,
     * the sizes are unknown.
     */
    private fun parseExpression(modifierExpr: KtExpression?, source: ModifierSource): ModifierValues {
        if (modifierExpr == null) return ModifierValues()
        val chain = ModifierChainReader.read(modifierExpr, source.locals, source.context)
        val values = ModifierValues.merge(chain.variants.map { parseCalls(it, source) })
        if (chain.isFullyRead) return values

        val unreadable = IrValue.Unknown("Modifier chain could not be fully read")
        // Only a visible padding call can justify adding a synthetic padding wrapper.
        val hasPaddingCall = chain.variants.any { calls -> calls.any { it.name == "padding" } }
        return values.copy(
            padding = if (hasPaddingCall) values.padding + unknownPadding("Modifier padding is incomplete") else values.padding,
            horizontalSizing = unreadable,
            verticalSizing = unreadable,
            unreadableChain = unreadable
        )
    }

    /**
     * Parses [calls] from left to right into the values they set, e.g. `padding(8.dp)` and then `fillMaxWidth()`.
     */
    private fun parseCalls(calls: List<ModifierCall>, source: ModifierSource): ModifierValues {
        val state = ModifierAccumulator()
        for (call in calls) {
            // A call inside a project function is read with the names visible in that function.
            applyCall(state, call, ModifierSource(call.locals, source.themeTokens, source.material3, call.context))
        }
        deriveAspectRatioSizes(state)
        if (state.paintsPicture) {
            for (axis in state.axes) axis.setOpen(axis.sizing.orElse(IrValue.Unknown("Size may come from the painted picture")))
        }
        return buildValues(state)
    }

    /** Reads one call into [state] and remembers its line for each axis it sets. */
    private fun applyCall(state: ModifierAccumulator, call: ModifierCall, source: ModifierSource) {
        val reader = MODIFIER_READERS[call.name]
        if (reader == null) {
            if (call.name == ModifierExpressionFinder.DRAW_BEHIND_NAME) {
                state.drawnBackdropImages += ModifierExpressionFinder.extractDrawnBackdropImages(call.call, call.location)
            }
            return
        }
        state.currentLocation = call.location
        if (call.name in PAINT_MODIFIERS) state.hasPaint = true
        val before = state.axes.map { it.sizing }
        reader(state, call.call, source)
        // Remember the line of the call that set each axis, e.g. `.height(40.dp)` on its own line.
        state.axes.forEachIndexed { index, axis ->
            if (axis.sizing !== before[index]) axis.location = state.currentLocation
        }
    }

    /** Builds the values of one chain from what its calls set. */
    private fun buildValues(state: ModifierAccumulator): ModifierValues {
        // `Modifier.padding(8.dp).border(...)`: the padding before the first paint lies outside the
        // painted area. Without a paint, as in `Modifier.padding(8.dp)`, all padding stays inside.
        val (innerPadding, margin) = if (state.hasPaint) state.padding to state.leadingPadding
            else state.leadingPadding + state.padding to PaddingValues()
        val paddingLocations = if (state.hasPaint) state.paddingLocations
            else mergeLocations(state.leadingPaddingLocations, state.paddingLocations)
        return ModifierValues(
            padding = innerPadding,
            margin = margin,
            horizontalSizing = state.width.sizing,
            verticalSizing = state.height.sizing,
            background = state.background,
            cornerRadius = state.cornerRadius,
            border = state.border,
            elevationDp = state.elevation,
            weight = state.weight,
            aspectRatio = state.aspectRatio,
            offset = state.offset,
            hasSelfAlignment = state.hasSelfAlignment,
            selfAlignment = state.selfAlignment,
            hasHorizontalScroll = state.hasHorizontalScroll,
            minimumInteractiveSizeDp = state.minimumInteractiveSizeDp,
            clipsContent = state.clipsContent,
            minHeight = state.height.min,
            maxHeight = state.height.max,
            minWidth = state.width.min,
            maxWidth = state.width.max,
            widthLocation = state.width.location,
            heightLocation = state.height.location,
            paddingLocations = paddingLocations,
            drawnBackdropImages = state.drawnBackdropImages,
            mayDrawPicture = state.paintsPicture
        )
    }

    /** Joins the source locations of two padding groups edge by edge, keeping their order. */
    private fun mergeLocations(
        first: Map<PaddingEdge, List<SourceLocation>>,
        second: Map<PaddingEdge, List<SourceLocation>>
    ): Map<PaddingEdge, List<SourceLocation>> =
        (first.keys + second.keys).associateWith { edge -> first[edge].orEmpty() + second[edge].orEmpty() }

    /**
     * Reads size modifiers, e.g. `Modifier.width(120.dp)`, `fillMaxWidth()` or `weight(1f)`.
     */
    private val SIZE_READERS: Map<String, ModifierReader> = buildMap {
        // `size` keeps an earlier size, while `requiredSize` ignores it.
        for ((name, set) in listOf("size" to AxisSize::setFirst, "requiredSize" to AxisSize::setAlways)) put(name) { state, call, source ->
            val (width, height) = parseSize(call, source.locals)
            if (width != null) set(state.width, IrValue.Known(width))
            if (height != null) set(state.height, IrValue.Known(height))
        }
        for ((name, set) in listOf("width" to AxisSize::setFirst, "requiredWidth" to AxisSize::setAlways)) put(name) { state, call, source ->
            val width = parseSingleDimension(call, "width", source.locals)
            if (width != null) set(state.width, IrValue.Known(width))
        }
        for ((name, set) in listOf("height" to AxisSize::setFirst, "requiredHeight" to AxisSize::setAlways)) put(name) { state, call, source ->
            val height = parseSingleDimension(call, "height", source.locals)
            if (height != null) set(state.height, IrValue.Known(height))
        }
        put("heightIn") { state, call, source -> applyBounds(state.height, call, BoundArguments("min", 0, "max", 1), source) }
        put("widthIn") { state, call, source -> applyBounds(state.width, call, BoundArguments("min", 0, "max", 1), source) }
        put("sizeIn") { state, call, source ->
            applyBounds(state.width, call, BoundArguments("minWidth", 0, "maxWidth", 2), source)
            applyBounds(state.height, call, BoundArguments("minHeight", 1, "maxHeight", 3), source)
        }
        // A default minimum only applies when the parent sets none, so it is read like a lower bound.
        put("defaultMinSize") { state, call, source ->
            applyBounds(state.width, call, BoundArguments("minWidth", 0), source)
            applyBounds(state.height, call, BoundArguments("minHeight", 1), source)
        }
        // `windowInsetsTopHeight(WindowInsets.statusBars)` depends on the device, but sets no width or padding.
        for (name in listOf("windowInsetsTopHeight", "windowInsetsBottomHeight")) put(name) { state, _, _ ->
            state.height.setFirst(IrValue.Unknown("Height comes from the window insets"))
        }
        // In a `FlowRow` the height follows the tallest element in the same line.
        put("fillMaxRowHeight") { state, _, _ ->
            state.height.setFirst(IrValue.Unknown("Height follows the tallest element in the row"))
        }
        // The menu's own argument decides whether it takes the width of its text field.
        put("exposedDropdownSize") { state, _, _ ->
            state.width.setFirst(IrValue.Unknown("Width comes from the menu's text field"))
        }
        put("fillMaxWidth") { state, call, source -> fillWidth(state, parseFraction(call, source.locals)) }
        put("fillMaxHeight") { state, call, source -> fill(parseFraction(call, source.locals), state.height) }
        put("fillMaxSize") { state, call, source ->
            val fraction = parseFraction(call, source.locals)
            fillWidth(state, fraction)
            fill(fraction, state.height)
        }
        // `Modifier.matchParentSize()` in a `Box` takes the box's size, like `fillMaxSize()`,
        // but without making the box larger, e.g. a background `Canvas` behind the content. The box
        // decides the size, so an earlier size in the chain has no effect.
        put("matchParentSize") { state, _, _ ->
            for (axis in state.axes) axis.setAlways(IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))))
        }
        put("wrapContentWidth") { state, call, source -> state.width.setOpen(parseWrappingWidth(call, source.locals)) }
        put("wrapContentHeight") { state, _, _ -> state.height.setOpen(IrValue.Known(SizingRule.HUG)) }
        put("wrapContentSize") { state, call, source ->
            state.width.setOpen(parseWrappingWidth(call, source.locals))
            state.height.setOpen(IrValue.Known(SizingRule.HUG))
        }
        // Only the first weight call counts, as in Compose.
        put("weight") { state, call, source ->
            if (state.weight == IrValue.Absent) state.weight = IrValue.Known(parseWeight(call, source.locals))
        }
        put("minimumInteractiveComponentSize") { state, _, source ->
            state.minimumInteractiveSizeDp = IrValue.Known(source.material3.minInteractiveSizeDp)
        }
        put("aspectRatio") { state, call, source -> applyAspectRatio(state, call, source.locals) }
    }

    /**
     * Reads paint and shape modifiers, e.g. `Modifier.background(Color.Red, CircleShape)` or `clip(shape)`.
     */
    private val STYLE_READERS: Map<String, ModifierReader> = buildMap {
        put("background") { state, call, source ->
            val (background, shapeRadius) = parseBackground(call, source)
            // Two background calls paint on top of each other, which one IR paint cannot describe.
            state.background = if (state.background == IrValue.Absent) background
                else IrValue.Unknown(ModifierValues.MULTIPLE_BACKGROUNDS_REASON)
            state.cornerRadius = shapeRadius.orElse(state.cornerRadius)
        }
        put("border") { state, call, source ->
            val (border, shapeRadius) = parseBorder(call, source)
            state.border = border
            state.cornerRadius = shapeRadius.orElse(state.cornerRadius)
        }
        put("clipToBounds") { state, _, _ -> state.clipsContent = true }
        for (name in listOf("clip", "maskClip")) put(name) { state, call, source ->
            state.cornerRadius = parseClip(call, source)
        }
        put("shadow") { state, call, source ->
            val value = PsiExpressionUtils.findArgumentExpression(call, "elevation", 0)
            state.elevation = ComposeValueParser.extractDp(value, source.locals)
        }
        // `Modifier.paint(painterResource(R.drawable.hero))` draws a picture behind the content.
        put("paint") { state, _, _ ->
            state.background = IrValue.Unknown("Background is a painted picture")
            state.paintsPicture = true
        }
    }

    /**
     * Reads modifiers that place the content, e.g. `Modifier.padding(16.dp)`, `offset(x = 4.dp)`,
     * `align(Alignment.End)` or `horizontalScroll(state)`.
     */
    private val PLACEMENT_READERS: Map<String, ModifierReader> = buildMap {
        put("padding", ::applyPadding)
        for (name in listOf("offset", "absoluteOffset")) put(name) { state, call, source ->
            state.offset = mergeOffset(state.offset, parseOffset(call, source.locals))
        }
        // The distance is measured from the text baseline, so the space above and below the text is not known.
        put("paddingFromBaseline") { state, _, _ ->
            state.height.setFirst(IrValue.Unknown("Height depends on the text baseline"))
            addPadding(state, listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM).fold(PaddingValues()) { padding, edge ->
                padding.withContribution(edge, IrValue.Unknown("Padding is measured from the text baseline"))
            })
        }
        put("alignByBaseline") { state, _, _ -> state.hasSelfAlignment = true }
        put("align", ::applyAlign)
        put("constrainAs") { state, call, _ -> applyConstrainAs(state, call) }
        put("basicMarquee") { state, _, _ -> state.hasMarquee = true }
        put("horizontalScroll") { state, _, _ -> state.hasHorizontalScroll = true }
    }

    /** Reader for each modifier that sets a value, by the modifier's name. */
    private val MODIFIER_READERS: Map<String, ModifierReader> = SIZE_READERS + STYLE_READERS + PLACEMENT_READERS

    /** Names of the modifiers this parser reads. [ModifierExpressionFinder] uses them to recognise a chain. */
    internal val READ_MODIFIERS: Set<String> = MODIFIER_READERS.keys

    /** Fills [axis] with a share of the parent's size, e.g. the height for `fillMaxHeight(0.5f)`. */
    private fun fill(fraction: IrValue<Float>, axis: AxisSize) =
        axis.setFirst(IrValue.Known(SizingRule.FILL(fraction = fraction)))

    /** Fills the width, unless `basicMarquee()` before it lets the content be as wide as it needs. */
    private fun fillWidth(state: ModifierAccumulator, fraction: IrValue<Float>) {
        if (state.hasMarquee) state.width.setFirst(IrValue.Unknown("Marquee content has no fixed width to fill"))
        else fill(fraction, state.width)
    }

    private fun applyPadding(state: ModifierAccumulator, call: KtCallExpression, source: ModifierSource) =
        addPadding(state, parsePadding(call, source.locals, source.themeTokens.dimensions))

    /**
     * Marks `Modifier.align(...)` as self-aligned. An alignment on one axis, e.g. `Alignment.End` in a `Column` or
     * `Alignment.Bottom` in a `Row`, also keeps its place. In a `Box` the alignment has two axes and no single place.
     */
    private fun applyAlign(state: ModifierAccumulator, call: KtCallExpression, source: ModifierSource) {
        state.hasSelfAlignment = true
        val alignment = PsiExpressionUtils.findArgumentExpression(call, "alignment", positionalIndex = 0)
        val place = listOf(LayoutDirection.HORIZONTAL, LayoutDirection.VERTICAL).firstNotNullOfOrNull { axis ->
            ComposeAlignmentParser.parseAxisAlignment(alignment, axis, source.locals)
        }
        if (place != null) state.selfAlignment = IrValue.Known(place)
    }

    /**
     * Marks a `Modifier.constrainAs(ref) { ... }` call as self-aligned without invalidating the
     * rest of the modifier chain, marking width or height unknown only when the constraint block
     * assigns `width = ...` or `height = ...`.
     */
    private fun applyConstrainAs(state: ModifierAccumulator, call: KtCallExpression) {
        state.hasSelfAlignment = true
        val statements = PsiExpressionUtils.findLambda(call)?.bodyExpression?.statements.orEmpty()
        for (statement in statements) {
            val assignment = statement as? KtBinaryExpression ?: continue
            if (assignment.operationReference.getReferencedName() != "=") continue
            when (assignment.left?.text) {
                "width" -> state.width.setFirst(IrValue.Unknown("Width is determined by ConstraintLayout constraints"))
                "height" -> state.height.setFirst(IrValue.Unknown("Height is determined by ConstraintLayout constraints"))
            }
        }
    }

    /** Adds the padding of the call being read to [state] and remembers its line for each edge it sets. */
    private fun addPadding(state: ModifierAccumulator, padding: PaddingValues) {
        if (state.hasPaint) state.padding += padding else state.leadingPadding += padding
        // Point each edge the call sets at its line, e.g. `.padding(horizontal = 16.dp)` gives start and end.
        val location = state.currentLocation ?: return
        val locations = if (state.hasPaint) state.paddingLocations else state.leadingPaddingLocations
        for (edge in PaddingEdge.entries) {
            if (padding.baseLiteralDp(edge) != 0f || !padding.contributions[edge].isNullOrEmpty()) {
                locations[edge] = locations[edge].orEmpty() + location
            }
        }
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
        val ratio = ComposeValueParser.extractFloat(
            ratioExpr?.let { PsiExpressionUtils.resolveValue(it, localDeclarations) }, localDeclarations
        )
        state.aspectRatio = if (ratio != null && ratio.isFinite() && ratio > 0f) {
            IrValue.Known(ratio)
        } else {
            IrValue.Unknown("Aspect ratio could not be read")
        }

        val matchHeightExpr = PsiExpressionUtils.findArgumentExpression(call, "matchHeightConstraintsFirst", 1)
        state.matchHeightConstraintsFirst = ComposeValueParser.resolveBoolean(matchHeightExpr, localDeclarations) ?: false
    }

    /**
     * Derives a missing fixed side from a known aspect ratio and the other fixed side,
     * e.g. `Modifier.width(100.dp).aspectRatio(2f)` gives a fixed height of 50 dp.
     * With `matchHeightConstraintsFirst = true` the width is derived first, as in Compose.
     */
    private fun deriveAspectRatioSizes(state: ModifierAccumulator) {
        val knownRatio = state.aspectRatio.knownValue() ?: return
        if (knownRatio <= 0f) return
        val hFixedDp = state.width.sizing.fixedLiteralDp
        val vFixedDp = state.height.sizing.fixedLiteralDp

        fun deriveHeight() {
            if (hFixedDp != null && state.height.sizing == IrValue.Absent) {
                state.height.setFirst(IrValue.Known(SizingRule.FIXED(hFixedDp / knownRatio)))
            }
        }
        fun deriveWidth() {
            if (vFixedDp != null && state.width.sizing == IrValue.Absent) {
                state.width.setFirst(IrValue.Known(SizingRule.FIXED(vFixedDp * knownRatio)))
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
    private fun parseWrappingWidth(call: KtCallExpression, locals: Map<String, KtExpression>): IrValue<SizingRule> {
        val unbounded = PsiExpressionUtils.findArgumentExpression(call, "unbounded", 1) ?: return IrValue.Known(SizingRule.HUG)
        if (ComposeValueParser.resolveBoolean(unbounded, locals) == false) return IrValue.Known(SizingRule.HUG)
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
            val source = PsiExpressionUtils.resolveValue(uniform, localDeclarations)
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
     * Where a call takes the bounds of one axis.
     *
     * @property minName Name of the lower-bound argument.
     * @property minIndex Position of the lower bound when it is passed without a name.
     * @property maxName Name of the upper-bound argument, or `null` when the call has none. Only
     *   `defaultMinSize(minWidth, minHeight)` has no upper bound; every supported call has a lower one.
     * @property maxIndex Position of the upper bound when it is passed without a name.
     */
    private class BoundArguments(
        val minName: String,
        val minIndex: Int,
        val maxName: String? = null,
        val maxIndex: Int = 0
    )

    /**
     * Reads `Modifier.heightIn(min = 48.dp, max = 56.dp)` or `widthIn(...)`, and one axis of `sizeIn` and
     * `defaultMinSize`. The size still follows the content, so it is stored as `HUG` with the bounds
     * the call gives. An earlier exact size wins, as in Compose: `Modifier.height(40.dp).heightIn(min = 48.dp)`
     * stays 40dp. A bound that cannot be read, such as `heightIn(min = minHeight())`, is stored as
     * unknown so the size is not compared.
     *
     * @param axis Size collected so far for the axis.
     * @param call The `heightIn`, `widthIn`, `sizeIn` or `defaultMinSize` call.
     * @param arguments Arguments holding the bounds of the axis.
     * @param source Local values the bounds may refer to.
     */
    private fun applyBounds(axis: AxisSize, call: KtCallExpression, arguments: BoundArguments, source: ModifierSource) {
        if (axis.sizing != IrValue.Absent) return
        val min = PsiExpressionUtils.findArgumentExpression(call, arguments.minName, arguments.minIndex)
        val max = arguments.maxName?.let { PsiExpressionUtils.findArgumentExpression(call, it, arguments.maxIndex) }
        if (min == null && max == null) return
        axis.setOpen(IrValue.Known(SizingRule.HUG))
        if (min != null) axis.min = parseSizeBound(min, source.locals)
        if (max != null) axis.max = parseSizeBound(max, source.locals)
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
        // `Modifier.height(IntrinsicSize.Min)` makes the element as tall as its content needs.
        if (isIntrinsicSize(expr)) return SizingRule.HUG
        if (paramName == "height" && KtPsiUtil.deparenthesize(expr) is KtIfExpression) {
            return parseConditionalHeight(expr, localDeclarations)
        }
        return parseSizingRule(expr, localDeclarations)
    }

    /** Returns `true` for `IntrinsicSize.Min` and `IntrinsicSize.Max`, also with a package name before them. */
    private fun isIntrinsicSize(expression: KtExpression): Boolean =
        (KtPsiUtil.deparenthesize(expression) as? KtDotQualifiedExpression)
            ?.receiverExpression?.text?.substringAfterLast('.') == "IntrinsicSize"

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

    private fun parseFraction(call: KtCallExpression, locals: Map<String, KtExpression>): IrValue<Float> {
        val argument = PsiExpressionUtils.findArgument(call, "fraction", positionalIndex = 0)
            ?: return IrValue.Known(1f)
        val fraction = ComposeValueParser.extractFloat(
            argument.getArgumentExpression()?.let { PsiExpressionUtils.resolveValue(it, locals) }, locals
        )
        return if (fraction != null && fraction in 0f..1f) {
            IrValue.Known(fraction)
        } else {
            IrValue.Unknown("Fill fraction could not be read")
        }
    }

    /**
     * Reads `Modifier.weight`, including the default fill flag and any values that cannot be read.
     */
    private fun parseWeight(call: KtCallExpression, locals: Map<String, KtExpression>): LayoutWeight {
        val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "weight", positionalIndex = 0)
        val rawWeight = ComposeValueParser.extractFloat(valueExpr?.let { PsiExpressionUtils.resolveValue(it, locals) }, locals)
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
            ComposeValueParser.resolveBoolean(fillArg.getArgumentExpression(), locals)
        }
        return LayoutWeight(value, fill.knownOrUnknown("Weight fill flag could not be read"))
    }

    /**
     * Reads a modifier's paint and the corner radius supplied by its optional shape.
     */
    private fun parseBackground(
        call: KtCallExpression,
        source: ModifierSource
    ): Pair<IrValue<BackgroundStyle>, IrValue<CornerRadius>> {
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 0)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)

        val brush = PsiExpressionUtils.findArgumentExpression(call, "brush") ?: colorExpr
        val gradient = parseLinearGradient(brush, source.themeTokens, source.locals)
        val bg = gradient ?: if (PsiExpressionUtils.findArgument(call, "brush") != null) {
            IrValue.Unknown("Brush background is unsupported")
        } else {
            val original = extractBackgroundPaint(colorExpr, source.locals)
            // A colour parameter, e.g. `.background(iconBackground)` in a cell called with
            // `iconBackground = AppColors.Blue`, is read from its call-site argument.
            val paintExpr = boundArgument(colorExpr, source.locals) ?: colorExpr
            if (original is IrValue.Known || paintExpr !is KtDotQualifiedExpression) original
            else {
                val known = ComposeColorParser.extractVisualColor(paintExpr, source.themeTokens, source.locals).knownValue()
                if (known?.hexValue?.knownValue() == null) original else IrValue.Known(BackgroundStyle.Solid(known))
            }
        }
        return bg to parseShapeRadius(shapeExpr, source)
    }

    /** Reads the corner radius of an optional `shape` argument, or [IrValue.Absent] when the call has none. */
    private fun parseShapeRadius(shape: KtExpression?, source: ModifierSource): IrValue<CornerRadius> {
        if (shape == null) return IrValue.Absent
        return ComposeValueParser.extractCornerRadius(shape, source.themeTokens, source.locals, material3 = source.material3)
            .knownOrUnknown("Shape could not be read")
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
        return PsiExpressionUtils.findValue(reference, localDeclarations)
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
        source: ModifierSource
    ): Pair<IrValue<BorderStroke>, IrValue<CornerRadius>> {
        // 1. Direct BorderStroke call or argument: border(border = BorderStroke(...))
        val borderArg = PsiExpressionUtils.findArgumentExpression(call, "border", positionalIndex = 0)
        val directBorder = ComposeValueParser.extractBorder(borderArg, source.themeTokens, source.locals)
        if (directBorder != null) {
            val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 1)
            return IrValue.Known(directBorder) to parseShapeRadius(shapeExpr, source)
        }

        // 2. Exploded border parameters: border(width: Dp, color: Color, shape: Shape = RectangleShape)
        val widthExpr = PsiExpressionUtils.findArgumentExpression(call, "width", positionalIndex = 0)
        val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 1)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 2)

        val widthDp = ComposeValueParser.extractDp(widthExpr, source.locals)
        val color = ComposeColorParser.extractVisualColor(colorExpr, source.themeTokens, source.locals)

        val border = if (colorExpr != null) IrValue.Known(BorderStroke(widthDp, color))
        else IrValue.Unknown("Border could not be read")
        return border to parseShapeRadius(shapeExpr, source)
    }

    /**
     * Reads the corner radius of `Modifier.clip(shape)`, e.g. `clip(MaterialTheme.shapes.large)`.
     */
    private fun parseClip(call: KtCallExpression, source: ModifierSource): IrValue<CornerRadius> {
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape", positionalIndex = 0)
        return ComposeValueParser.extractCornerRadius(shapeExpr, source.themeTokens, source.locals, material3 = source.material3)
            .knownOrUnknown("Clip shape could not be read")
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
        // An unbound parameter is a runtime value. A parameter with a known call-site argument is read.
        val value = PsiExpressionUtils.resolveValue(expr, localDeclarations)
        if (PsiExpressionUtils.resolveSameFileDeclaration(value) is KtParameter) {
            return IrValue.Unknown("Offset comes from a runtime parameter")
        }
        return ComposeValueParser.extractDimension(value, localDeclarations)
            .knownOrUnknown("Offset value could not be read")
    }

    /**
     * Combines consecutive `.offset(...)` calls in the same modifier chain into a single [LayoutOffset].
     */
    private fun mergeOffset(
        existing: IrValue<LayoutOffset>,
        next: IrValue<LayoutOffset>
    ): IrValue<LayoutOffset> {
        if (existing == IrValue.Absent) return next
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

    private val IrValue<SizingRule>.fixedLiteralDp: Float?
        get() = ((this.knownValue() as? SizingRule.FIXED)?.measure?.knownValue() as? DimensionValue.Literal)?.dp
}
