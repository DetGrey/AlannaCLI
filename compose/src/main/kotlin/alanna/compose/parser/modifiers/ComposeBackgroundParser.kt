package alanna.compose.parser.modifiers

import alanna.compose.parser.values.ColorCopy
import alanna.compose.parser.values.ComposeColorParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil

// A background call with no readable paint argument still declares a background.
/**
 * Reads a Compose background paint such as `Color.Red` or a theme token (including 1-hop
 * local aliases like `val colors = MaterialTheme.colorScheme`).
 * Returns unknown when the paint cannot be read or the expression is missing.
 */
internal fun extractBackgroundPaint(
    expression: KtExpression?,
    localDeclarations: Map<String, KtExpression> = emptyMap()
): IrValue<BackgroundStyle> =
    expression?.let { extractPaint(it, resolveReference = true, localDeclarations = localDeclarations) }
        ?: IrValue.Unknown("Background paint is missing")

/**
 * Recognizes solid colors and theme tokens, including a `Color.copy(alpha = ...)` override.
 * Can follow one readable property initializer or bound inlined parameter when `resolveReference` is true.
 *
 * @param expression Background paint PSI expression.
 * @param resolveReference Whether a single-hop variable or parameter reference may be expanded.
 * @param localDeclarations Effective local `val` and bound parameter declarations in scope.
 * @return Resolved [BackgroundStyle.Solid] wrapped in [IrValue.Known], or [IrValue.Unknown] if unreadable.
 */
private fun extractPaint(
    expression: KtExpression,
    resolveReference: Boolean,
    localDeclarations: Map<String, KtExpression>
): IrValue<BackgroundStyle> {
    if (expression is KtParenthesizedExpression) {
        return expression.expression?.let { extractPaint(it, resolveReference, localDeclarations) }
            ?: IrValue.Unknown("Background paint is missing")
    }

    ComposeColorParser.extractColorLiteral(expression)?.let { return IrValue.Known(BackgroundStyle.Solid(it)) }

    if (expression is KtDotQualifiedExpression) {
        val selector = expression.selectorExpression
        val receiver = expression.receiverExpression
        // Keep the theme token so theme folding can attach light and dark palette values.
        if (selector is KtNameReferenceExpression &&
            ComposeColorParser.isMaterialColorSchemeReceiver(receiver, localDeclarations)
        ) {
            return IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(selector.getReferencedName())))
        }
    }

    ColorCopy.parse(expression, localDeclarations)?.let { copy ->
        val base = extractPaint(copy.base, resolveReference, localDeclarations)
        val solid = base.knownValue() as? BackgroundStyle.Solid ?: return base
        if (copy.changesOtherChannels) return IrValue.Unknown(ColorCopy.OTHER_CHANNELS_REASON)
        // An unreadable alpha is kept apart from the base color, which can still be compared.
        return if (copy.alpha is IrValue.Absent) base else IrValue.Known(solid.copy(alphaOverride = copy.alpha))
    }

    if (isBrushExpression(expression)) {
        return IrValue.Unknown("Brush background is unsupported")
    }

    if (resolveReference) {
        val declaration = PsiExpressionUtils.resolveSameFileDeclaration(expression)
        if (declaration != null) {
            // Allow single-hop lookup for immutable locals and explicitly bound inlined parameters
            // so a background passed to an inlined composable can be resolved from its call site.
            val initializer = when (declaration) {
                is KtProperty -> if (PsiExpressionUtils.hasFixedValue(declaration)) declaration.initializer else null
                is KtParameter -> {
                    val paramName = (expression as? KtNameReferenceExpression)?.getReferencedName()
                    val bound = if (paramName != null) localDeclarations[paramName] else null
                    if (bound != null && bound != expression) KtPsiUtil.deparenthesize(bound) ?: bound else null
                }
                else -> null
            }
            // Inspect one initializer without following a second property reference.
            if (initializer != null) {
                return extractPaint(initializer, resolveReference = false, localDeclarations = localDeclarations)
            }
            return IrValue.Unknown("Background paint could not be read")
        }
        val refName = (expression as? KtNameReferenceExpression)?.getReferencedName()
        val localDeclared = if (refName != null) localDeclarations[refName] else null
        if (localDeclared != null && localDeclared != expression) {
            return extractPaint(localDeclared, resolveReference = false, localDeclarations = localDeclarations)
        }
    }
    return IrValue.Unknown("Background paint could not be read")
}

private fun isBrushExpression(expression: KtExpression): Boolean {
    val call = PsiExpressionUtils.extractCallExpression(expression) ?: return false
    // SolidColor is a Brush even though its name describes a solid paint.
    if (PsiExpressionUtils.extractIdentifierName(call) == "SolidColor") return true

    val receiver = (expression as? KtDotQualifiedExpression)?.receiverExpression ?: return false
    return receiver.text in setOf("Brush", "androidx.compose.ui.graphics.Brush")
}
