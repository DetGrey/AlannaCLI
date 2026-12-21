package alanna.compose.parser.handlers

import alanna.compose.parser.PsiExpressionUtils
import alanna.compose.parser.TransformContext
import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for text input primitives in Jetpack Compose: `TextField` and `OutlinedTextField`.
 *
 * Maps input fields into canonical [ContainerNode] instances (or a [ChoiceNode] between filled and
 * empty states when `value` is dynamic and `label` is present), extracting leading and trailing
 * icon slots, label/value vertical grouping, placeholder text, and outline styling.
 */
class TextFieldHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "TextField",
        "OutlinedTextField",
        "SecureTextField",
        "OutlinedSecureTextField"
    )

    /**
     * Reads a text field into a container (or filled/empty choice) with its visible content and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        if (calleeName !in supportedCallees) return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val leadingIcons = HandlerExtractionUtils.extractSlot(call, "leadingIcon", context)
        val trailingIcons = HandlerExtractionUtils.extractSlot(call, "trailingIcon", context)
        val placeholderNodes = HandlerExtractionUtils.extractSlot(call, "placeholder", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
        val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "value", positionalIndex = 0)
        val staticValue = if (calleeName in SECURE_TEXT_FIELD_CALLEES) {
            null
        } else {
            PsiExpressionUtils.extractStringLiteral(valueExpr)
        }

        // Without a label, or with an explicitly empty literal value, emit the single-text layout.
        if (labelNodes.isEmpty() || staticValue == "") {
            val single = buildSingleTextContainer(
                calleeName, leadingIcons, placeholderNodes, labelNodes, staticValue, trailingIcons, style, location
            )
            return listOf(single)
        }

        // Static non-empty value with a label is always rendered as label above value.
        if (!staticValue.isNullOrEmpty()) {
            val valueNode = createValueTextNode(staticValue, TextSourceKind.LITERAL, location)
            return listOf(buildFilledContainer(calleeName, leadingIcons, labelNodes, valueNode, trailingIcons, style, location))
        }

        // Dynamic value with a label can match either a filled design (label + value) or an empty design.
        val valueNode = createValueTextNode(valueExpr?.text.orEmpty(), TextSourceKind.EXPRESSION, location)
        val filled = buildFilledContainer(calleeName, leadingIcons, labelNodes, valueNode, trailingIcons, style, location)
        val empty = buildSingleTextContainer(
            calleeName, leadingIcons, placeholderNodes, labelNodes, staticValue = null, trailingIcons, style, location
        )
        return listOf(
            ChoiceNode(
                branches = listOf(ChoiceBranch(listOf(filled)), ChoiceBranch(listOf(empty))),
                sourceLocation = location,
                name = calleeName
            )
        )
    }

    /**
     * Builds the filled text-field layout with [labelNodes] stacked vertically above [valueNode].
     * Uses a direct vertical container when there are no leading/trailing icons, or wraps the
     * vertical text stack between the icons in a horizontal container.
     */
    private fun buildFilledContainer(
        calleeName: String,
        leadingIcons: List<LayoutNode>,
        labelNodes: List<LayoutNode>,
        valueNode: TextNode,
        trailingIcons: List<LayoutNode>,
        style: StyleProperties,
        location: SourceLocation
    ): ContainerNode {
        val textStack = labelNodes + valueNode
        if (leadingIcons.isEmpty() && trailingIcons.isEmpty()) {
            return ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
                padding = IrValue.Unknown(TEXT_FIELD_PADDING_REASON),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.START)
                ),
                children = textStack,
                sourceLocation = location,
                style = style,
                name = calleeName
            )
        }
        val textColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
            children = textStack,
            sourceLocation = location,
            name = "${calleeName}Content"
        )
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
            padding = IrValue.Unknown(TEXT_FIELD_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = leadingIcons + textColumn + trailingIcons,
            sourceLocation = location,
            style = style,
            name = calleeName
        )
    }

    /**
     * Builds the single-text horizontal layout used for empty fields or fields without a label.
     */
    private fun buildSingleTextContainer(
        calleeName: String,
        leadingIcons: List<LayoutNode>,
        placeholderNodes: List<LayoutNode>,
        labelNodes: List<LayoutNode>,
        staticValue: String?,
        trailingIcons: List<LayoutNode>,
        style: StyleProperties,
        location: SourceLocation
    ): ContainerNode {
        val primaryText = when {
            placeholderNodes.isNotEmpty() -> placeholderNodes
            labelNodes.isNotEmpty() -> labelNodes
            !staticValue.isNullOrEmpty() -> listOf(createValueTextNode(staticValue, TextSourceKind.LITERAL, location))
            else -> emptyList()
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Unknown(TEXT_FIELD_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = leadingIcons + primaryText + trailingIcons,
            sourceLocation = location,
            style = style,
            name = calleeName
        )
    }

    private fun createValueTextNode(text: String, sourceKind: TextSourceKind, location: SourceLocation): TextNode =
        TextNode(
            text = text,
            fontSizeSp = IrValue.Unknown(TEXT_FIELD_STYLE_REASON),
            fontWeight = IrValue.Unknown(TEXT_FIELD_STYLE_REASON),
            color = IrValue.Unknown(TEXT_FIELD_STYLE_REASON),
            textSourceKind = sourceKind,
            sourceLocation = location
        )

    /**
     * Reads the text field's shape and border and records its state-dependent background as unknown.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        // CornerRadius resolution (shape parameter)
        // TODO: Verify the default shapes supplied by Material text fields.
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            themeTokens = context.themeTokens,
            defaultUnknownReason = "Text field shape comes from the component"
        )

        // Border resolution (border parameter or M3 OutlinedTextField / OutlinedSecureTextField default)
        val defaultBorder = if (calleeName == "OutlinedTextField" || calleeName == "OutlinedSecureTextField") {
            IrValue.Unknown("Text field border depends on focus")
        } else {
            IrValue.Absent
        }
        val border = HandlerExtractionUtils.extractBorder(call, defaultBorder)

        // Background color resolution (colors parameter)
        val colorsExpr = PsiExpressionUtils.findArgumentExpression(call, "colors")
        val colorsCall = PsiExpressionUtils.extractCallExpression(colorsExpr)
        // The field can use a different color when it has focus.
        val background = IrValue.Unknown(
            if (colorsCall == null) "Text field color comes from the component" else "Text field color depends on focus"
        )

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    private companion object {
        val SECURE_TEXT_FIELD_CALLEES: Set<String> = setOf("SecureTextField", "OutlinedSecureTextField")
        /** Reason for the value text's style, which comes from the text field and is not read. */
        const val TEXT_FIELD_STYLE_REASON = "Text field value style comes from the component and is not read"

        /** Reason for the internal spacing between label, value, and icons managed by Material 3. */
        const val TEXT_FIELD_SPACING_REASON = "Text field internal spacing is managed by Material 3"

        /** Reason for the internal content padding managed by Material 3 (`TextFieldDefaults.contentPaddingWithLabel`). */
        const val TEXT_FIELD_PADDING_REASON = "Text field content padding is managed by Material 3"
    }
}
