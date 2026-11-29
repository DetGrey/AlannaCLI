package alanna.compose.parser

import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Utility functions for parsing literal values (dp dimensions, colors, shapes, borders)
 * from Jetpack Compose PSI AST expressions.
 */
object ComposeValueParser {

    // Farver kan findes og tjekkes: https://developer.android.com/reference/android/graphics/Color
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
     * Extracts a [DimensionValue] from expressions:
     * - Evaluates binary arithmetic on dp expressions (`16.dp + 8.dp`, `8.dp * 2`).
     * - Returns [DimensionValue.Literal] for numeric dp expressions (`16.dp`, `8.5.dp`, `16`).
     * - Resolves local constant variables from [localDeclarations] if present.
     * - Returns [DimensionValue.TokenRef] for design tokens or theme references (e.g. `AppTokens.spacing.small`, `Spacing.medium`).
     * - Returns null if the expression cannot be parsed as a dimension.
     */
    fun extractDimension(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): DimensionValue? {
        val dimension = extractDimension(expr, localDeclarations, emptySet()) ?: return null
        return if (dimension is DimensionValue.Literal && !dimension.dp.isFinite()) null else dimension
    }

    /**
     * Typed operand representation for single-pass binary dimension arithmetic.
     */
    private sealed interface ArithmeticOperand {
        data class Dim(val value: DimensionValue.Literal) : ArithmeticOperand
        data class Scalar(val value: Float) : ArithmeticOperand
    }

    private fun parseArithmeticOperand(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>
    ): ArithmeticOperand? {
        val dim = extractDimension(expr, localDeclarations, visited)
        if (dim is DimensionValue.Literal) {
            return ArithmeticOperand.Dim(dim)
        }
        val scalar = extractFloat(expr)
        if (scalar != null) {
            return ArithmeticOperand.Scalar(scalar)
        }
        return null
    }

    /**
     * Reads a dimension while guarding against cycles in local declarations.
     */
    private fun extractDimension(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>
    ): DimensionValue? {
        if (expr == null) return null
        if (expr is KtParenthesizedExpression) return extractDimension(expr.expression, localDeclarations, visited)
        if (expr is KtPrefixExpression && expr.operationReference.text == "-") {
            val number = extractDimension(expr.baseExpression, localDeclarations, visited) as? DimensionValue.Literal
            return number?.let { DimensionValue.Literal(-it.dp) }
        }

        // Case 0: Binary arithmetic expression (e.g. 16.dp + 8.dp, 8.dp * 2)
        if (expr is KtBinaryExpression) {
            val left = parseArithmeticOperand(expr.left, localDeclarations, visited)
            val right = parseArithmeticOperand(expr.right, localDeclarations, visited)
            val op = expr.operationReference.text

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
            if (PsiExpressionUtils.resolveSameFileDeclaration(expr) is KtParameter) return null
            // First check local variable declarations table
            if (localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                return if (resolved != null && name !in visited) {
                    extractDimension(resolved, localDeclarations, visited + name)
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
     * Preserves uncertainty when the actual dp value is unavailable.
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

    private fun extractFloat(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>
    ): Float? {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return null
        if (unwrapped is KtConstantExpression) {
            return unwrapped.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
        }
        if (unwrapped is KtPrefixExpression) {
            val base = extractFloat(unwrapped.baseExpression, localDeclarations, visited) ?: return null
            return when (unwrapped.operationReference.text) {
                "-" -> -base
                "+" -> base
                else -> null
            }
        }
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
     * Read numbers written in the code, such as 1 or 0x10.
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
     * Extracts a [ColorValue] from expressions:
     * - Returns [ColorValue.Literal] for ARGB literals (`Color.White`, `Color(0xFF1E88E5)`, `Color(r, g, b, a)`).
     * - Returns [ColorValue.TokenRef] for semantic design tokens or theme references (e.g. `MaterialTheme.colorScheme.primary`).
     * - Returns null if the expression cannot be parsed as a color.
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

    internal fun extractColorLiteral(expr: KtExpression?): ColorValue.Literal? {
        if (expr is KtParenthesizedExpression) return extractColorLiteral(expr.expression)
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

    private fun parseColorComponent(expr: KtExpression?): Int? {
        val text = expr?.text?.replace("_", "") ?: return null
        if (INTEGER_LITERAL.matches(text)) return text.toIntOrNull()?.coerceIn(0, 255)
        val floatVal = text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
        if (floatVal != null && floatVal.isFinite()) {
            return (floatVal.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        return null
    }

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
        if (args.isEmpty()) return baseLiteral

        val alphaArg = args.singleOrNull() ?: return null
        if (PsiExpressionUtils.extractArgumentName(alphaArg) !in setOf(null, "alpha")) return null
        val alpha = extractFloat(alphaArg.getArgumentExpression()) ?: return null
        if (alpha !in 0f..1f) return null

        return ColorValue.Literal(applyAlphaOverride(baseLiteral.hex, alpha))
    }

    /**
     * Replaces the `#AA` channel of an already-normalized `#AARRGGBB` hex string with [alpha].
     */
    internal fun applyAlphaOverride(argbHex: String, alpha: Float): String {
        val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val alphaHex = alphaByte.toString(16).uppercase(Locale.ROOT).padStart(2, '0')
        val rgbHex = argbHex.removePrefix("#").takeLast(6)
        return "#$alphaHex$rgbHex"
    }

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
     * @return Resolved [CornerRadius], or null if unsupported.
     */
    fun extractCornerRadius(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap()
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

        return null
    }

    /**
     * Reads a dp radius. An integer overload is a percentage and needs runtime bounds.
     */
    private fun readCornerDp(expr: KtExpression?): IrValue<Float> =
        if (expr?.let(KtPsiUtil::deparenthesize) is KtConstantExpression) {
            IrValue.Unknown("Corner percentage depends on the layout bounds")
        } else {
            val dp = extractDp(expr)
            if ((dp as? IrValue.Known)?.value?.let { it < 0f } == true) IrValue.Unknown("Corner radius is invalid") else dp
        }

    /**
     * Reads a color literal or a simple color reference without treating arbitrary calls as tokens.
     */
    internal fun extractVisualColor(expr: KtExpression?): IrValue<ColorValue> {
        val expression = expr?.let(KtPsiUtil::deparenthesize)
        val literal = extractColorLiteral(expression)
        if (literal != null) return IrValue.Known(literal)
        val reference = expression is KtNameReferenceExpression ||
            (expression is KtDotQualifiedExpression && expression.selectorExpression is KtNameReferenceExpression)
        return (if (reference) extractColor(expression) else null).knownOrUnknown("Color could not be read")
    }

    /**
     * Extracts a [BorderStroke] from expressions like `BorderStroke(1.dp, Color.Gray)`
     * or `BorderStroke(1.dp, MaterialTheme.colorScheme.outline)`.
     */
    fun extractBorder(expr: KtExpression?): BorderStroke? {
        if (expr == null) return null

        val borderCall = PsiExpressionUtils.extractCallExpression(expr)
        if (borderCall != null && PsiExpressionUtils.extractIdentifierName(borderCall) == "BorderStroke") {
            val widthExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "width", positionalIndex = 0)
            val colorExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "color", positionalIndex = 1)

            val widthDp = extractDp(widthExpr)
            val color = extractVisualColor(colorExpr)

            return BorderStroke(widthDp = widthDp, color = color)
        }

        return null
    }
}
