package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.Material3Defaults
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for styled containers in Jetpack Compose: `Card`, `ElevatedCard`, `OutlinedCard`, and `Surface`.
 * Extracts visual styling properties (`shape`, `colors`, `border`) and maps them into a canonical
 * [ContainerNode] with [StyleProperties].
 */
class StyledContainerHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Card",
        "ElevatedCard",
        "OutlinedCard",
        "Surface"
    )

    /**
     * Reads a styled container such as `Surface` or `Card` with its children and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val children = HandlerExtractionUtils.extractChildren(call, context)

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName,
                role = ContainerRole.SURFACE
            )
        )
    }

    /**
     * Reads shape, border, and background from the container and supplies supported defaults.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = defaultCornerRadiusForContainer(calleeName, context.material3)
        )

        // `CardDefaults.outlinedCardBorder()`: 1dp `outlineVariant` (see docs/material3-defaults.md).
        val defaultBorder = if (calleeName == "OutlinedCard") {
            IrValue.Known(BorderStroke(context.material3.outline.widthDp, ColorValue.TokenRef(context.material3.card.borderColor)))
        } else {
            IrValue.Absent
        }
        val border = HandlerExtractionUtils.extractBorder(
            call = call,
            defaultBorder = defaultBorder,
            themeTokens = context.themeTokens,
            localDeclarations = context.effectiveDeclarations
        )

        val background = extractBackground(call, calleeName, context)

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border,
            elevationDp = extractElevation(call, calleeName)
        )
    }

    /**
     * Reads `Surface(color = ...)` or the container color inside a card's colors argument.
     *
     * @param call Container composable call expression.
     * @param calleeName Resolved Compose primitive name.
     * @param context Active transformation context carrying effective declarations.
     * @return Parsed [BackgroundStyle] wrapped in [IrValue].
     */
    private fun extractBackground(
        call: KtCallExpression,
        calleeName: String,
        context: TransformContext
    ): IrValue<BackgroundStyle> {
        if (calleeName == "Surface") {
            val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color")
            return colorExpr?.let { extractBackgroundPaint(it, context.effectiveDeclarations) }
                ?: IrValue.Unknown("Surface color comes from the component")
        }

        return HandlerExtractionUtils.extractContainerColor(
            call = call,
            defaultReason = "Card color comes from the component",
            allowedFactoryCalls = setOf("cardColors", "elevatedCardColors", "outlinedCardColors"),
            localDeclarations = context.effectiveDeclarations
        )
    }

    /**
     * Extracts the geometric shadow elevation. A card's elevation can depend on its state.
     */
    private fun extractElevation(call: KtCallExpression, calleeName: String): IrValue<Float> {
        if (calleeName == "Surface") {
            val argument = PsiExpressionUtils.findArgument(call, "shadowElevation")
                ?: return IrValue.Known(0f)
            return ComposeValueParser.extractDp(argument.getArgumentExpression())
        }
        return IrValue.Unknown("Card elevation comes from component state")
    }

    private fun defaultCornerRadiusForContainer(calleeName: String, defaults: Material3Defaults): CornerRadius {
        return when (calleeName) {
            "Card", "ElevatedCard", "OutlinedCard" -> CornerRadius.all(defaults.card.cornerRadiusDp)
            "Surface" -> CornerRadius.all(0f)
            else -> CornerRadius.all(0f)
        }
    }
}
