package alanna.compose.parser.values

import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.values.ComposeColorParser.extractVisualColor
import alanna.core.ir.BorderStroke
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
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

/**
 * Utility functions for parsing literal values (dp dimensions, numbers, shapes, borders)
 * from Jetpack Compose PSI AST expressions.
 */
object ComposeValueParser {

    /** Corners rounded by half the shortest side or more give a pill, or a circle when the sides are equal. */
    private const val MIN_FULLY_ROUND_PERCENT = 50

    /** The corner arguments of `RoundedCornerShape`, in constructor order. */
    private val CORNER_ARGUMENTS = listOf("topStart", "topEnd", "bottomEnd", "bottomStart")

    /** Ends the name of a corner given in percent, e.g. `topStartPercent`. */
    private const val PERCENT_SUFFIX = "Percent"

    private val PERCENT_CORNER = IrValue.Unknown("Corner percentage depends on the layout bounds")
    private val UNKNOWN_CORNER = IrValue.Unknown("Corner argument is not known")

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
                resolveBoolean(PsiExpressionUtils.findValue(source, locals), locals, depth + 1)
            }
            else -> null
        }
    }

    /**
     * Usual dp values for common spacing token names in an app's own theme, e.g. `AppSpacing.medium`
     * is usually 16dp. These are a naming convention on the 8dp grid, not Material 3 values: Material 3
     * has no spacing tokens. A value is only looked up when the token cannot be read from the project's
     * theme, and it is only shown as a suggestion in a warning, never compared (FR-10, FR-11).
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
     * Returns the corner radius of a theme shape such as `large`: the project's own value, or the Material 3
     * default when the theme does not set it.
     *
     * @param name Shape token name, e.g. `large` from `MaterialTheme.shapes.large`.
     * @param shapes Default theme shapes of the project's Material 3 version.
     * @return The corner radius, or null when [name] is not a theme shape, or when the theme sets it to a value
     *   that could not be read, e.g. `Shapes(large = CutCornerShape(4.dp))`.
     */
    internal fun findThemeShape(name: String, themeTokens: ThemeTokensMap, shapes: Material3Defaults.Shapes): CornerRadius? =
        if (name in themeTokens.unreadableShapes) null else themeTokens.shapes[name] ?: standardShapeToken(name, shapes)

    /**
     * Returns the corner radius of a standard Material 3 shape token such as `large`, used as fallback
     * when the theme does not define the shape (FR-15, Rule 3).
     *
     * @param name Shape token name, e.g. `large` from `MaterialTheme.shapes.large`.
     * @param shapes Default theme shapes of the project's Material 3 version.
     * @return The token's corner radius, or null when [name] is not a standard shape token.
     */
    private fun standardShapeToken(name: String, shapes: Material3Defaults.Shapes): CornerRadius? = when (name) {
        "extraSmall" -> CornerRadius.all(shapes.extraSmallDp)
        "small" -> CornerRadius.all(shapes.smallDp)
        "medium" -> CornerRadius.all(shapes.mediumDp)
        "large" -> CornerRadius.all(shapes.largeDp)
        "extraLarge" -> CornerRadius.all(shapes.extraLargeDp)
        "full" -> CornerRadius.Circular
        else -> null
    }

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
        /**
         * An operand with a dp unit, e.g. `16.dp`.
         */
        data class Dim(val value: DimensionValue.Literal) : ArithmeticOperand
        /**
         * A unitless factor, e.g. the `2` in `16.dp * 2`.
         */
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
        val scalar = extractFloat(expr, localDeclarations)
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

        return when (expr) {
            // Case 0: Binary arithmetic expression (e.g. 16.dp + 8.dp, 8.dp * 2)
            is KtBinaryExpression -> extractArithmeticDimension(expr, localDeclarations, visited, dimensionTokens)
            // Case 1 and 2: `16.dp` or a token such as `Spacing.medium`
            is KtDotQualifiedExpression -> extractQualifiedDimension(expr, localDeclarations)
            // Case 3: Constant numeric literal: 16 or 16f
            is KtConstantExpression -> expr.text.removeSuffix("f").removeSuffix("F").toFloatOrNull()
                ?.let { DimensionValue.Literal(it) }
            // Case 4: Identifier reference (e.g. smallPadding or local val)
            is KtNameReferenceExpression -> extractReferencedDimension(expr, localDeclarations, visited, dimensionTokens)
            else -> null
        }
    }

    /**
     * Computes a dimension from arithmetic such as `16.dp + 8.dp` or `8.dp * 2`.
     * Only unit-aware operations are supported, and division by zero gives null.
     */
    private fun extractArithmeticDimension(
        expr: KtBinaryExpression,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>,
        dimensionTokens: Map<String, Float>
    ): DimensionValue? {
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

    /**
     * Reads a dot-qualified dimension: a literal such as `16.dp`, `16.5.dp` or `(-4).dp`, or a token
     * reference such as `LifeTogetherTokens.spacing.small`.
     */
    private fun extractQualifiedDimension(
        expr: KtDotQualifiedExpression,
        localDeclarations: Map<String, KtExpression>
    ): DimensionValue? {
        if (expr.selectorExpression?.text == "dp") {
            val value = extractFloat(expr.receiverExpression, localDeclarations)
            if (value != null) return DimensionValue.Literal(value)
        }

        // Case 2: Dot-qualified token reference (e.g. LifeTogetherTokens.spacing.small, Spacing.medium)
        if (expr.selectorExpression !is KtNameReferenceExpression) return null
        val tokenName = extractTokenName(expr)
        val suggestedDp = STANDARD_SPACING_TOKENS[tokenName.lowercase()]

        return DimensionValue.TokenRef(
            name = tokenName,
            suggestedDp = suggestedDp
        )
    }

    /**
     * Reads a dimension named by an identifier, e.g. `smallPadding`. A local `val` or a parameter bound at
     * an inlined call site is followed to its value; any other name becomes a token reference.
     */
    private fun extractReferencedDimension(
        expr: KtNameReferenceExpression,
        localDeclarations: Map<String, KtExpression>,
        visited: Set<String>,
        dimensionTokens: Map<String, Float>
    ): DimensionValue? {
        val name = PsiExpressionUtils.extractIdentifierName(expr) ?: return null
        // Reject unbound dynamic parameters (e.g. `height: Dp`), while allowing parameters bound at inlined call sites.
        if (
            PsiExpressionUtils.resolveSameFileDeclaration(expr) is KtParameter &&
            !localDeclarations.containsKey(name)
        ) {
            return null
        }
        // First check local variable / bound parameter declarations table
        if (localDeclarations.containsKey(name)) {
            val resolved = PsiExpressionUtils.findValue(expr, localDeclarations)
            return if (resolved != null && name !in visited) {
                extractDimension(resolved, localDeclarations, visited + name, dimensionTokens)
            } else null
        }

        val suggestedDp = STANDARD_SPACING_TOKENS[name.lowercase()]
        return DimensionValue.TokenRef(
            name = name,
            suggestedDp = suggestedDp
        )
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
            val resolved = PsiExpressionUtils.findValue(unwrapped, localDeclarations)
            if (resolved != null) {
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
     * @param declarations Named values visible at the call, used to follow a name one step.
     * @return Parsed [Int] value, or `null` if [expression] is not an integer constant.
     */
    internal fun extractIntegerLiteral(expression: KtExpression?, declarations: Map<String, KtExpression>): Int? {
        val literal = expression?.let { PsiExpressionUtils.resolveValue(it, declarations) } as? KtConstantExpression ?: return null
        val text = literal.text.replace("_", "")
        return when {
            text.startsWith("0x", ignoreCase = true) -> text.drop(2).toIntOrNull(16)
            text.startsWith("0b", ignoreCase = true) -> text.drop(2).toIntOrNull(2)
            else -> text.toIntOrNull()
        }
    }

    /**
     * Extracts the terminal token identifier from a dot-qualified expression, unwrapping trailing `.copy(...)` calls.
     *
     * @param expr Dot-qualified token expression such as `MaterialTheme.colorScheme.primary` or `primary.copy(alpha = 0.5f)`.
     * @return Token identifier name (e.g. `"primary"` or `"small"`).
     */
    internal fun extractTokenName(expr: KtDotQualifiedExpression): String {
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
     * @param material3 Material 3 default values of the project's version, used for theme shapes the
     * theme does not define, e.g. `MaterialTheme.shapes.large`.
     * @return Resolved [CornerRadius], or null if unsupported.
     */
    fun extractCornerRadius(
        expr: KtExpression?,
        themeTokens: ThemeTokensMap = ThemeTokensMap(),
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        followReference: Boolean = true,
        material3: Material3Defaults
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
            return parseRoundedCornerShape(shapeCall, localDeclarations)
        }

        // Case 3 and 4: Shape token, e.g. MaterialTheme.shapes.large, AppShapes.large or CardShape
        val token = resolveShapeToken(unwrapped, themeTokens, material3.shapes)
        if (token != null) return token

        // Case 5: A named shape in the same file, e.g. `private val IconShape = RoundedCornerShape(7.dp)`,
        // or a shape parameter bound to its call-site argument. Followed once.
        if (unwrapped is KtNameReferenceExpression && followReference) {
            val value = namedShapeValue(unwrapped, localDeclarations) ?: return null
            return extractCornerRadius(value, themeTokens, localDeclarations, followReference = false, material3 = material3)
        }

        return null
    }

    /**
     * Reads the corners of `RoundedCornerShape(16.dp)` or `RoundedCornerShape(topStart = 8.dp, ...)`.
     * Corners that are not given are 0 dp. `RoundedCornerShape(50)` and `RoundedCornerShape(percent = 50)` are the
     * same shape as `CircleShape`. Any other percentage is unknown, because it depends on the size of the element.
     * All corners are unknown when an argument has a name that is not known.
     *
     * @param shapeCall The `RoundedCornerShape(...)` call.
     * @param declarations Named values visible at the call, so `RoundedCornerShape(radius)` can be read.
     * @return The corner radius, or null for `RoundedCornerShape()` without arguments.
     */
    private fun parseRoundedCornerShape(shapeCall: KtCallExpression, declarations: Map<String, KtExpression>): CornerRadius? {
        val args = shapeCall.valueArguments
        if (args.isEmpty()) return null

        // Subcase 2A: Single uniform radius argument: RoundedCornerShape(16.dp)
        if (args.size == 1 && (args.first().getArgumentName() == null ||
                    args.first().getArgumentName()?.asName?.asString() in setOf("size", "all", "corner", "percent"))) {
            val radius = args.first().getArgumentExpression()
            if (isFullyRoundPercent(radius, declarations)) return CornerRadius.Circular
            val isPercent = args.first().getArgumentName()?.asName?.asString() == "percent"
            val radiusDp = if (isPercent) PERCENT_CORNER else extractCornerDp(radius, declarations)
            return CornerRadius(radiusDp, radiusDp, radiusDp, radiusDp)
        }

        // Subcase 2B: Individual corner arguments. Unnamed arguments follow the constructor order.
        val corners = MutableList<IrValue<Float>>(CORNER_ARGUMENTS.size) { CornerRadius.ZERO_DP }
        for ((position, arg) in args.withIndex()) {
            val name = arg.getArgumentName()?.asName?.asString()
            val corner = if (name == null) position else CORNER_ARGUMENTS.indexOf(name.removeSuffix(PERCENT_SUFFIX))
            if (corner !in corners.indices) return CornerRadius(UNKNOWN_CORNER, UNKNOWN_CORNER, UNKNOWN_CORNER, UNKNOWN_CORNER)
            val isPercent = name?.endsWith(PERCENT_SUFFIX) == true
            corners[corner] = if (isPercent) PERCENT_CORNER else extractCornerDp(arg.getArgumentExpression(), declarations)
        }
        val (topStart, topEnd, bottomEnd, bottomStart) = corners
        return CornerRadius(topStart, topEnd, bottomEnd, bottomStart)
    }

    /**
     * Returns `true` when [expr] is a whole number of at least [MIN_FULLY_ROUND_PERCENT], as in
     * `RoundedCornerShape(50)`. A number with an `f`, as in `RoundedCornerShape(50f)`, is pixels.
     */
    private fun isFullyRoundPercent(expr: KtExpression?, declarations: Map<String, KtExpression>): Boolean {
        val number = expr?.let { PsiExpressionUtils.resolveValue(it, declarations) } as? KtConstantExpression
        val percent = number?.text?.toIntOrNull() ?: return false
        return percent >= MIN_FULLY_ROUND_PERCENT
    }

    /**
     * Looks up a shape token in the theme or the Material defaults: a member of a shapes holder such as
     * `MaterialTheme.shapes.large` or `AppShapes.large`, or a plain name such as `CardShape`.
     *
     * @param shapes Default theme shapes of the project's Material 3 version.
     * @return The token's corner radius, or null when the expression is not a known shape token.
     */
    private fun resolveShapeToken(unwrapped: KtExpression, themeTokens: ThemeTokensMap, shapes: Material3Defaults.Shapes): CornerRadius? {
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
                    val resolved = findThemeShape(selectorName, themeTokens, shapes)
                    if (resolved != null) return resolved
                }
            }
        }

        // Case 4: Direct reference to a named shape token or shape property (e.g. CardShape)
        if (unwrapped is KtNameReferenceExpression) {
            val tokenName = unwrapped.getReferencedName()
            return findThemeShape(tokenName, themeTokens, shapes)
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
        PsiExpressionUtils.findValue(reference, localDeclarations)?.let { return it }
        val property = PsiExpressionUtils.resolveSameFileDeclaration(reference) as? KtProperty ?: return null
        return if (PsiExpressionUtils.hasFixedValue(property)) property.initializer else null
    }

    /**
     * Reads a dp corner radius from [expr]. Bare numeric literals such as `RoundedCornerShape(50)`
     * invoke Compose's percentage overload rather than dp, so they yield [IrValue.Unknown].
     *
     * @param expr The corner radius argument expression.
     * @param declarations Named values visible at the call.
     * @return [IrValue.Known] with non-negative dp, or [IrValue.Unknown] for percentages or negative values.
     */
    private fun extractCornerDp(expr: KtExpression?, declarations: Map<String, KtExpression>): IrValue<Float> {
        val radius = expr?.let { PsiExpressionUtils.resolveValue(it, declarations) }
        // Bare numbers in RoundedCornerShape(50) denote percentage corners requiring runtime layout bounds.
        if (radius is KtConstantExpression) return PERCENT_CORNER
        val dp = extractDp(radius, declarations)
        return if (dp is IrValue.Known && dp.value < 0f) IrValue.Unknown("Corner radius is invalid") else dp
    }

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

        val borderCall = PsiExpressionUtils.extractCallExpression(PsiExpressionUtils.resolveValue(expr, localDeclarations))
        if (borderCall != null && PsiExpressionUtils.extractIdentifierName(borderCall) == "BorderStroke") {
            val widthExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "width", positionalIndex = 0)
            val colorExpr = PsiExpressionUtils.findArgumentExpression(borderCall, "color", positionalIndex = 1)

            val widthDp = extractDp(widthExpr?.let { PsiExpressionUtils.resolveValue(it, localDeclarations) }, localDeclarations)
            val color = extractVisualColor(colorExpr, themeTokens, localDeclarations)

            return BorderStroke(widthDp = widthDp, color = color)
        }

        return null
    }
}
