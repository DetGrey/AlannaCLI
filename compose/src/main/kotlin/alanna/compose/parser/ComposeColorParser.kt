package alanna.compose.parser

import alanna.compose.parser.ComposeColorParser.resolveColorExpression
import alanna.compose.parser.ComposeValueParser.extractFloat
import alanna.compose.parser.ComposeValueParser.extractTokenName
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.map
import alanna.core.ir.withAlpha
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import kotlin.math.roundToInt

/**
 * Reads colours from Jetpack Compose PSI expressions: hex literals, standard colours,
 * `Color(red, green, blue)` calls, theme tokens and `.copy(alpha = ...)` overrides (FR-15).
 */
object ComposeColorParser {

    /** Receivers whose members are Material 3 colour scheme tokens. */
    internal val MATERIAL_COLOR_SCHEME_RECEIVERS = setOf(
        "MaterialTheme.colorScheme",
        "androidx.compose.material3.MaterialTheme.colorScheme"
    )

    // Standard color definitions can be verified at: https://developer.android.com/reference/android/graphics/Color
    private val STANDARD_COLORS: Map<String, String> = mapOf(
        "White" to "#FFFFFFFF",
        "Black" to "#FF000000",
        "Red" to "#FFFF0000",
        "Green" to "#FF00FF00",
        "Blue" to "#FF0000FF",
        "Gray" to "#FF888888",
        "LightGray" to "#FFCCCCCC",
        "DarkGray" to "#FF444444",
        "Transparent" to "#00000000",
        "Cyan" to "#FF00FFFF",
        "Magenta" to "#FFFF00FF",
        "Yellow" to "#FFFFFF00"
    )

    private val COLOR_CHANNELS = listOf("red", "green", "blue", "alpha")

    private val PACKED_HEX = Regex("0[xX]([0-9a-fA-F]+)[lL]?")

    private val INTEGER_LITERAL = Regex("[+-]?[0-9]+")

    private val UNSPECIFIED_COLOR_NAMES = setOf(
        "Color.Unspecified",
        "androidx.compose.ui.graphics.Color.Unspecified"
    )

    /**
     * Extracts a [ColorValue] from PSI expressions:
     * - Returns [ColorValue.Literal] for ARGB literals (`Color.White`, `Color(0xFF1E88E5)`, `Color(r, g, b, a)`).
     * - Returns [ColorValue.TokenRef] for semantic design tokens or theme references (e.g. `MaterialTheme.colorScheme.primary`).
     * - Returns null if the expression cannot be parsed as a color.
     *
     * @param expr The color PSI expression to inspect.
     * @return Parsed [ColorValue], or `null` if [expr] is unsupported.
     */
    fun extractColor(expr: KtExpression?): ColorValue? {
        if (expr == null) return null
        extractColorLiteral(expr)?.let { return it }

        if (expr is KtDotQualifiedExpression) {
            return ColorValue.TokenRef(name = extractTokenName(expr))
        }

        val name = PsiExpressionUtils.extractIdentifierName(expr)
        if (name != null && expr is KtNameReferenceExpression) {
            return ColorValue.TokenRef(name = name)
        }

        return null
    }

