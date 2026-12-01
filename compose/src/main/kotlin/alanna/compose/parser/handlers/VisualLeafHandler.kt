package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractSemanticColor
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Call handler for graphical visual leaf nodes in Jetpack Compose:
 * `Spacer`, `Icon`, `Divider`, `HorizontalDivider`, `VerticalDivider`, `Image`,
 * and selection controls (`Checkbox`, `TriStateCheckbox`, `RadioButton`, `Switch`).
 */
class VisualLeafHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Spacer",
        "Icon",
        "Divider",
        "HorizontalDivider",
        "VerticalDivider",
        "Image",
        "Canvas",
        "LinearProgressIndicator",
        "CircularProgressIndicator",
        "Checkbox",
        "TriStateCheckbox",
        "RadioButton",
        "Switch"
    )

    /**
     * Reads a visual leaf. Material `HorizontalDivider` defaults to full-width horizontal sizing (`FILL`)
     * unless overridden by an explicit modifier (RC-24), and `Icon` calls also extract their foreground
     * `tint` color (A.23 Tier 2).
     *
     * @param call Kotlin PSI call expression for the leaf composable.
     * @param location 1-based source location of the call.
     * @param context Active transformation context carrying declarations and theme tokens.
     * @return Single-element list containing the extracted [LeafNode], or empty list if unsupported.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val kind = when (calleeName) {
            "Spacer" -> LeafKind.SPACER
            "Icon", "Checkbox", "TriStateCheckbox", "RadioButton", "Switch" -> LeafKind.ICON
            "Divider", "HorizontalDivider", "VerticalDivider" -> LeafKind.DIVIDER
            "Image" -> LeafKind.IMAGE
            else -> LeafKind.GENERIC
        }

        val tint = if (calleeName == "Icon") {
            extractIconTint(call, context)
        } else {
            IrValue.Absent
        }
        val constraints = if (calleeName == "HorizontalDivider") {
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        } else {
            SizingConstraints()
        }

        return listOf(
            LeafNode(
                kind = kind,
                tint = tint,
                name = calleeName,
                sourceLocation = location,
                constraints = constraints
            )
        )
    }

    /**
     * Extracts the foreground `tint` argument from a Compose `Icon(...)` call (A.23 Tier 2).
     *
     * - Omitted `tint` or `LocalContentColor.current` -> [IrValue.Unknown] (inherited at runtime).
     * - `Color.Unspecified` -> [IrValue.Absent] (tinting explicitly disabled).
     * - Literal colors (including `.copy(alpha = ...)`) and theme/color references -> [IrValue.Known].
     */
    private fun extractIconTint(call: KtCallExpression, context: TransformContext): IrValue<ColorValue> {
        val arg = PsiExpressionUtils.findArgumentExpression(call, "tint", positionalIndex = 3)
            ?: return IrValue.Unknown("Icon tint is inherited from LocalContentColor")
        val expr = resolveLocalColor(arg, context)

        return when (expr.text) {
            in UNSPECIFIED_COLORS -> IrValue.Absent
            in LOCAL_CONTENT_COLORS -> IrValue.Unknown("Icon tint is inherited from LocalContentColor")
            else -> extractSemanticColor(expr, context.themeTokens, context.effectiveDeclarations)
                .knownOrUnknown("Icon tint could not be read")
        }
    }

    /**
     * Follows one local immutable `val` or bound parameter initializer if [expr] is a simple variable reference.
     *
     * @param expr Raw color argument expression passed to `Icon`.
     * @param context Active transformation context carrying effective declarations.
     * @return Resolved initializer expression, or [expr] when no binding exists.
     */
    private fun resolveLocalColor(expr: KtExpression, context: TransformContext): KtExpression {
        if (expr !is KtNameReferenceExpression) return expr
        val resolved = context.effectiveDeclarations[expr.getReferencedName()]
            ?: PsiExpressionUtils.resolveLocalValInitializer(expr)
            ?: return expr
        return KtPsiUtil.deparenthesize(resolved) ?: resolved
    }

    private companion object {
        val UNSPECIFIED_COLORS = setOf(
            "Color.Unspecified",
            "androidx.compose.ui.graphics.Color.Unspecified"
        )
        val LOCAL_CONTENT_COLORS = setOf(
            "LocalContentColor.current",
            "androidx.compose.material3.LocalContentColor.current",
            "androidx.compose.material.LocalContentColor.current"
        )
    }
}
