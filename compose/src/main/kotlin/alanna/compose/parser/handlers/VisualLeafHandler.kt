package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for graphical visual leaf nodes in Jetpack Compose:
 * `Spacer`, `Icon`, `Divider`, `HorizontalDivider`, `VerticalDivider`, and `Image`.
 */
class VisualLeafHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Spacer",
        "Icon",
        "Divider",
        "HorizontalDivider",
        "VerticalDivider",
        "Image"
    )

    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val kind = when (calleeName) {
            "Spacer" -> LeafKind.SPACER
            "Icon" -> LeafKind.ICON
            "Divider", "HorizontalDivider", "VerticalDivider" -> LeafKind.DIVIDER
            "Image" -> LeafKind.IMAGE
            else -> LeafKind.GENERIC
        }

        return listOf(
            LeafNode(
                kind = kind,
                name = calleeName,
                sourceLocation = location
            )
        )
    }
}