    /**
     * Extracts a static [ColorValue.Literal] from standard `Color.*` constants, packed ARGB constructor
     * calls (`Color(0xFF1E88E5)`), or multi-channel `Color(red, green, blue, alpha)` calls.
     *
     * @param expr The color PSI expression to evaluate.
     * @return Normalized `#AARRGGBB` [ColorValue.Literal], or `null` if not a literal color expression.
     */
    internal fun extractColorLiteral(expr: KtExpression?): ColorValue.Literal? {
        if (expr is KtParenthesizedExpression) return extractColorLiteral(expr.expression)
        // Named Compose constant such as `Color.White` or fully qualified `androidx.compose.ui.graphics.Color.White`.
        if (expr is KtDotQualifiedExpression &&
            expr.receiverExpression.text in setOf("Color", "androidx.compose.ui.graphics.Color")
        ) {
            return STANDARD_COLORS[expr.selectorExpression?.text]?.let { ColorValue.Literal(it) }
        }

        val call = PsiExpressionUtils.extractCallExpression(expr) ?: return null
        if (PsiExpressionUtils.extractIdentifierName(call) != "Color") return null
        if (expr is KtDotQualifiedExpression && expr.receiverExpression.text != "androidx.compose.ui.graphics") {
            return null
        }

        val args = call.valueArguments
        // Single-argument overload: `Color(0xFF1E88E5)` or `Color(color = 0xFF1E88E5)`.
        if (args.size == 1) {
            val arg = args.single()
            if (PsiExpressionUtils.extractArgumentName(arg) !in setOf(null, "color")) return null
            val text = arg.getArgumentExpression()?.text?.replace("_", "") ?: return null
            val hex = PACKED_HEX.matchEntire(text)
            val packed = if (hex != null) {
                hex.groupValues[1].toLongOrNull(16)
            } else {
                text.removeSuffix("L").removeSuffix("l").toLongOrNull()
            }
            if (packed != null && packed in Int.MIN_VALUE.toLong()..0xFFFF_FFFFL) {
                return argb(packed)
            }
            return null
        }

        // Multi-argument channel overload: `Color(red, green, blue, alpha = 255)` with named or positional args.
        val channels = mutableMapOf<String, Int>()
        for ((index, arg) in args.withIndex()) {
            val name = PsiExpressionUtils.extractArgumentName(arg) ?: COLOR_CHANNELS.getOrNull(index) ?: return null
            if (name !in COLOR_CHANNELS || name in channels) return null
            channels[name] = parseColorComponent(arg.getArgumentExpression()) ?: return null
        }
        val red = channels["red"] ?: return null
        val green = channels["green"] ?: return null
        val blue = channels["blue"] ?: return null
        val alpha = channels["alpha"] ?: 255
        return argb((alpha.toLong() shl 24) or (red.toLong() shl 16) or (green.toLong() shl 8) or blue.toLong())
    }

