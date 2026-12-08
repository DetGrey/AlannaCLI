package alanna.compose.parser

import alanna.compose.parser.ComposeValueParser.resolveColorExpression
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.map
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Utility functions for parsing literal values (dp dimensions, colors, shapes, borders)
 * from Jetpack Compose PSI AST expressions.
 */
object ComposeValueParser {

    private const val MAX_CONDITIONAL_DEPTH = 8

    /** Reads each reachable leaf and returns no candidates when any reachable value is unreadable. */
    internal fun <T> resolveConditionalValues(
        expression: KtExpression?,
        locals: Map<String, KtExpression>,
        depth: Int = 0,
        readValue: (KtExpression) -> T?
    ): List<T> {
        if (expression == null || depth >= MAX_CONDITIONAL_DEPTH) return emptyList()
        val source = KtPsiUtil.deparenthesize(expression) ?: return emptyList()
        if (source !is KtIfExpression) return readValue(source)?.let(::listOf).orEmpty()
        val nextDepth = depth + 1
        return when (resolveBoolean(source.condition, locals, nextDepth)) {
            true -> resolveConditionalValues(source.then, locals, nextDepth, readValue)
            false -> resolveConditionalValues(source.`else`, locals, nextDepth, readValue)
            null -> {
                val first = resolveConditionalValues(source.then, locals, nextDepth, readValue)
                val second = resolveConditionalValues(source.`else`, locals, nextDepth, readValue)
                if (first.isEmpty() || second.isEmpty()) emptyList() else first + second
            }
        }
    }

    /** Reads a Boolean literal or negation through immutable local and inlined bindings. */
    internal fun resolveBoolean(expression: KtExpression?, locals: Map<String, KtExpression>, depth: Int = 0): Boolean? {
        if (expression == null || depth >= MAX_CONDITIONAL_DEPTH) return null
        val source = KtPsiUtil.deparenthesize(expression)
        return when (source) {
            is KtConstantExpression -> source.text.toBooleanStrictOrNull()
            is KtPrefixExpression if source.operationReference.text == "!" ->
                resolveBoolean(source.baseExpression, locals, depth + 1)?.not()
            is KtNameReferenceExpression -> {
                val initializer = locals[source.getReferencedName()] ?: PsiExpressionUtils.resolveLocalValInitializer(source)
                resolveBoolean(initializer, locals, depth + 1)
            }
            else -> null
        }
    }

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
    internal val MATERIAL_COLOR_SCHEME_RECEIVERS = setOf(
        "MaterialTheme.colorScheme",
        "androidx.compose.material3.MaterialTheme.colorScheme"
    )

    /**
     * Standard Material 3 8-dp grid spacing token values used as layout approximation suggestions
     * when design token references cannot be resolved statically at compile time (FR-10, FR-11).
     */
    private val STANDARD_SPACING_TOKENS: Map<String, Float> = mapOf(
        "none" to 0f,
        "extrasmall" to 4f,
        "xsmall" to 4f,
        "small" to 8f,
        "medium" to 16f,
        "large" to 24f,
        "extralarge" to 32f,
        "xlarge" to 32f,
        "xxlarge" to 40f,
        "touchtargetminimum" to 48f
    )

    /**
     * Standard Material 3 ShapeDefaults corner radius tokens used as fallback approximation
     * when theme shape definitions are not explicitly parsed (FR-15, Rule 3).
     */
    private val STANDARD_SHAPE_TOKENS: Map<String, CornerRadius> = mapOf(
        "extraSmall" to CornerRadius.all(4f),
        "small" to CornerRadius.all(8f),
        "medium" to CornerRadius.all(12f),
        "large" to CornerRadius.all(16f),
        "extraLarge" to CornerRadius.all(28f),
        "full" to CornerRadius.Circular
    )

