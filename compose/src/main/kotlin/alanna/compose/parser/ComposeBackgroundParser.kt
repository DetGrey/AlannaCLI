package alanna.compose.parser

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty

// A background call with no paint argument is unverified.
internal fun extractBackgroundPaint(expression: KtExpression?): BackgroundStyle =
    expression?.let { extractPaint(it, resolveReference = true) }
        ?: BackgroundStyle.Unverified("Background paint is missing")

private fun extractPaint(expression: KtExpression, resolveReference: Boolean): BackgroundStyle {
    if (expression is KtParenthesizedExpression) {
        return expression.expression?.let { extractPaint(it, resolveReference) }
            ?: BackgroundStyle.Unverified("Background paint is missing")
    }

    ComposeValueParser.extractColorLiteral(expression)?.let { return BackgroundStyle.Solid(it) }

    if (expression is KtDotQualifiedExpression) {
        val selector = expression.selectorExpression
        val receiver = expression.receiverExpression
        // Keep the theme token so theme folding can attach light and dark palette values.
        if (selector is KtNameReferenceExpression && receiver.text in setOf(
                "MaterialTheme.colorScheme",
                "androidx.compose.material3.MaterialTheme.colorScheme"
            )
        ) {
            return BackgroundStyle.Solid(ColorValue.TokenRef(selector.getReferencedName()))
        }
        if (selector is KtCallExpression && PsiExpressionUtils.unpackName(selector) == "copy") {
            val base = extractPaint(receiver, resolveReference)
            return if (base is BackgroundStyle.Solid) applyAlphaOverride(base, selector) else base
        }
    }

    if (isBrushExpression(expression)) {
        return BackgroundStyle.Unverified("Brush background is unsupported")
    }

    if (resolveReference) {
        val property = resolveSameFileDeclaration(expression) as? KtProperty
        // Mutable, custom getter, and overridable properties can return a different paint at runtime.
        val initializer = property?.takeUnless {
            it.isVar || it.getter != null || it.hasModifier(KtTokens.OPEN_KEYWORD)
        }?.initializer
        // Inspect one initializer without following a second property reference.
        if (initializer != null) return extractPaint(initializer, resolveReference = false)
    }
    return BackgroundStyle.Unverified("Background paint could not be resolved")
}

private fun applyAlphaOverride(base: BackgroundStyle.Solid, copyCall: KtCallExpression): BackgroundStyle {
    val arguments = copyCall.valueArguments
    if (arguments.isEmpty()) return base

    // Color.copy takes alpha as its first positional argument.
    val argument = arguments.singleOrNull()
    if (argument == null || PsiExpressionUtils.getArgumentName(argument) !in setOf(null, "alpha")) {
        return BackgroundStyle.Unverified("Color copy changes channels other than alpha")
    }

    val alpha = ComposeValueParser.extractFloat(argument.getArgumentExpression())
    if (alpha == null || alpha !in 0f..1f) {
        return BackgroundStyle.Unverified("Color alpha override could not be evaluated")
    }

    // Store the replacement alpha separately from the base color.
    return base.copy(alphaOverride = alpha)
}

private fun isBrushExpression(expression: KtExpression): Boolean {
    val call = PsiExpressionUtils.unpackCall(expression) ?: return false
    // SolidColor is a Brush even though its name describes a solid paint.
    if (PsiExpressionUtils.unpackName(call) == "SolidColor") return true

    val receiver = (expression as? KtDotQualifiedExpression)?.receiverExpression ?: return false
    return receiver.text in setOf("Brush", "androidx.compose.ui.graphics.Brush")
}

// Look up a name within this file. The caller can decide whether to search other files.
internal fun resolveSameFileDeclaration(reference: KtExpression): KtNamedDeclaration? = when (reference) {
    is KtNameReferenceExpression -> visibleDeclaration(reference)
    is KtDotQualifiedExpression -> {
        // Resolve qualified names such as Palette.badge through an object or companion in the same file.
        val name = (reference.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
        val members = when (val owner = resolveSameFileDeclaration(reference.receiverExpression)) {
            is KtObjectDeclaration -> owner.declarations
            is KtClass -> owner.companionObjects.singleOrNull()?.declarations.orEmpty()
            else -> emptyList()
        }
        members.singleOrNull { (it as? KtNamedDeclaration)?.name == name } as? KtNamedDeclaration
    }
    else -> null
}

private fun visibleDeclaration(reference: KtNameReferenceExpression): KtNamedDeclaration? {
    val name = reference.getReferencedName()
    val offset = reference.textRange.startOffset
    // Walk outward from the reference so a nearer declaration can shadow an outer one.
    for (scope in generateSequence(reference.parent) { it.parent }) {
        val declarations: List<KtDeclaration> = when (scope) {
            // Only consider local declarations whose statements end before this reference.
            is KtBlockExpression -> scope.statements.filterIsInstance<KtDeclaration>()
                .filter { it.textRange.endOffset <= offset }
            is KtFunction -> scope.valueParameters
            is KtForExpression -> listOfNotNull(scope.loopParameter, scope.destructuringDeclaration)
            is KtCatchClause -> listOfNotNull(scope.catchParameter)
            is KtClassBody -> scope.declarations + (scope.parent as? KtClass)?.primaryConstructorParameters.orEmpty()
            is KtFile -> scope.declarations
            else -> continue
        }
        val matches = declarations.flatMap { declaration ->
            when (declaration) {
                // Destructuring introduces an individual name for each entry.
                is KtDestructuringDeclaration -> declaration.entries
                is KtParameter -> declaration.destructuringDeclaration?.entries ?: listOf(declaration)
                is KtNamedDeclaration -> listOf(declaration)
                else -> emptyList()
            }
        }.filter { it.name == name }
        if (matches.isNotEmpty()) {
            // Use the latest preceding match in a block and require a unique match in other scopes.
            return if (scope is KtBlockExpression) matches.last() else matches.singleOrNull()
        }
    }
    return null
}