    /**
     * Parses an individual RGBA channel expression (`0..255` integer or `0f..1f` normalized float)
     * into a clamped `0..255` byte integer.
     *
     * @param expr The channel argument expression.
     * @return Clamped integer channel value in `0..255`, or `null` if unreadable.
     */
    private fun parseColorComponent(expr: KtExpression?): Int? {
        val text = expr?.text?.replace("_", "") ?: return null
        // Integer literals map directly to 0..255 channel bytes.
        if (INTEGER_LITERAL.matches(text)) return text.toIntOrNull()?.coerceIn(0, 255)
        // Float literals represent normalized 0f..1f channel intensities.
        val floatVal = text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
        if (floatVal != null && floatVal.isFinite()) {
            return (floatVal.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        return null
    }

    /**
     * Formats a 32-bit packed ARGB value into a canonical uppercase `#AARRGGBB` [ColorValue.Literal].
     *
     * @param packed Packed ARGB bits in the lower 32 bits of the long value.
     * @return Canonical [ColorValue.Literal] hex representation.
     */
    private fun argb(packed: Long): ColorValue.Literal =
        ColorValue.Literal("#${(packed and 0xFFFF_FFFFL).toString(16).uppercase().padStart(8, '0')}")

    /**
     * Extracts a [ColorValue.Literal] from a color literal or a `<colorLiteral>.copy(alpha = <float>)`
     * expression by folding the replacement alpha channel directly into the ARGB hex string.
     *
     * @param expr The color expression to evaluate.
     * @return The resolved [ColorValue.Literal], or null if unsupported or invalid.
     */
    internal fun extractColorLiteralWithAlpha(expr: KtExpression?): ColorValue.Literal? {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        extractColorLiteral(unwrapped)?.let { return it }

        val qualified = unwrapped as? KtDotQualifiedExpression ?: return null
        val copyCall = PsiExpressionUtils.extractCallExpression(qualified.selectorExpression) ?: return null
        if (PsiExpressionUtils.extractIdentifierName(copyCall) != "copy") return null

        val baseLiteral = extractColorLiteral(qualified.receiverExpression) ?: return null
        val args = copyCall.valueArguments
        // Calling `.copy()` with no overrides preserves the original literal untouched.
        if (args.isEmpty()) return baseLiteral

        // Only single-argument `.copy(alpha = ...)` overrides can be folded statically into #AARRGGBB.
        val alphaArg = args.singleOrNull() ?: return null
        if (PsiExpressionUtils.extractArgumentName(alphaArg) !in setOf(null, "alpha")) return null
        val alpha = extractFloat(alphaArg.getArgumentExpression()) ?: return null
        if (alpha !in 0f..1f) return null

        return ColorValue.Literal(withAlpha(baseLiteral.hex, alpha))
    }

    /**
     * Returns true when [receiver] refers directly to `MaterialTheme.colorScheme` or via a
     * single-hop immutable local `val` alias (e.g. `val colors = MaterialTheme.colorScheme`).
     *
     * @param receiver Qualifier receiver expression preceding a color scheme token access.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @return `true` when [receiver] targets `MaterialTheme.colorScheme`, otherwise `false`.
     */
    internal fun isMaterialColorSchemeReceiver(
        receiver: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Boolean {
        val unwrapped = receiver?.let(KtPsiUtil::deparenthesize) ?: return false
        if (unwrapped.text in MATERIAL_COLOR_SCHEME_RECEIVERS) return true
        if (unwrapped !is KtNameReferenceExpression) return false
        val resolved = resolveSingleHopInitializer(unwrapped, localDeclarations) ?: return false
        return resolved.text in MATERIAL_COLOR_SCHEME_RECEIVERS
    }

    /**
     * Resolves a Compose color expression uniformly across literals, `.copy(alpha = ...)`,
     * `MaterialTheme.colorScheme.*` tokens, 1-hop local `val` aliases, and direct palette references
     * while preserving unguessed custom object references such as `Palette.primary`.
     *
     * @param expr The color AST expression.
     * @param themeTokens In-scope theme color schemes and palette constants.
     * @param localDeclarations In-scope local variable bindings.
     * @return Resolved [ColorValue], or null if unsupported or unreadable.
     */
    internal fun resolveColorExpression(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): ColorValue? = resolveColorExpression(
        expr = expr,
        themeTokens = themeTokens,
        localDeclarations = localDeclarations,
        followLocalAlias = true
    )

    /**
     * Internal recursive worker for [resolveColorExpression] that caps local `val` alias expansion
     * to a single hop via [followLocalAlias].
     *
     * @param expr The color AST expression to resolve.
     * @param themeTokens In-scope theme color schemes and palette constants.
     * @param localDeclarations In-scope local variable bindings.
     * @param followLocalAlias Whether a bare identifier may expand one immutable local `val` initializer.
     * @return Resolved [ColorValue], or `null` if unsupported, `Color.Unspecified`, or unreadable.
     */
    private fun resolveColorExpression(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap,
        localDeclarations: Map<String, KtExpression>,
        followLocalAlias: Boolean
    ): ColorValue? {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        // Treat explicit `Color.Unspecified` as absent rather than emitting a synthetic token.
        if (unwrapped.text in UNSPECIFIED_COLOR_NAMES) return null

        // Follow one local immutable `val` declaration (e.g. `val labelColor = colors.onPrimaryContainer`),
        // then disable further alias hopping to avoid multi-hop or cyclic expansion.
        if (followLocalAlias && unwrapped is KtNameReferenceExpression) {
            val initExpr = resolveSingleHopInitializer(unwrapped, localDeclarations)
            if (initExpr != null && initExpr != unwrapped) {
                return resolveColorExpression(
                    expr = initExpr,
                    themeTokens = themeTokens,
                    localDeclarations = localDeclarations,
                    followLocalAlias = false
                )
            }
        }

        extractColorLiteralWithAlpha(unwrapped)?.let { return it }

        // Handle `<colorOrToken>.copy(alpha = <float>)` on both theme tokens and literals.
        if (unwrapped is KtDotQualifiedExpression) {
            val copyCall = PsiExpressionUtils.extractCallExpression(unwrapped.selectorExpression)
            if (copyCall != null && PsiExpressionUtils.extractIdentifierName(copyCall) == "copy") {
                val args = copyCall.valueArguments
                val baseColor = resolveColorExpression(
                    expr = unwrapped.receiverExpression,
                    themeTokens = themeTokens,
                    localDeclarations = localDeclarations,
                    followLocalAlias = followLocalAlias
                ) ?: return null
                if (args.isEmpty()) return baseColor
                val alphaArg = args.singleOrNull() ?: return null
                if (PsiExpressionUtils.extractArgumentName(alphaArg) !in setOf(null, "alpha")) return null
                val alpha = extractFloat(alphaArg.getArgumentExpression(), localDeclarations) ?: return null
                if (alpha !in 0f..1f) return null
                return applyAlphaToColorValue(baseColor, alpha)
            }
        }

        if (!isSimpleColorReference(unwrapped)) return null
        val color = extractColor(unwrapped) ?: return null
        return when (unwrapped) {
            // Resolve `MaterialTheme.colorScheme.*` (or its 1-hop local alias) against parsed theme schemes.
            is KtDotQualifiedExpression if isMaterialColorSchemeReceiver(unwrapped.receiverExpression, localDeclarations) ->
                themeTokens.resolveColor(color)

            // Lookup top-level palette constants when defined in `themeTokens.palette`; leave others symbolic.
            is KtNameReferenceExpression if color is ColorValue.TokenRef -> {
                val paletteHex = themeTokens.palette[color.name]
                if (paletteHex != null) {
                    color.copy(
                        resolvedHex = IrValue.Known(paletteHex),
                        resolvedDarkHex = IrValue.Unknown("Palette constant has no separate dark theme value")
                    )
                } else {
                    color
                }
            }

            // Read a known custom palette member through its owner and import.
            is KtDotQualifiedExpression if color is ColorValue.TokenRef -> {
                val resolved = qualifiedReferenceNames(unwrapped).firstNotNullOfOrNull(themeTokens.palette::get)
                if (resolved == null) color else ColorValue.Literal(resolved)
            }
            else -> color
        }
    }

    /**
     * Resolves [ref] to its initializer expression when it refers to an immutable local `val` without
     * a custom getter.
     *
     * @param ref Identifier reference inside the Composable body.
     * @param localDeclarations Fallback map of local variable initializers in scope.
     * @return Deparenthesized initializer expression, or `null` if mutable, non-local, or unresolved.
     */
    private fun resolveSingleHopInitializer(
        ref: KtNameReferenceExpression,
        localDeclarations: Map<String, KtExpression>
    ): KtExpression? {
        // Prefer same-file PSI resolution so mutable `var` properties and custom getters are rejected cleanly.
        val declaration = PsiExpressionUtils.resolveSameFileDeclaration(ref)
        if (declaration != null) {
            return when (declaration) {
                is KtProperty -> {
                    if (!declaration.isLocal || declaration.isVar || declaration.getter != null) return null
                    declaration.initializer?.let(KtPsiUtil::deparenthesize)
                }
                is KtParameter -> {
                    // Only expand a function parameter when explicitly bound by an inlined call site.
                    val bound = localDeclarations[ref.getReferencedName()]
                    if (bound != null && bound != ref) KtPsiUtil.deparenthesize(bound) ?: bound else null
                }
                else -> null
            }
        }
        val declared = localDeclarations[ref.getReferencedName()]
        if (declared != null && declared != ref) {
            return KtPsiUtil.deparenthesize(declared) ?: declared
        }
        return null
    }

    /**
     * Applies an [alpha] opacity override (`0f..1f`) to either a [ColorValue.Literal] or the resolved
     * hex values of a [ColorValue.TokenRef].
     *
     * @param base Resolved base color literal or token reference.
     * @param alpha Normalized opacity factor clamped to `0f..1f`.
     * @return Updated [ColorValue] carrying the overridden `#AA` alpha byte.
     */
    private fun applyAlphaToColorValue(base: ColorValue, alpha: Float): ColorValue = when (base) {
        is ColorValue.Literal -> ColorValue.Literal(withAlpha(base.hex, alpha))
        is ColorValue.TokenRef -> base.copy(
            resolvedHex = base.resolvedHex.map { withAlpha(it, alpha) },
            resolvedDarkHex = base.resolvedDarkHex.map { withAlpha(it, alpha) }
        )
    }

    /**
     * Returns true when [expression] is a plain identifier or chain of property accesses without
     * arbitrary method calls (e.g. `MaterialTheme.colorScheme.primary` or `Palette.primary`).
     *
     * @param expression The candidate color reference expression.
     * @return `true` if every segment is a [KtNameReferenceExpression], otherwise `false`.
     */
    private fun isSimpleColorReference(expression: KtExpression): Boolean = when (expression) {
        is KtNameReferenceExpression -> true
        is KtDotQualifiedExpression -> expression.selectorExpression is KtNameReferenceExpression &&
            isSimpleColorReference(expression.receiverExpression)
        else -> false
    }

    /**
     * Reads a color literal or semantic token reference (including local aliases and `.copy(alpha)`)
     * wrapped in [IrValue] for visual styling properties.
     *
     * @param expr The color PSI expression to inspect.
     * @param themeTokens In-scope theme color schemes and palette constants.
     * @param localDeclarations In-scope local variable bindings.
     * @return [IrValue.Known] containing the resolved [ColorValue], or [IrValue.Unknown] when unreadable.
     */
    internal fun extractVisualColor(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): IrValue<ColorValue> = resolveColorExpression(expr, themeTokens, localDeclarations)
        .knownOrUnknown("Color could not be read")
}