    /**
     * Extracts a [DimensionValue] from PSI expressions:
     * - Evaluates binary arithmetic on dp expressions (`16.dp + 8.dp`, `8.dp * 2`).
     * - Returns [DimensionValue.Literal] for numeric dp expressions (`16.dp`, `8.5.dp`, `16`).
     * - Resolves local constant variables from [localDeclarations] if present.
     * - Returns [DimensionValue.TokenRef] for design tokens or theme references (e.g. `AppTokens.spacing.small`, `Spacing.medium`).
     * - Returns null if the expression cannot be parsed as a finite dimension.
     *
     * @param expr The PSI expression to inspect.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @param dimensionTokens Resolved theme dimensions used in arithmetic expressions.
     * @return Parsed [DimensionValue], or null if not statically resolvable or non-finite.
     */
    fun extractDimension(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        dimensionTokens: Map<String, Float> = emptyMap()
    ): DimensionValue? {
        val dimension = extractDimension(expr, localDeclarations, emptySet(), dimensionTokens) ?: return null
        return if (dimension is DimensionValue.Literal && !dimension.dp.isFinite()) null else dimension
    }

    /**
     * Typed operand representation for single-pass binary dimension arithmetic.
     */
    private sealed interface ArithmeticOperand {
        data class Dim(val value: DimensionValue.Literal) : ArithmeticOperand
        data class Scalar(val value: Float) : ArithmeticOperand
    }

    /**
     * Evaluates an expression as either a typed dp dimension operand or a unitless scalar factor
     * for use inside binary dimension arithmetic.
     *
     * @param expr The left or right operand expression.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @param visited Variable names already visited in the current resolution chain to guard against cycles.
     * @return [ArithmeticOperand.Dim], [ArithmeticOperand.Scalar], or null if unreadable.
     */
    private fun parseArithmeticOperand(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>,
        dimensionTokens: Map<String, Float>
    ): ArithmeticOperand? {
        val dim = extractDimension(expr, localDeclarations, visited, dimensionTokens)
        when (dim) {
            is DimensionValue.Literal -> return ArithmeticOperand.Dim(dim)
            is DimensionValue.TokenRef -> {
                val resolved = dimensionTokens[dim.name] ?: return null
                return ArithmeticOperand.Dim(DimensionValue.Literal(resolved))
            }
            null -> Unit
        }
        val scalar = extractFloat(expr)
        if (scalar != null) {
            return ArithmeticOperand.Scalar(scalar)
        }
        return null
    }

