package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Call handler for Jetpack Compose dropdown popup containers (`DropdownMenu`, `ExposedDropdownMenu`).
 *
 * Closed or dynamically controlled menus (`expanded = expanded` or `expanded = false`) render in a
 * separate popup window and are omitted from the enclosing trigger layout, while menus explicitly
 * fixed to `expanded = true` extract their menu items in a vertical container.
 */
class DropdownMenuHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = POPUP_CALLEES

    /**
     * Transforms a dropdown menu call into its vertical item container only when `expanded` is
     * statically fixed to `true`, returning an empty list for closed or dynamic popups.
     *
     * @param call The dropdown call expression AST node.
     * @param location Precise 1-based source location of the call.
     * @param context Active transformation context carrying in-scope declarations.
     * @return Vertical [ContainerNode] wrapping menu items when `expanded = true`, or an empty list.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()
        if (!isLiteralExpandedTrue(call, context)) return emptyList()

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = HandlerExtractionUtils.extractChildren(call, context),
                sourceLocation = location,
                name = calleeName
            )
        )
    }

    companion object {
        private val POPUP_CALLEES: Set<String> = setOf("DropdownMenu", "ExposedDropdownMenu")

        /**
         * Returns `true` when [call] invokes a supported dropdown popup whose `expanded` argument
         * is not statically fixed to `true` (so it emits no inline children in the anchor layout).
         *
         * @param call Direct child call expression inside a container block.
         * @param context Active transformation context for resolving local `val` or parameter bindings.
         * @return `true` if [call] is a closed or dynamically toggled dropdown popup.
         */
        internal fun isClosedPopupCall(call: KtCallExpression, context: TransformContext): Boolean {
            val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return false
            if (calleeName !in POPUP_CALLEES) return false
            return !isLiteralExpandedTrue(call, context)
        }

        /**
         * Checks whether the `expanded` argument on [call] resolves to the boolean literal `true`.
         */
        private fun isLiteralExpandedTrue(call: KtCallExpression, context: TransformContext): Boolean {
            val expandedExpr = PsiExpressionUtils.findArgumentExpression(call, "expanded", positionalIndex = 0)
                ?: return false
            val resolved = resolveBooleanExpression(expandedExpr, context)
            return (resolved as? KtConstantExpression)?.text == "true"
        }

        /**
         * Unwraps parentheses and resolves a simple identifier one hop via [TransformContext.effectiveDeclarations]
         * or a local immutable `val` initializer.
         */
        private fun resolveBooleanExpression(expr: KtExpression, context: TransformContext): KtExpression {
            val deparenthesized = KtPsiUtil.deparenthesize(expr) ?: expr
            if (deparenthesized !is KtNameReferenceExpression) return deparenthesized
            val bound = context.effectiveDeclarations[deparenthesized.getReferencedName()]
            val resolved = bound ?: PsiExpressionUtils.resolveLocalValInitializer(deparenthesized)
                ?: return deparenthesized
            return KtPsiUtil.deparenthesize(resolved) ?: resolved
        }
    }
}
