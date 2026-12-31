package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for text input primitives in Jetpack Compose: `TextField` and `OutlinedTextField`.
 *
 * Maps input fields into canonical [ContainerNode] instances (or a [ChoiceNode] between filled and
 * empty states when `value` is dynamic and `label` or `placeholder` is present), extracting leading and trailing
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

        val field = FieldParts(calleeName, extractStyleProperties(call, calleeName, context), location) { slot ->
            HandlerExtractionUtils.extractSlot(call, slot, context)
        }
        val supportingNodes = HandlerExtractionUtils.extractSlot(call, "supportingText", context)
        val placeholderNodes = HandlerExtractionUtils.extractSlot(call, "placeholder", context)
        val labelNodes = HandlerExtractionUtils.extractSlot(call, "label", context)
        val valueExpr = PsiExpressionUtils.findArgumentExpression(call, "value", positionalIndex = 0)
        val staticValue = if (calleeName in SECURE_TEXT_FIELD_CALLEES) {
            null
        } else {
            PsiExpressionUtils.extractStringLiteral(valueExpr, context.effectiveDeclarations)
        }

        val fieldNode: LayoutNode = when {
            // An empty or missing value, or a literal value without a label, gives a single text.
            staticValue == "" || (labelNodes.isEmpty() && (staticValue != null || valueExpr == null)) ->
                buildSingleTextContainer(field, placeholderNodes, labelNodes, staticValue)
            // Static non-empty value with a label is always rendered as label above value.
            !staticValue.isNullOrEmpty() -> {
                val valueNode = createValueTextNode(staticValue, TextSourceKind.LITERAL, location)
                buildFilledContainer(field, labelNodes, valueNode)
            }
            else -> buildDynamicField(field, labelNodes, placeholderNodes, valueExpr?.text.orEmpty())
        }

        val sizedField = applyMinimumSize(fieldNode, context.material3.textField)
        if (supportingNodes.isEmpty()) return listOf(sizedField)
        return listOf(wrapWithSupportingText(calleeName, sizedField, supportingNodes, location))
    }

    /**
     * Builds a field whose value is only known when the app runs, e.g. `value = title`.
     *
     * @param value Expression that holds the value.
     * @return With a label or a placeholder, a choice between the filled and the empty field, where the filled one
     *   comes first (see [ContainerRole.TEXT_FIELD]). Without them, a field that shows the value or nothing.
     */
    private fun buildDynamicField(
        field: FieldParts,
        labelNodes: List<LayoutNode>,
        placeholderNodes: List<LayoutNode>,
        value: String
    ): LayoutNode {
        val valueNode = createValueTextNode(value, TextSourceKind.EXPRESSION, field.location)
        if (labelNodes.isEmpty() && placeholderNodes.isEmpty()) {
            return fieldRow(field, listOf(valueNode.copy(isOptional = true)), isSingleText = true)
        }
        val filled = if (labelNodes.isEmpty()) {
            fieldRow(field, listOf(valueNode), isSingleText = true)
        } else {
            buildFilledContainer(field, labelNodes, valueNode)
        }
        val empty = buildSingleTextContainer(field, placeholderNodes, labelNodes, staticValue = null)
        return ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(filled)), ChoiceBranch(listOf(empty))),
            sourceLocation = field.location,
            name = field.name
        )
    }

    /**
     * Parts of a text field that its filled and its empty layout share.
     *
     * @property name Composable name of the field, e.g. `OutlinedTextField`.
     * @param readSlot Reads the nodes of a slot by its argument name, e.g. `leadingIcon`.
     */
    private class FieldParts(
        val name: String,
        val style: StyleProperties,
        val location: SourceLocation,
        readSlot: (String) -> List<LayoutNode>
    ) {
        val leadingIcons = readSlot("leadingIcon")
        val trailingIcons = readSlot("trailingIcon")
        val prefix = readSlot("prefix")
        val suffix = readSlot("suffix")
    }

    /**
     * Wraps the input box and its `supportingText` slot in a vertical container so the box keeps
     * its background, border, and corner radius while call-site modifiers apply to the whole field.
     * The inner input box fills the width of the outer wrapper, matching Material 3's layout.
     */
    private fun wrapWithSupportingText(
        calleeName: String,
        fieldNode: LayoutNode,
        supportingNodes: List<LayoutNode>,
        location: SourceLocation
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
        children = listOf(fillWidth(fieldNode)) + supportingNodes,
        sourceLocation = location,
        name = calleeName
    )

    private fun fillWidth(node: LayoutNode): LayoutNode =
        updateBoxConstraints(node) { it.copy(horizontal = IrValue.Known(SizingRule.FILL())) }

    /** Gives the input box its Material 3 minimum size, which a size in the call's `modifier` replaces. */
    private fun applyMinimumSize(node: LayoutNode, defaults: Material3Defaults.TextField): LayoutNode =
        updateBoxConstraints(node) {
            it.copy(
                minWidth = IrValue.Known(DimensionValue.Literal(defaults.minWidthDp)),
                minHeight = IrValue.Known(DimensionValue.Literal(defaults.minHeightDp))
            )
        }

    /**
     * Applies [update] to the constraints of the input box, in both the filled and the empty branch
     * when the field is a [ChoiceNode].
     */
    private fun updateBoxConstraints(
        node: LayoutNode,
        update: (SizingConstraints) -> SizingConstraints
    ): LayoutNode = when (node) {
        is ContainerNode -> node.copy(constraints = update(node.constraints))
        is ChoiceNode -> node.copy(
            branches = node.branches.map { branch ->
                branch.copy(nodes = branch.nodes.map { updateBoxConstraints(it, update) })
            }
        )
        else -> node
    }

    /**
     * Lets [node] take the free width when a trailing icon follows it, because the text then pushes
     * the icon to the end of the field. Without a trailing icon the node is unchanged.
     */
    private fun pushTrailingIcon(node: LayoutNode, trailingIcons: List<LayoutNode>): LayoutNode =
        if (trailingIcons.isEmpty()) node else HandlerExtractionUtils.fillFreeWidth(node)

    /**
     * Builds the filled text-field layout with [labelNodes] stacked vertically above [valueNode]
     * (and any `prefix`/`suffix` around [valueNode]). Uses a direct vertical container when there
     * are no leading/trailing icons, or wraps the vertical text stack between the icons in a
     * horizontal container.
     */
    private fun buildFilledContainer(field: FieldParts, labelNodes: List<LayoutNode>, valueNode: TextNode): ContainerNode {
        val valueContent: LayoutNode = if (field.prefix.isEmpty() && field.suffix.isEmpty()) {
            valueNode
        } else {
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.START),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                children = field.prefix + valueNode + field.suffix,
                sourceLocation = field.location,
                name = "${field.name}ValueRow"
            )
        }
        val textStack = labelNodes + valueContent
        if (field.leadingIcons.isEmpty() && field.trailingIcons.isEmpty()) {
            return ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
                padding = IrValue.Unknown(TEXT_FIELD_PADDING_REASON),
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.START)
                ),
                children = textStack,
                sourceLocation = field.location,
                style = field.style,
                name = field.name,
                role = ContainerRole.TEXT_FIELD
            )
        }
        val textColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.START)
            ),
            children = textStack,
            sourceLocation = field.location,
            name = "${field.name}Content"
        )
        return fieldRow(field, listOf(textColumn))
    }

    /**
     * Builds the single-text horizontal layout used for empty fields or fields without a label.
     */
    private fun buildSingleTextContainer(
        field: FieldParts,
        placeholderNodes: List<LayoutNode>,
        labelNodes: List<LayoutNode>,
        staticValue: String?
    ): ContainerNode {
        val primaryText = when {
            placeholderNodes.isNotEmpty() -> placeholderNodes
            labelNodes.isNotEmpty() -> labelNodes
            !staticValue.isNullOrEmpty() -> listOf(createValueTextNode(staticValue, TextSourceKind.LITERAL, field.location))
            else -> emptyList()
        }
        return fieldRow(field, primaryText, isSingleText = true)
    }

    /**
     * Builds the row Material 3 draws a text field in, from the leading to the trailing icon.
     *
     * @param content Text between the icons, which pushes a trailing icon to the end of the field.
     * @param isSingleText Whether the prefix and suffix stand in this row, beside [content].
     */
    private fun fieldRow(field: FieldParts, content: List<LayoutNode>, isSingleText: Boolean = false): ContainerNode {
        val pushed = content.map { pushTrailingIcon(it, field.trailingIcons) }
        val text = if (isSingleText) field.prefix + pushed + field.suffix else pushed
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Unknown(TEXT_FIELD_SPACING_REASON),
            padding = IrValue.Unknown(TEXT_FIELD_PADDING_REASON),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = field.leadingIcons + text + field.trailingIcons,
            sourceLocation = field.location,
            style = field.style,
            name = field.name,
            role = ContainerRole.TEXT_FIELD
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
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = resolveDefaultCornerRadius(call, calleeName, context),
            defaultUnknownReason = "Text field shape comes from the component"
        )

        // Border resolution (border parameter or M3 OutlinedTextField / OutlinedSecureTextField default)
        val defaultBorder = if (calleeName in OUTLINED_TEXT_FIELD_CALLEES) {
            IrValue.Unknown("Text field border depends on focus")
        } else {
            IrValue.Absent
        }
        val border = HandlerExtractionUtils.extractBorder(call, context, defaultBorder)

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

    /**
     * Returns the corners a text field gets without a `shape` argument: `MaterialTheme.shapes.extraSmall` on all
     * corners of an `OutlinedTextField`, and only on the top corners of a `TextField`, which is square at the bottom.
     *
     * The corners are left out when `colors` is set, because they cannot be seen on a transparent field.
     *
     * @return The corner radius, or `null` when it is left out or the theme shape could not be read. This includes
     *   a `TextField` when the theme sets `extraSmall` to `CircleShape`, whose rounded top cannot be described in dp.
     */
    private fun resolveDefaultCornerRadius(call: KtCallExpression, calleeName: String, context: TransformContext): CornerRadius? {
        if (PsiExpressionUtils.findArgumentExpression(call, "colors") != null) return null
        val extraSmall = context.findThemeShape(context.material3.textField.shape) ?: return null
        if (calleeName in OUTLINED_TEXT_FIELD_CALLEES) return extraSmall
        if (extraSmall.isCircular) return null
        return extraSmall.copy(bottomEndDp = CornerRadius.ZERO_DP, bottomStartDp = CornerRadius.ZERO_DP)
    }

    private companion object {
        val OUTLINED_TEXT_FIELD_CALLEES: Set<String> = setOf("OutlinedTextField", "OutlinedSecureTextField")
        val SECURE_TEXT_FIELD_CALLEES: Set<String> = setOf("SecureTextField", "OutlinedSecureTextField")
        /** Reason for the value text's style, which comes from the text field and is not read. */
        const val TEXT_FIELD_STYLE_REASON = "Text field value style comes from the component and is not read"

        /** Reason for the internal spacing between label, value, and icons managed by Material 3. */
        const val TEXT_FIELD_SPACING_REASON = "Text field internal spacing is managed by Material 3"

        /** Reason for the internal content padding managed by Material 3 (`TextFieldDefaults.contentPaddingWithLabel`). */
        const val TEXT_FIELD_PADDING_REASON = "Text field content padding is managed by Material 3"
    }
}