    /**
     * Recursively reads a [DimensionValue] from [expr] while tracking [visited] identifiers to prevent cycles.
     *
     * @param expr The PSI expression to inspect.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @param visited Identifier names already visited in the active alias chain.
     * @return Parsed [DimensionValue], or null if the expression is not a supported dimension.
     */
    private fun extractDimension(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>,
        dimensionTokens: Map<String, Float>
    ): DimensionValue? {
        if (expr == null) return null
        if (expr is KtParenthesizedExpression) return extractDimension(expr.expression, localDeclarations, visited, dimensionTokens)
        // Unary negation for dp literals or negated expressions such as `-8.dp`.
        if (expr is KtPrefixExpression && expr.operationReference.text == "-") {
            val number = extractDimension(expr.baseExpression, localDeclarations, visited, dimensionTokens) as? DimensionValue.Literal
            return number?.let { DimensionValue.Literal(-it.dp) }
        }

        // Case 0: Binary arithmetic expression (e.g. 16.dp + 8.dp, 8.dp * 2)
        if (expr is KtBinaryExpression) {
            val left = parseArithmeticOperand(expr.left, localDeclarations, visited, dimensionTokens)
            val right = parseArithmeticOperand(expr.right, localDeclarations, visited, dimensionTokens)
            val op = expr.operationReference.text

            // Apply unit-aware arithmetic rules and reject division by zero.
            return when (left) {
                is ArithmeticOperand.Dim if right is ArithmeticOperand.Dim -> when (op) {
                    "+" -> DimensionValue.Literal(left.value.dp + right.value.dp)
                    "-" -> DimensionValue.Literal(left.value.dp - right.value.dp)
                    "*" -> DimensionValue.Literal(left.value.dp * right.value.dp)
                    "/" -> if (right.value.dp != 0f) DimensionValue.Literal(left.value.dp / right.value.dp) else null
                    else -> null
                }

                is ArithmeticOperand.Dim if right is ArithmeticOperand.Scalar -> when (op) {
                    "*" -> DimensionValue.Literal(left.value.dp * right.value)
                    "/" -> if (right.value != 0f) DimensionValue.Literal(left.value.dp / right.value) else null
                    else -> null
                }

                is ArithmeticOperand.Scalar if right is ArithmeticOperand.Dim -> when (op) {
                    "*" -> DimensionValue.Literal(left.value * right.value.dp)
                    else -> null
                }

                else -> null
            }
        }

        // Case 1: Dot-qualified extension: 16.dp, 16.5.dp, or (-4).dp
        if (expr is KtDotQualifiedExpression) {
            val selectorText = expr.selectorExpression?.text
            if (selectorText == "dp") {
                val value = extractFloat(expr.receiverExpression, localDeclarations)
                if (value != null) return DimensionValue.Literal(value)
            }

            // Case 2: Dot-qualified token reference (e.g. LifeTogetherTokens.spacing.small, Spacing.medium)
            if (expr.selectorExpression !is KtNameReferenceExpression) return null
            val tokenName = extractTokenName(expr)
            val suggestedDp = STANDARD_SPACING_TOKENS[tokenName.lowercase()]

            // TODO: Emit non-fatal warning in CLI runner for suggested tokens (FR-10, FR-11)
            return DimensionValue.TokenRef(
                name = tokenName,
                suggestedDp = suggestedDp
            )
        }

        // Case 3: Constant numeric literal: 16 or 16f
        if (expr is KtConstantExpression) {
            val value = expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
            if (value != null) return DimensionValue.Literal(value)
        }

        // Case 4: Identifier reference (e.g. smallPadding or local val)
        val name = PsiExpressionUtils.extractIdentifierName(expr)
        if (name != null && expr is KtNameReferenceExpression) {
            // Reject unbound dynamic parameters (e.g. `height: Dp`), while allowing parameters bound at inlined call sites.
            if (
                PsiExpressionUtils.resolveSameFileDeclaration(expr) is KtParameter &&
                !localDeclarations.containsKey(name)
            ) {
                return null
            }
            // First check local variable / bound parameter declarations table
            if (localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                return if (resolved != null && name !in visited) {
                    extractDimension(resolved, localDeclarations, visited + name, dimensionTokens)
                } else null
            }

            val suggestedDp = STANDARD_SPACING_TOKENS[name.lowercase()]
            // TODO: Emit non-fatal warning in CLI runner for suggested tokens (FR-10, FR-11)
            return DimensionValue.TokenRef(
                name = name,
                suggestedDp = suggestedDp
            )
        }

        return null
    }

    /**
     * Extracts a numeric dp value from expressions like `16.dp`, `8.5.dp`, or numeric literals.
     * Preserves uncertainty when the actual dp value is unavailable or represented by an unresolved token.
     *
     * @param expr The PSI expression to evaluate.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @return [IrValue.Known] holding the resolved dp float, or [IrValue.Unknown] if unreadable.
     */
    fun extractDp(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): IrValue<Float> {
        return extractDimension(expr, localDeclarations)?.valueDp ?: IrValue.Unknown("Dimension could not be read")
    }

