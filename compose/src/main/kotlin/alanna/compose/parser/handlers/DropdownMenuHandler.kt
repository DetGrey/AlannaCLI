package alanna.compose.parser.handlers

import alanna.compose.parser.Material3Defaults
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Call handler for Jetpack Compose dropdown popup containers (`DropdownMenu`, `ExposedDropdownMenu`).
 *
 * Statically closed menus (`expanded = false`) emit no nodes. Menus fixed to `expanded = true` emit
 * a required overlay container (`isOverlay = true, isOptional = false`). Dynamically controlled menus
 * (`expanded = isOpen`) emit an optional overlay container (`isOverlay = true, isOptional = true`) so
 * the diff engine can pair them when Figma shows the open menu and skip them cleanly otherwise.
 */
class DropdownMenuHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = POPUP_CALLEES

    /**
     * Transforms a dropdown menu call into an overlay [ContainerNode] unless `expanded` is
     * statically fixed to `false`.
     *
     * @param call The dropdown call expression AST node.
     * @param location Precise 1-based source location of the call.
     * @param context Active transformation context carrying in-scope declarations.
     * @return Vertical overlay [ContainerNode] wrapping menu items, or an empty list when closed.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()
        val expandedState = resolveExpandedState(call, context)
        if (expandedState == ExpandedState.FALSE) return emptyList()

        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(Material3Defaults.MenuItem.CONTAINER_COLOR)))

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                spacing = IrValue.Unknown(MENU_SPACING_REASON),
                padding = IrValue.Unknown(MENU_PADDING_REASON),
                children = HandlerExtractionUtils.extractChildren(call, context),
                style = StyleProperties(background = background),
                sourceLocation = location,
                name = calleeName,
                isOverlay = true,
                isOptional = expandedState != ExpandedState.TRUE
            )
        )
    }

    private enum class ExpandedState { TRUE, FALSE, DYNAMIC }

    companion object {
        private val POPUP_CALLEES: Set<String> = setOf("DropdownMenu", "ExposedDropdownMenu")
        private const val MENU_SPACING_REASON = "Dropdown menu item spacing is managed by Material 3"
        private const val MENU_PADDING_REASON = "Dropdown menu vertical padding is managed by Material 3"

        /**
         * Returns `true` when [call] invokes a supported dropdown popup whose `expanded` argument
         * is not statically fixed to `true` (so it does not participate in the anchor's flow layout).
         *
         * @param call Direct child call expression inside a container block.
         * @param context Active transformation context for resolving local `val` or parameter bindings.
         * @return `true` if [call] is a closed or dynamically toggled dropdown popup.
         */
        internal fun isClosedPopupCall(call: KtCallExpression, context: TransformContext): Boolean {
            val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return false
            if (calleeName !in POPUP_CALLEES) return false
            return resolveExpandedState(call, context) != ExpandedState.TRUE
        }

        /** Resolves `expanded` on [call] to literal `TRUE`, literal `FALSE`, or `DYNAMIC`. */
        private fun resolveExpandedState(call: KtCallExpression, context: TransformContext): ExpandedState {
            val expandedExpr = PsiExpressionUtils.findArgumentExpression(call, "expanded", positionalIndex = 0)
                ?: return ExpandedState.DYNAMIC
            val resolved = resolveBooleanExpression(expandedExpr, context)
            return when ((resolved as? KtConstantExpression)?.text) {
                "true" -> ExpandedState.TRUE
                "false" -> ExpandedState.FALSE
                else -> ExpandedState.DYNAMIC
            }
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
