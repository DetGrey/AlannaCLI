package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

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
        val expandedState = resolveExpandedState(call, context)
        if (expandedState == ExpandedState.FALSE) return emptyList()

        val menuDefaults = context.material3.menuItem
        val background = PsiExpressionUtils.findArgumentExpression(call, "containerColor")
            ?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
            ?: IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(menuDefaults.containerColor)))
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = context.findThemeShape(menuDefaults.shape)
        )

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                spacing = IrValue.Unknown(MENU_SPACING_REASON),
                padding = IrValue.Unknown(MENU_PADDING_REASON),
                children = HandlerExtractionUtils.extractChildren(call, context),
                style = StyleProperties(background = background, cornerRadius = cornerRadius),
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
            return when (ComposeValueParser.resolveBoolean(expandedExpr, context.effectiveDeclarations)) {
                true -> ExpandedState.TRUE
                false -> ExpandedState.FALSE
                null -> ExpandedState.DYNAMIC
            }
        }

    }
}