    /**
     * Extracts a floating-point numeric value from expressions:
     * - Literals (e.g. `0.5f`, `1.0`, `1`)
     * - Parenthesized expressions (e.g. `(2f / 3f)`)
     * - Unary prefix expressions (e.g. `-1.5f`)
     * - Binary arithmetic expressions (e.g. `2f / 3f`, `16f / 9f`)
     * - Local variable references via [localDeclarations]
     *
     * @param expr The PSI expression to evaluate.
     * @param localDeclarations Optional map of locally declared values in scope.
     * @return Evaluated float value, or `null` if expression could not be statically resolved.
     */
    fun extractFloat(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Float? = extractFloat(expr, localDeclarations, emptySet())

    /**
     * Recursively evaluates [expr] as a float while tracking [visited] identifiers to guard against cycles.
     *
     * @param expr The PSI expression to evaluate.
     * @param localDeclarations Map of immutable local variable names to initializer expressions.
     * @param visited Identifier names already visited in the active resolution chain.
     * @return Evaluated float value, or `null` if statically unreadable.
     */
    private fun extractFloat(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>
    ): Float? {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        // Direct numeric constant such as `0.5f` or `16`.
        if (unwrapped is KtConstantExpression) {
            return unwrapped.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
        }
        // Unary sign expression such as `-1.5f` or `+2`.
        if (unwrapped is KtPrefixExpression) {
            val base = extractFloat(unwrapped.baseExpression, localDeclarations, visited) ?: return null
            return when (unwrapped.operationReference.text) {
                "-" -> -base
                "+" -> base
                else -> null
            }
        }
        // Binary arithmetic expression such as `16f / 9f`, rejecting zero divisors.
        if (unwrapped is KtBinaryExpression) {
            val left = extractFloat(unwrapped.left, localDeclarations, visited) ?: return null
            val right = extractFloat(unwrapped.right, localDeclarations, visited) ?: return null
            return when (unwrapped.operationReference.text) {
                "/" -> if (right != 0f) left / right else null
                "*" -> left * right
                "+" -> left + right
                "-" -> left - right
                else -> null
            }
        }
        // Local variable reference resolved through `localDeclarations` without revisiting cycles.
        val name = PsiExpressionUtils.extractIdentifierName(unwrapped)
        if (name != null && unwrapped is KtNameReferenceExpression && name !in visited) {
            val resolved = localDeclarations[name]
            if (resolved != null && resolved != unwrapped) {
                return extractFloat(resolved, localDeclarations, visited + name)
            }
        }
        return null
    }

    /**
     * Extracts an integer literal written in decimal, hexadecimal (`0x10`), or binary (`0b10`) form,
     * stripping Kotlin digit separators (`_`).
     *
     * @param expression The PSI expression to inspect.
     * @return Parsed [Int] value, or `null` if [expression] is not an integer constant.
     */
    internal fun extractIntegerLiteral(expression: KtExpression?): Int? {
        val literal = expression?.let(KtPsiUtil::deparenthesize) as? KtConstantExpression ?: return null
        val text = literal.text.replace("_", "")
        return when {
            text.startsWith("0x", ignoreCase = true) -> text.drop(2).toIntOrNull(16)
            text.startsWith("0b", ignoreCase = true) -> text.drop(2).toIntOrNull(2)
            else -> text.toIntOrNull()
        }
    }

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

        return ColorValue.Literal(applyAlphaOverride(baseLiteral.hex, alpha))
    }

    /**
     * Replaces the `#AA` channel of an already-normalized `#AARRGGBB` hex string with [alpha].
     *
     * @param argbHex Base `#AARRGGBB` (or `#RRGGBB`) hex string whose RGB suffix is preserved.
     * @param alpha Normalized opacity factor clamped to `0f..1f`.
     * @return Normalized uppercase `#AARRGGBB` hex string with the updated alpha byte.
     */
    internal fun applyAlphaOverride(argbHex: String, alpha: Float): String {
        val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val alphaHex = alphaByte.toString(16).uppercase(Locale.ROOT).padStart(2, '0')
        val rgbHex = argbHex.removePrefix("#").takeLast(6)
        return "#$alphaHex$rgbHex"
    }

    /**
     * Extracts the terminal token identifier from a dot-qualified expression, unwrapping trailing `.copy(...)` calls.
     *
     * @param expr Dot-qualified token expression such as `MaterialTheme.colorScheme.primary` or `primary.copy(alpha = 0.5f)`.
     * @return Token identifier name (e.g. `"primary"` or `"small"`).
     */
    private fun extractTokenName(expr: KtDotQualifiedExpression): String {
        val selector = expr.selectorExpression
        val receiver = expr.receiverExpression

        // If selector is a call to .copy(...), resolve from the receiver expression
        val selectorCall = PsiExpressionUtils.extractCallExpression(selector)
        if (selectorCall != null && PsiExpressionUtils.extractIdentifierName(selectorCall) == "copy") {
            return when (receiver) {
                is KtDotQualifiedExpression -> extractTokenName(receiver)
                else -> PsiExpressionUtils.extractIdentifierName(receiver) ?: receiver.text
            }
        }

        return PsiExpressionUtils.extractIdentifierName(selector) ?: selector?.text ?: expr.text
    }

