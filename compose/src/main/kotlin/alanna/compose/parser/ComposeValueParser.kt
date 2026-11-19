package alanna.compose.parser

import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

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
        if (expr == null) return null

        // Case 0: Binary arithmetic expression (e.g. 16.dp + 8.dp, 8.dp * 2)
        if (expr is KtBinaryExpression) {
            val left = extractDimension(expr.left, localDeclarations)
            val right = extractDimension(expr.right, localDeclarations)
            val op = expr.operationReference.text

            if (left is DimensionValue.Literal && right is DimensionValue.Literal) {
                return when (op) {
                    "+" -> DimensionValue.Literal(left.dp + right.dp)
                    "-" -> DimensionValue.Literal((left.dp - right.dp).coerceAtLeast(0f))
                    "*" -> DimensionValue.Literal(left.dp * right.dp)
                    "/" -> if (right.dp != 0f) DimensionValue.Literal(left.dp / right.dp) else null
                    else -> null
                }
            }

            val rightFloat = extractFloat(expr.right)
            if (left is DimensionValue.Literal && rightFloat != null) {
                return when (op) {
                    "*" -> DimensionValue.Literal(left.dp * rightFloat)
                    "/" -> if (rightFloat != 0f) DimensionValue.Literal(left.dp / rightFloat) else null
                    else -> null
                }
            }

            val leftFloat = extractFloat(expr.left)
            if (leftFloat != null && right is DimensionValue.Literal) {
                return when (op) {
                    "*" -> DimensionValue.Literal(leftFloat * right.dp)
                    else -> null
                }
            }
        }

        // Case 1: Dot-qualified extension: 16.dp or 16.5.dp
        if (expr is KtDotQualifiedExpression) {
            val selectorText = expr.selectorExpression?.text
            if (selectorText == "dp") {
                val receiver = expr.receiverExpression
                val value = receiver.text.toFloatOrNull()
                if (value != null) return DimensionValue.Literal(value)
            }

            // Case 2: Dot-qualified token reference (e.g. LifeTogetherTokens.spacing.small, Spacing.medium)
            val tokenName = extractTokenName(expr)
            val suggestedDp = STANDARD_SPACING_TOKENS[tokenName.lowercase()]

            // TODO: Emit non-fatal warning in CLI runner for suggested tokens (FR-10, FR-11)
            return DimensionValue.TokenRef(
                name = tokenName,
                resolvedDp = null,
                suggestedDp = suggestedDp
            )
        }

        // Case 3: Constant numeric literal: 16 or 16f
        if (expr is KtConstantExpression) {
            val value = expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
            if (value != null) return DimensionValue.Literal(value)
        }

        // Case 4: Identifier reference (e.g. smallPadding or local val)
        val name = PsiExpressionUtils.unpackName(expr)
        if (name != null && expr !is KtConstantExpression && expr !is KtStringTemplateExpression) {
            // First check local variable declarations table
            if (localDeclarations.containsKey(name)) {
                val resolved = localDeclarations[name]
                if (resolved != null && resolved != expr) {
                    val resolvedDim = extractDimension(resolved, localDeclarations)
                    if (resolvedDim != null) return resolvedDim
                }
            }

            val suggestedDp = STANDARD_SPACING_TOKENS[name.lowercase()]
            // TODO: Emit non-fatal warning in CLI runner for suggested tokens (FR-10, FR-11)
            return DimensionValue.TokenRef(
                name = name,
                resolvedDp = null,
                suggestedDp = suggestedDp
            )
        }

        return null
    }

    /**
     * Extracts a numeric dp value from expressions like `16.dp`, `8.5.dp`, or numeric literals.
     * Returns 0f if the expression cannot be evaluated or is null.
     */
    fun extractDp(
        expr: KtExpression?,
        localDeclarations: Map<String, KtExpression> = emptyMap()
    ): Float {
        return extractDimension(expr, localDeclarations)?.valueDp ?: 0f
    }

    /**
     * Extracts a floating-point numeric value from constant expressions (e.g. `0.5f`, `1.0`, `1`).
     */
    fun extractFloat(expr: KtExpression?): Float? {
        if (expr == null) return null
        if (expr is KtConstantExpression) {
            return expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
        }
        return null
    }

    /**
     * Extracts a [ColorValue] from expressions:
     * - Returns [ColorValue.Literal] for ARGB literals (`Color.White`, `Color(0xFF1E88E5)`, `Color(r, g, b, a)`).
     * - Returns [ColorValue.TokenRef] for semantic design tokens or theme references (e.g. `MaterialTheme.colorScheme.primary`).
     * - Returns null if the expression cannot be parsed as a color.
     */
    fun extractColor(expr: KtExpression?): ColorValue? {
        if (expr == null) return null

        // Case 1: Dot-qualified Color reference: Color.White, MaterialTheme.colorScheme.primary, DesignSystem.accent, etc.
        if (expr is KtDotQualifiedExpression) {
            val receiverText = expr.receiverExpression.text
            val selectorText = expr.selectorExpression?.text

            // Subcase 1A: Standard Color companion constant (Color.White, Color.Red, etc.)
            val isStandardColor = receiverText == "Color" || receiverText.endsWith(".Color")
            if (isStandardColor && selectorText != null) {
                val hex = STANDARD_COLORS[selectorText]
                if (hex != null) return ColorValue.Literal(hex)
            }

            // Subcase 1B: Semantic design token or theme reference
            val tokenName = extractTokenName(expr)
            return ColorValue.TokenRef(name = tokenName)
        }

        // Case 2: Direct call to Color(0xFF...) or Color(r, g, b) / Color(r, g, b, a)
        val colorCall = PsiExpressionUtils.unpackCall(expr)
        if (colorCall != null && PsiExpressionUtils.unpackName(colorCall) == "Color") {
            val args = colorCall.valueArguments

            // Subcase 2A: Single hex or long argument: Color(0xFF1E88E5)
            if (args.size == 1) {
                val firstArg = args.first().getArgumentExpression()
                if (firstArg != null) {
                    val text = firstArg.text.removeSuffix("L").removeSuffix("l").removeSuffix("u").removeSuffix("U")
                    if (text.startsWith("0x") || text.startsWith("0X")) {
                        val hex = text.substring(2).uppercase()
                        val formattedHex = if (hex.length == 6) "FF$hex" else hex
                        return ColorValue.Literal("#$formattedHex")
                    }
                }
            }

            // Subcase 2B: RGB or RGBA component arguments: Color(255, 0, 0) or Color(1.0f, 0.0f, 0.0f)
            if (args.size in 3..4) {
                val r = parseColorComponent(args[0].getArgumentExpression())
                val g = parseColorComponent(args[1].getArgumentExpression())
                val b = parseColorComponent(args[2].getArgumentExpression())
                val a = if (args.size == 4) parseColorComponent(args[3].getArgumentExpression()) else 255

                if (r != null && g != null && b != null && a != null) {
                    val hex = String.format("%02X%02X%02X%02X", a, r, g, b)
                    return ColorValue.Literal("#$hex")
                }
            }
        }

        // Case 3: Identifier reference to a color constant (e.g. Purple40, brandColor)
        val name = PsiExpressionUtils.unpackName(expr)
        if (name != null && expr !is KtConstantExpression && expr !is KtStringTemplateExpression) {
            return ColorValue.TokenRef(name = name)
        }

        return null
    }

    private fun parseColorComponent(expr: KtExpression?): Int? {
        if (expr == null) return null

        // Handle float literals (e.g. 1.0f or 0.5)
        val floatVal = extractFloat(expr)
        if (floatVal != null && (expr.text.endsWith("f") || expr.text.endsWith("F") || expr.text.contains("."))) {
            return (floatVal * 255f).toInt().coerceIn(0, 255)
        }

        // Handle integer literals (e.g. 255, 128)
        val text = expr.text.removeSuffix("f").removeSuffix("F")
        return text.toIntOrNull()?.coerceIn(0, 255)
    }

    private fun extractTokenName(expr: KtDotQualifiedExpression): String {
        val selector = expr.selectorExpression
        val receiver = expr.receiverExpression

        // If selector is a call to .copy(...), resolve from the receiver expression
        val selectorCall = PsiExpressionUtils.unpackCall(selector)
        if (selectorCall != null && PsiExpressionUtils.unpackName(selectorCall) == "copy") {
            return when (receiver) {
                is KtDotQualifiedExpression -> extractTokenName(receiver)
                else -> PsiExpressionUtils.unpackName(receiver) ?: receiver.text
            }
        }

        return PsiExpressionUtils.unpackName(selector) ?: selector?.text ?: expr.text
    }

    /**
     * Extracts a [CornerRadius] from shape expressions such as `RoundedCornerShape(16.dp)`
     * or `CircleShape` (including dot-qualified variants).
     */
    fun extractCornerRadius(expr: KtExpression?): CornerRadius? {
        if (expr == null) return null

        // Case 1: CircleShape
        val shapeName = PsiExpressionUtils.unpackName(expr)
        if (shapeName == "CircleShape") {
            return CornerRadius.Circular
        }

        // Case 2: Call to RoundedCornerShape(...) (unpacked from direct or dot-qualified expression)
        val shapeCall = PsiExpressionUtils.unpackCall(expr)
        if (shapeCall != null && PsiExpressionUtils.unpackName(shapeCall) == "RoundedCornerShape") {
            val args = shapeCall.valueArguments
            if (args.isEmpty()) return CornerRadius.all(0f)

            // Subcase 2A: Single uniform radius argument: RoundedCornerShape(16.dp)
            if (args.size == 1 && (args.first().getArgumentName() == null ||
                        args.first().getArgumentName()?.asName?.asString() in setOf("size", "all", "corner"))) {
                val radiusDp = extractDp(args.first().getArgumentExpression())
                return CornerRadius.all(radiusDp)
            }

            // Subcase 2B: Individual corner arguments
            var topStart = 0f
            var topEnd = 0f
            var bottomEnd = 0f
            var bottomStart = 0f

            for ((index, arg) in args.withIndex()) {
                val name = arg.getArgumentName()?.asName?.asString()
                val dpValue = extractDp(arg.getArgumentExpression())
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

        return null
    }

    /**
     * Extracts a [BorderStroke] from expressions like `BorderStroke(1.dp, Color.Gray)`
     * or `BorderStroke(1.dp, MaterialTheme.colorScheme.outline)`.
     */
    fun extractBorder(expr: KtExpression?): BorderStroke? {
        if (expr == null) return null

        val borderCall = PsiExpressionUtils.unpackCall(expr)
        if (borderCall != null && PsiExpressionUtils.unpackName(borderCall) == "BorderStroke") {
            val widthExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "width", positionalIndex = 0)
            val colorExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "color", positionalIndex = 1)

            val widthDp = extractDp(widthExpr)
            val color = extractColor(colorExpr) ?: return null

            return BorderStroke(widthDp = widthDp, color = color)
        }

        return null
    }
}
