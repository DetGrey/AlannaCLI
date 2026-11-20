package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeValueParser
import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.compose.parser.extractBackgroundPaint
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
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
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val children = ChildExtractionUtils.extractChildren(call, context)

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        )
    }

    /**
     * Reads shape, border, and background from the container and supplies supported defaults.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        // 1. CornerRadius resolution (shape parameter)
        val shapeExpr = PsiExpressionUtils.findArgumentExpression(call, "shape")
        val cornerRadius = if (shapeExpr != null) {
            ComposeValueParser.extractCornerRadius(shapeExpr, context.themeTokens).knownOrUnknown("Shape could not be read")
        } else {
            IrValue.Known(defaultCornerRadiusFor(calleeName))
        }

        // 2. Border resolution (border parameter)
        val borderExpr = PsiExpressionUtils.findArgumentExpression(call, "border")
        val border = if (borderExpr != null) {
            if (borderExpr.text == "null") IrValue.Absent
            else ComposeValueParser.extractBorder(borderExpr).knownOrUnknown("Border could not be read")
        } else if (calleeName == "OutlinedCard") {
            // Material 3 OutlinedCard defaults to a 1dp outline token border
            IrValue.Known(BorderStroke(1f, ColorValue.TokenRef("outline")))
        } else {
            IrValue.Absent
        }

        // 3. Background color resolution (color / colors parameter)
        val background = extractBackground(call, calleeName)

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border,
            elevationDp = readElevation(call, calleeName)
        )
    }

    /**
     * Reads `Surface(color = ...)` or the container color inside a card's colors argument.
     */
    private fun extractBackground(call: KtCallExpression, calleeName: String): IrValue<BackgroundStyle> {
        if (calleeName == "Surface") {
            val colorExpr = PsiExpressionUtils.findArgumentExpression(call, "color")
            return colorExpr?.let(::extractBackgroundPaint) ?: IrValue.Unknown("Surface color comes from the component")
        }

        // Card / ElevatedCard / OutlinedCard: check colors parameter
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
            ?: return IrValue.Unknown("Card color comes from the component")
        val colorsCall = PsiExpressionUtils.unpackCall(colorsExpr)
        if (PsiExpressionUtils.unpackName(colorsCall) !in setOf("cardColors", "elevatedCardColors", "outlinedCardColors")) {
            return IrValue.Unknown("Card container color could not be read")
        }

        val containerColorExpr = colorsCall?.let {
            PsiExpressionUtils.findArgumentExpression(it, "containerColor", positionalIndex = 0)
        }
        return containerColorExpr?.let(::extractBackgroundPaint) ?: IrValue.Unknown("Card color comes from the component")
    }

    /**
     * Reads the geometric shadow elevation. A card's elevation can depend on its state.
     */
    private fun readElevation(call: KtCallExpression, calleeName: String): IrValue<Float> {
        if (calleeName == "Surface") {
            val argument = PsiExpressionUtils.findArgument(call, "shadowElevation")
                ?: return IrValue.Known(0f)
            return ComposeValueParser.extractDp(argument.getArgumentExpression())
        }
        return IrValue.Unknown("Card elevation comes from component state")
    }

    private fun defaultCornerRadiusFor(calleeName: String): CornerRadius {
        return when (calleeName) {
            "Card", "ElevatedCard", "OutlinedCard" -> CornerRadius.all(12f) // Material 3 card default
            "Surface" -> CornerRadius.all(0f)
            else -> CornerRadius.all(0f)
        }
    }
}
