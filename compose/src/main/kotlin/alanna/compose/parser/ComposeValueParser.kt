package alanna.compose.parser

import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Utility functions for parsing literal values (dp dimensions, colors, shapes, borders)
 * from Jetpack Compose PSI AST expressions.
 */
object ComposeValueParser {

    // TODO: An official source/specification for standard Compose Color companion values
    // (androidx.compose.ui.graphics.Color) should be verified and referenced to update and expand this table.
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
     * Extracts a numeric dp value from expressions like `16.dp`, `8.5.dp`, or numeric literals.
     */
    fun extractDp(expr: KtExpression?): Float {
        if (expr == null) return 0f

        // Case 1: Dot-qualified extension: 16.dp or 16.5.dp
        if (expr is KtDotQualifiedExpression) {
            val selectorText = expr.selectorExpression?.text
            if (selectorText == "dp") {
                val receiver = expr.receiverExpression
                return receiver.text.toFloatOrNull() ?: 0f
            }
        }

        // Case 2: Constant literal: 16 or 16f
        if (expr is KtConstantExpression) {
            return expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull() ?: 0f
        }

        return 0f
    }

    /**
     * Extracts a literal ARGB color from expressions like `Color.White`, `Color.Black`,
     * `Color(0xFF1E88E5)`, or `Color(r, g, b, a)`.
     */
    fun extractColor(expr: KtExpression?): ColorValue.Literal? {
        if (expr == null) return null

        // Case 1: Dot-qualified Color reference: Color.White or androidx.compose.ui.graphics.Color.White
        if (expr is KtDotQualifiedExpression) {
            val receiverText = expr.receiverExpression.text
            val selectorText = expr.selectorExpression?.text
            if (receiverText.endsWith("Color") && selectorText != null) {
                val hex = STANDARD_COLORS[selectorText]
                if (hex != null) return ColorValue.Literal(hex)
            }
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
                        val hex = text.substring(2)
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

        return null
    }

    private fun parseColorComponent(expr: KtExpression?): Int? {
        if (expr == null) return null
        val text = expr.text.removeSuffix("f").removeSuffix("F")

        // Handle float literals (e.g. 1.0f or 0.5)
        val floatVal = text.toFloatOrNull()
        if (floatVal != null && (expr.text.endsWith("f") || expr.text.endsWith("F") || expr.text.contains("."))) {
            return (floatVal * 255f).toInt().coerceIn(0, 255)
        }

        // Handle integer literals (e.g. 255, 128)
        return text.toIntOrNull()?.coerceIn(0, 255)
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
            val color = extractColor(colorExpr) ?: ColorValue.TokenRef(colorExpr?.text.orEmpty())

            return BorderStroke(widthDp = widthDp, color = color)
        }

        return null
    }
}