    /**
     * Extracts a [CornerRadius] from shape expressions such as `RoundedCornerShape(16.dp)`,
     * `CircleShape`, or design tokens like `MaterialTheme.shapes.large` (FR-15, Rule 3).
     *
     * @param expr The shape expression from AST.
     * @param themeTokens In-scope theme tokens for resolving project-specific shape tokens.
     * @param localDeclarations In-scope local `val`s and parameters bound to call-site arguments.
     * @param followReference Whether a named shape may be followed once to its value.
     * @return Resolved [CornerRadius], or null if unsupported.
     */
    fun extractCornerRadius(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        followReference: Boolean = true
    ): CornerRadius? {
        val unwrapped = if (expr != null) KtPsiUtil.deparenthesize(expr) ?: expr else return null

        // Case 1: CircleShape or RectangleShape
        val shapeName = PsiExpressionUtils.extractIdentifierName(unwrapped)
        if (shapeName == "RectangleShape") return CornerRadius()
        if (shapeName == "CircleShape") {
            return CornerRadius.Circular
        }

        // Case 2: Call to RoundedCornerShape(...) (unpacked from direct or dot-qualified expression)
        val shapeCall = PsiExpressionUtils.extractCallExpression(unwrapped)
        if (shapeCall != null && PsiExpressionUtils.extractIdentifierName(shapeCall) == "RoundedCornerShape") {
            val args = shapeCall.valueArguments
            if (args.isEmpty()) return null

            // Subcase 2A: Single uniform radius argument: RoundedCornerShape(16.dp)
            if (args.size == 1 && (args.first().getArgumentName() == null ||
                        args.first().getArgumentName()?.asName?.asString() in setOf("size", "all", "corner"))) {
                val radiusDp = readCornerDp(args.first().getArgumentExpression())
                return CornerRadius(radiusDp, radiusDp, radiusDp, radiusDp)
            }

            // Subcase 2B: Individual corner arguments
            var topStart: IrValue<Float> = CornerRadius.ZERO_DP
            var topEnd: IrValue<Float> = CornerRadius.ZERO_DP
            var bottomEnd: IrValue<Float> = CornerRadius.ZERO_DP
            var bottomStart: IrValue<Float> = CornerRadius.ZERO_DP

            for ((index, arg) in args.withIndex()) {
                val name = arg.getArgumentName()?.asName?.asString()
                val dpValue = readCornerDp(arg.getArgumentExpression())
                when (name) {
                    "topStart" -> topStart = dpValue
                    "topEnd" -> topEnd = dpValue
                    "bottomEnd" -> bottomEnd = dpValue
                    "bottomStart" -> bottomStart = dpValue
                    null -> {
                        when (index) {
                            0 -> topStart = dpValue
                            1 -> topEnd = dpValue
                            2 -> bottomEnd = dpValue
                            3 -> bottomStart = dpValue
                        }
                    }
                }
            }

            return CornerRadius(
                topStartDp = topStart,
                topEndDp = topEnd,
                bottomEndDp = bottomEnd,
                bottomStartDp = bottomStart
            )
        }

        // Case 3: Shape token reference, e.g. MaterialTheme.shapes.large or AppShapes.large
        if (unwrapped is KtDotQualifiedExpression) {
            val selectorName = (unwrapped.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
                ?: PsiExpressionUtils.extractIdentifierName(unwrapped.selectorExpression)
            if (selectorName != null) {
                val receiverText = unwrapped.receiverExpression.text
                // Match standard Material shapes (`MaterialTheme.shapes.large`) and custom `*Shapes` containers (`AppShapes.large`).
                val isShapeReceiver = receiverText.endsWith("shapes", ignoreCase = true) ||
                    receiverText.contains("shapes.", ignoreCase = true) ||
                    receiverText.endsWith("Shapes")
                if (isShapeReceiver) {
                    val resolved = themeTokens.shapes[selectorName] ?: STANDARD_SHAPE_TOKENS[selectorName]
                    if (resolved != null) return resolved
                }
            }
        }

        // Case 4: Direct reference to a named shape token or shape property (e.g. CardShape)
        if (unwrapped is KtNameReferenceExpression) {
            val tokenName = unwrapped.getReferencedName()
            val resolved = themeTokens.shapes[tokenName] ?: STANDARD_SHAPE_TOKENS[tokenName]
            if (resolved != null) return resolved
        }

        // Case 5: A named shape in the same file, e.g. `private val IconShape = RoundedCornerShape(7.dp)`,
        // or a shape parameter bound to its call-site argument. Followed once.
        if (unwrapped is KtNameReferenceExpression && followReference) {
            val value = namedShapeValue(unwrapped, localDeclarations) ?: return null
            return extractCornerRadius(value, themeTokens, localDeclarations, followReference = false)
        }

        return null
    }

    /**
     * Returns the value behind a shape name: the bound call-site argument of a parameter, or the
     * initializer of an immutable property declared in the same file.
     *
     * @param reference Shape name, e.g. `IconShape` in `.background(color, IconShape)`.
     * @param localDeclarations In-scope local `val`s and parameters bound to call-site arguments.
     * @return The value expression, or `null` when the name cannot be followed.
     */
    private fun namedShapeValue(
        reference: KtNameReferenceExpression,
        localDeclarations: Map<String, KtExpression>
    ): KtExpression? {
        localDeclarations[reference.getReferencedName()]?.takeIf { it != reference }?.let { return it }
        val property = PsiExpressionUtils.resolveSameFileDeclaration(reference) as? KtProperty ?: return null
        if (property.isVar || property.getter != null) return null
        return property.initializer
    }

    /**
     * Reads a dp corner radius from [expr]. Bare numeric literals such as `RoundedCornerShape(50)`
     * invoke Compose's percentage overload rather than dp, so they yield [IrValue.Unknown].
     *
     * @param expr The corner radius argument expression.
     * @return [IrValue.Known] with non-negative dp, or [IrValue.Unknown] for percentages or negative values.
     */
    private fun readCornerDp(expr: KtExpression?): IrValue<Float> =
        if (expr?.let(KtPsiUtil::deparenthesize) is KtConstantExpression) {
            // Bare numbers in RoundedCornerShape(50) denote percentage corners requiring runtime layout bounds.
            IrValue.Unknown("Corner percentage depends on the layout bounds")
        } else {
            val dp = extractDp(expr)
            if ((dp as? IrValue.Known)?.value?.let { it < 0f } == true) IrValue.Unknown("Corner radius is invalid") else dp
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
                    color.copy(resolvedHex = IrValue.Known(paletteHex), resolvedDarkHex = IrValue.Unknown())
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
        is ColorValue.Literal -> ColorValue.Literal(applyAlphaOverride(base.hex, alpha))
        is ColorValue.TokenRef -> base.copy(
            resolvedHex = base.resolvedHex.map { applyAlphaOverride(it, alpha) },
            resolvedDarkHex = base.resolvedDarkHex.map { applyAlphaOverride(it, alpha) }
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

    /**
     * Extracts a [BorderStroke] from expressions like `BorderStroke(1.dp, Color.Gray)`
     * or `BorderStroke(1.dp, MaterialTheme.colorScheme.outline)`.
     *
     * @param expr The border argument PSI expression.
     * @param themeTokens In-scope theme color schemes and palette constants.
     * @param localDeclarations In-scope local variable bindings.
     * @return Parsed [BorderStroke], or `null` if [expr] is not a `BorderStroke(...)` call.
     */
    fun extractBorder(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): BorderStroke? {
        if (expr == null) return null

        val borderCall = PsiExpressionUtils.extractCallExpression(expr)
        if (borderCall != null && PsiExpressionUtils.extractIdentifierName(borderCall) == "BorderStroke") {
            val widthExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "width", positionalIndex = 0)
            val colorExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "color", positionalIndex = 1)

            val widthDp = extractDp(widthExpr, localDeclarations)
            val color = extractVisualColor(colorExpr, themeTokens, localDeclarations)

            return BorderStroke(widthDp = widthDp, color = color)
        }

        return null
    }
}
