package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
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
 * Call handler for Material 3 search bar composables: `SearchBar`, `TopSearchBar`,
 * `DockedSearchBar`, `SearchBarDefaults.InputField`, and `ExpandedFullScreenSearchBar`.
 *
 * Maps collapsed search bars to a horizontal pill container holding the `inputField` slots
 * (`leadingIcon`, `placeholder` or `query`, and `trailingIcon`) with Material 3's 56dp height and
 * 28dp corner radius. `ExpandedFullScreenSearchBar` is marked as an optional overlay so it does
 * not produce extra-node warnings on screens showing a collapsed search bar.
 */
class SearchBarHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "SearchBar",
        "TopSearchBar",
        "DockedSearchBar",
        "InputField",
        "ExpandedFullScreenSearchBar",
        "ExpandedDockedSearchBar"
    )

    /**
     * Reads a Material 3 search bar call into a container or optional overlay.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val callee = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        return when (callee) {
            "InputField" -> listOf(parseInputField(call, location, context))
            "ExpandedFullScreenSearchBar", "ExpandedDockedSearchBar" ->
                listOf(parseExpandedOverlay(callee, call, location, context))
            "SearchBar", "TopSearchBar", "DockedSearchBar" -> listOf(parseSearchBar(callee, call, location, context))
            else -> emptyList()
        }
    }

    /**
     * Reads `SearchBarDefaults.InputField(...)` into a horizontal 56dp pill bar with its icons and
     * placeholder/query text.
     */
    private fun parseInputField(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val leading = HandlerExtractionUtils.extractSlot(call, "leadingIcon", context)
        val trailing = HandlerExtractionUtils.extractSlot(call, "trailingIcon", context)
        val placeholder = HandlerExtractionUtils.extractSlot(call, "placeholder", context)
        val textContent = placeholder.ifEmpty {
            extractStaticQueryText(call, location, context)
        }
        return collapsedBar("InputField", leading + textContent + trailing, call, location, context)
    }

    /**
     * Reads `SearchBar`, `TopSearchBar`, or `DockedSearchBar`. When collapsed, unwraps a single
     * `InputField` child directly so the IR does not double-wrap the bar; when `expanded = true`,
     * stacks the input bar above the search results content.
     */
    private fun parseSearchBar(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val inputFieldNodes = HandlerExtractionUtils.extractSlot(call, "inputField", context)
        val expanded = PsiExpressionUtils.findArgumentExpression(call, "expanded")
        val isExpanded = ComposeValueParser.resolveBoolean(expanded, context.effectiveDeclarations) == true
        val resultsContent = if (isExpanded) HandlerExtractionUtils.extractChildren(call, context) else emptyList()

        if (resultsContent.isEmpty()) {
            val singleBar = inputFieldNodes.singleOrNull() as? ContainerNode
            if (singleBar != null) {
                return singleBar.copy(
                    name = calleeName,
                    sourceLocation = location,
                    style = defaultSearchBarStyle(call, context)
                )
            }
            return collapsedBar(calleeName, inputFieldNodes, call, location, context)
        }

        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = inputFieldNodes + resultsContent,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            style = defaultSearchBarStyle(call, context),
            sourceLocation = location,
            name = calleeName
        )
    }

    /** Builds the full-width bar with Material 3's height that holds a search field's icons and text. */
    private fun collapsedBar(
        name: String,
        children: List<LayoutNode>,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        spacing = IrValue.Unknown(SEARCH_BAR_SPACING_REASON),
        padding = IrValue.Unknown(SEARCH_BAR_PADDING_REASON),
        alignment = Alignment(
            primary = IrValue.Known(PrimaryAlignment.START),
            counter = IrValue.Known(CounterAlignment.CENTER)
        ),
        children = children,
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FILL()),
            vertical = IrValue.Known(SizingRule.FIXED(context.material3.searchBar.inputFieldHeightDp))
        ),
        style = defaultSearchBarStyle(call, context),
        sourceLocation = location,
        name = name
    )

    /**
     * Reads `ExpandedFullScreenSearchBar` or `ExpandedDockedSearchBar` as an optional overlay so
     * closed search screens skip it.
     */
    private fun parseExpandedOverlay(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val inputFieldNodes = HandlerExtractionUtils.extractSlot(call, "inputField", context)
        val contentNodes = HandlerExtractionUtils.extractChildren(call, context)
        val isDocked = calleeName == "ExpandedDockedSearchBar"
        val verticalSizing = if (isDocked) SizingRule.HUG else SizingRule.FILL()
        val style = if (isDocked) {
            StyleProperties(
                cornerRadius = HandlerExtractionUtils.extractShape(
                    call,
                    context,
                    context.findThemeShape(context.material3.searchBar.dockedShape)
                )
            )
        } else {
            StyleProperties()
        }
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = inputFieldNodes + contentNodes,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(verticalSizing)
            ),
            style = style,
            sourceLocation = location,
            name = calleeName,
            isOptional = true,
            isOverlay = true
        )
    }

    private fun extractStaticQueryText(call: KtCallExpression, location: SourceLocation, context: TransformContext): List<LayoutNode> {
        val queryExpr = PsiExpressionUtils.findArgumentExpression(call, "query") ?: return emptyList()
        val literal = PsiExpressionUtils.extractStringLiteral(queryExpr, context.effectiveDeclarations)
        if (literal.isNullOrEmpty()) return emptyList()
        return listOf(
            TextNode(
                text = literal,
                fontSizeSp = IrValue.Unknown(SEARCH_BAR_TEXT_STYLE_REASON),
                fontWeight = IrValue.Unknown(SEARCH_BAR_TEXT_STYLE_REASON),
                color = IrValue.Unknown(SEARCH_BAR_TEXT_STYLE_REASON),
                textSourceKind = TextSourceKind.LITERAL,
                sourceLocation = location
            )
        )
    }

    /**
     * Reads the shape of a search bar. Without a `shape` argument a `DockedSearchBar` uses a theme shape, and the
     * other bars are fully rounded in every theme.
     */
    private fun defaultSearchBarStyle(call: KtCallExpression, context: TransformContext): StyleProperties {
        val defaults = context.material3.searchBar
        val isDocked = PsiExpressionUtils.extractIdentifierName(call) == "DockedSearchBar"
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = if (isDocked) context.findThemeShape(defaults.dockedShape) else CornerRadius.all(defaults.cornerRadiusDp)
        )
        return StyleProperties(
            background = IrValue.Unknown(SEARCH_BAR_COLOR_REASON),
            cornerRadius = cornerRadius
        )
    }

    private companion object {
        const val SEARCH_BAR_SPACING_REASON = "SearchBar slot spacing is managed by Material 3"
        const val SEARCH_BAR_PADDING_REASON = "SearchBar content padding is managed by Material 3"
        const val SEARCH_BAR_COLOR_REASON = "SearchBar container color comes from the component"
        const val SEARCH_BAR_TEXT_STYLE_REASON = "SearchBar input text style comes from the component"
    }
}
