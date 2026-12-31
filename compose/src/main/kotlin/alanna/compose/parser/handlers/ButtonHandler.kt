package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.Alignment
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.fixedDpOrNull
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Call handler for button primitives in Jetpack Compose:
 * `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton`, `TextButton`,
 * `IconButton`, `IconToggleButton`, `FilledIconButton`, `FilledTonalIconButton`,
 * `OutlinedIconButton`, `FilledIconToggleButton`, `FilledTonalIconToggleButton`,
 * `OutlinedIconToggleButton`, and FloatingActionButton variants.
 *
 * Maps buttons into canonical [ContainerNode] instances with [LayoutDirection.HORIZONTAL],
 * centered alignment, visual styling (shape, border, background), and extracted child elements.
 */
class ButtonHandler : ComposableCallHandler {

    override val supportedCallees: Set<String> = setOf(
        "Button",
        "ElevatedButton",
        "FilledTonalButton",
        "OutlinedButton",
        "TextButton",
        "IconButton",
        "IconToggleButton",
        "FilledIconButton",
        "FilledTonalIconButton",
        "OutlinedIconButton",
        "FilledIconToggleButton",
        "FilledTonalIconToggleButton",
        "OutlinedIconToggleButton",
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "ExtendedFloatingActionButton"
    )

    /**
     * Reads a supported button into a container with its content, padding, and style.
     */
    override fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()

        val style = extractStyleProperties(call, calleeName, context)
        val (rawChildren, buttonSpacing) = extractButtonChildrenAndSpacing(calleeName, call, context)
        val children = constrainIconButtonChildren(calleeName, rawChildren, context.material3)
        val contentPadding = HandlerExtractionUtils.extractContentPadding(call, context)
        val buttonPadding = if (contentPadding == IrValue.Absent) IrValue.Known(defaultPaddingForButton(calleeName, call, context.material3)) else contentPadding

        return listOf(
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                spacing = buttonSpacing,
                alignment = Alignment(
                    primary = IrValue.Known(PrimaryAlignment.CENTER),
                    counter = IrValue.Known(CounterAlignment.CENTER)
                ),
                padding = buttonPadding,
                children = children,
                sourceLocation = location,
                style = style,
                name = calleeName,
                role = roleOf(calleeName),
                constraints = defaultConstraintsForButton(calleeName, children, context.material3)
            )
        )
    }

    /**
     * Reads the icon button that a Material component puts around an icon it is given, e.g.
     * `clickableItem(icon = { Icon(...) })` in an `AppBarRow`. It equals `IconButton(onClick) { Icon(...) }`.
     *
     * @param calleeName The button the component uses, `IconButton` or `IconToggleButton`.
     * @param icon Nodes read from the icon slot.
     * @param location Source location of the item the button belongs to.
     * @param context Context with the Material 3 default values of the project's version.
     */
    internal fun iconButtonAround(
        calleeName: String,
        icon: List<LayoutNode>,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val children = constrainIconButtonChildren(calleeName, icon, context.material3)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            padding = IrValue.Known(PaddingValues()),
            children = children,
            sourceLocation = location,
            style = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.Circular)),
            name = calleeName,
            role = roleOf(calleeName),
            constraints = defaultConstraintsForButton(calleeName, children, context.material3)
        )
    }

    /** Returns the role the comparison uses to recognise the button, or `null` for a button without one. */
    private fun roleOf(calleeName: String): ContainerRole? = when (calleeName) {
        in TRANSPARENT_ICON_BUTTONS -> ContainerRole.ICON_BUTTON
        in FLOATING_ACTION_BUTTONS -> ContainerRole.FLOATING_ACTION_BUTTON
        "TextButton" -> ContainerRole.TEXT_BUTTON
        else -> null
    }

    /**
     * Extracts child nodes and default slot spacing for a button. For `ExtendedFloatingActionButton`
     * with `text` and `icon` slots, reads `icon` followed by `text` with Material 3's 12dp gap.
     */
    private fun extractButtonChildrenAndSpacing(
        calleeName: String,
        call: KtCallExpression,
        context: TransformContext
    ): Pair<List<LayoutNode>, IrValue<Spacing>> {
        if (calleeName == "ExtendedFloatingActionButton" && PsiExpressionUtils.findArgument(call, "text") != null) {
            val iconNodes = HandlerExtractionUtils.extractSlot(call, "icon", context)
            val textNodes = HandlerExtractionUtils.extractSlot(call, "text", context)
            val spacing = if (iconNodes.isNotEmpty() && textNodes.isNotEmpty()) {
                IrValue.Known(Spacing.Uniform(context.material3.fab.extendedIconSpacingDp))
            } else {
                IrValue.Absent
            }
            return (iconNodes + textNodes) to spacing
        }
        return HandlerExtractionUtils.extractChildren(call, context) to IrValue.Absent
    }

    /**
     * Returns the default size of a button before call-site modifiers are applied (see
     * `docs/material3-defaults.md`). The default only applies when the content
     * is a single icon, such as `IconButton(onClick) { Icon(...) }`:
     * - `IconButton` and `IconToggleButton` reserve a transparent 48dp x 48dp touch target.
     * - Icon buttons with a visible container, such as `FilledIconButton` or `OutlinedIconButton`,
     *   draw a 40dp x 40dp container (`IconButtonDefaults.smallContainerSize()`).
     * - `FloatingActionButton`, `SmallFloatingActionButton` and `LargeFloatingActionButton` have a
     *   minimum size of 56dp, 40dp and 96dp, which a single 24dp or 36dp icon does not exceed.
     *
     * Buttons with other content, for example a sized `Box(Modifier.size(40.dp))`, stay without a
     * default so the visible content keeps deciding the size. A size modifier on the call, for
     * example `Modifier.size(40.dp)`, still replaces this default.
     *
     * Text buttons such as `Button(onClick) { Text("Save") }` follow their content, but are at least
     * 40dp tall (`ButtonDefaults.MinHeight`), so their height gets a 40dp lower bound. The 48dp touch
     * target around them is stored as well. The button itself is compared on its drawn height, while
     * the touch target counts towards the height of its parent.
     *
     * @param calleeName Name of the button composable.
     * @param children Nodes read from the button's content slot.
     * @param defaults Material 3 default values of the project's version.
     * @return Fixed constraints for a single-icon button with a known default size, or empty constraints otherwise.
     */
    private fun defaultConstraintsForButton(calleeName: String, children: List<LayoutNode>, defaults: Material3Defaults): SizingConstraints {
        val singleIcon = (children.singleOrNull() as? LeafNode)?.kind == LeafKind.ICON
        val sizeDp = singleIconButtonSizeDp(calleeName, defaults)
        return when {
            singleIcon && sizeDp != null -> fixedSquare(sizeDp)
            calleeName in TEXT_BUTTONS -> SizingConstraints(
                minWidth = IrValue.Known(DimensionValue.Literal(defaults.button.minWidthDp)),
                minHeight = IrValue.Known(DimensionValue.Literal(defaults.button.minHeightDp)),
                // The touch target only adds to the height of the row or column around the button.
                minimumInteractiveSizeDp = IrValue.Known(defaults.button.touchTargetDp)
            )
            calleeName == "ExtendedFloatingActionButton" -> SizingConstraints(
                minHeight = IrValue.Known(DimensionValue.Literal(defaults.fab.sizeDp))
            )
            else -> SizingConstraints()
        }
    }

    /**
     * Caps direct icon children of Material 3 icon buttons to the 40dp visual surface when the
     * icon's intrinsic drawable size exceeds it (e.g. a 48dp vector inside `IconButton`).
     */
    private fun constrainIconButtonChildren(calleeName: String, children: List<LayoutNode>, defaults: Material3Defaults): List<LayoutNode> {
        if (calleeName !in ICON_BUTTON_SURFACES) return children
        val maxDp = defaults.iconButton.containerSizeDp
        return children.map { child ->
            if (child !is LeafNode || child.kind != LeafKind.ICON) return@map child
            val cappedHorizontal = capFixedSizing(child.constraints.horizontal, maxDp)
            val cappedVertical = capFixedSizing(child.constraints.vertical, maxDp)
            if (cappedHorizontal === child.constraints.horizontal && cappedVertical === child.constraints.vertical) {
                child
            } else {
                child.copy(constraints = child.constraints.copy(horizontal = cappedHorizontal, vertical = cappedVertical))
            }
        }
    }

    private fun capFixedSizing(sizing: IrValue<SizingRule>, maxDp: Float): IrValue<SizingRule> {
        val dp = sizing.fixedDpOrNull() ?: return sizing
        return if (dp > maxDp) IrValue.Known(SizingRule.FIXED(maxDp)) else sizing
    }

    /**
     * Returns the content padding a button uses when the call has no `contentPadding` argument
     * (see `docs/material3-defaults.md`).
     * - Text buttons such as `Button` and `TextButton` keep their horizontal default (24dp or 12dp),
     *   but the vertical inset is unknown: Material centres the label in a 40dp minimum height, so
     *   a 20sp label ends up with 10dp above and below instead of the 8dp in `ButtonDefaults.ContentPadding`.
     * - `FloatingActionButton`, `SmallFloatingActionButton`, `LargeFloatingActionButton` and icon
     *   buttons with a visible container have no padding. They centre their content in a fixed or
     *   minimum size, so the inset on every edge is unknown.
     * - `ExtendedFloatingActionButton` has a known horizontal padding (see [extendedFabPadding]) and
     *   centres its content in a 56dp minimum height.
     * - `IconButton` and `IconToggleButton` keep zero padding around their content.
     *
     * @param calleeName Name of the button composable.
     * @param call The button call, read for the arguments that change the default.
     * @param defaults Material 3 default values of the project's version.
     * @return Default [PaddingValues] for [calleeName].
     */
    private fun defaultPaddingForButton(calleeName: String, call: KtCallExpression, defaults: Material3Defaults): PaddingValues = when (calleeName) {
        "Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton" ->
            minHeightCenteredPadding(horizontalDp = defaults.button.horizontalPaddingDp, defaults = defaults)
        "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton" ->
            withUnknownEdges(PaddingValues(), PaddingEdge.entries, CENTERED_CONTENT_REASON)
        "ExtendedFloatingActionButton" ->
            extendedFabPadding(call, defaults)
        in SURFACE_ICON_BUTTONS ->
            withUnknownEdges(PaddingValues(), PaddingEdge.entries, CENTERED_CONTENT_REASON)
        "TextButton" ->
            minHeightCenteredPadding(horizontalDp = defaults.button.textButtonHorizontalPaddingDp, defaults = defaults)
        else -> PaddingValues()
    }

    /**
     * Returns the default padding of an `ExtendedFloatingActionButton`. The top and bottom insets are
     * unknown because the content is centred in a 56dp minimum height.
     * - Content overload, e.g. `ExtendedFloatingActionButton(onClick) { Text("Add") }`: 20dp start and end.
     * - Text and icon overload, e.g. `ExtendedFloatingActionButton(text = { ... }, icon = { ... }, onClick = {})`:
     *   16dp start and 20dp end while `expanded` is omitted or `true`, and 0dp when `expanded = false`.
     *   When `expanded` is a variable, the start and end insets are unknown as well.
     *
     * @param call The `ExtendedFloatingActionButton` call.
     * @param defaults Material 3 default values of the project's version.
     * @return Default [PaddingValues] for the overload and `expanded` state the call uses.
     */
    private fun extendedFabPadding(call: KtCallExpression, defaults: Material3Defaults): PaddingValues {
        val fabDefaults = defaults.fab
        val verticalEdges = listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM)
        // The content overload has no `text` argument.
        if (PsiExpressionUtils.findArgumentExpression(call, "text") == null) {
            return withUnknownEdges(PaddingValues.symmetric(horizontalDp = fabDefaults.extendedContentPaddingDp), verticalEdges, CENTERED_CONTENT_REASON)
        }
        return when (PsiExpressionUtils.findArgumentExpression(call, "expanded")?.text) {
            null, "true" -> withUnknownEdges(PaddingValues(startDp = fabDefaults.extendedIconStartPaddingDp, endDp = fabDefaults.extendedTextEndPaddingDp), verticalEdges, CENTERED_CONTENT_REASON)
            "false" -> withUnknownEdges(PaddingValues(), verticalEdges, CENTERED_CONTENT_REASON)
            else -> withUnknownEdges(PaddingValues(), PaddingEdge.entries, "Padding depends on the expanded state")
        }
    }

    /**
     * Adds an unknown contribution to each of [edges], so the rules skip those edges.
     *
     * @param base Padding with the known insets.
     * @param edges Edges whose inset is unknown.
     * @param reason Why the inset is unknown, shown in `--dump-ir`.
     * @return [base] with unknown contributions on [edges].
     */
    private fun withUnknownEdges(base: PaddingValues, edges: List<PaddingEdge>, reason: String): PaddingValues =
        edges.fold(base) { padding, edge -> padding.withContribution(edge, IrValue.Unknown(reason)) }

    private fun fixedSquare(sizeDp: Float): SizingConstraints = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.FIXED(sizeDp)),
        vertical = IrValue.Known(SizingRule.FIXED(sizeDp))
    )

    /**
     * Builds button padding with a known horizontal inset and an unknown vertical inset caused by the
     * 40dp minimum height of Material text buttons. The base keeps the 8dp top and bottom padding of
     * `ButtonDefaults.ContentPadding`, which sets the button's height when its content is taller than
     * 24dp. The unknown contribution keeps that 8dp out of padding comparisons, because a smaller
     * label is centred in the 40dp minimum height instead.
     *
     * @param horizontalDp Default start and end inset in dp.
     * @param defaults Material 3 default values of the project's version.
     * @return Padding with known start/end, an 8dp top/bottom base and unknown top/bottom contributions.
     */
    private fun minHeightCenteredPadding(horizontalDp: Float, defaults: Material3Defaults): PaddingValues =
        PaddingValues.symmetric(horizontalDp = horizontalDp, verticalDp = defaults.button.verticalPaddingDp)
            .withContribution(PaddingEdge.TOP, PaddingValues.CENTERED_IN_MIN_HEIGHT)
            .withContribution(PaddingEdge.BOTTOM, PaddingValues.CENTERED_IN_MIN_HEIGHT)

    /**
     * Reads the button's shape, border, and background and supplies the component defaults the parser models.
     */
    private fun extractStyleProperties(call: KtCallExpression, calleeName: String, context: TransformContext): StyleProperties {
        val cornerRadius = HandlerExtractionUtils.extractShape(
            call = call,
            context = context,
            defaultRadius = defaultCornerRadiusForButton(calleeName, context)
        )

        val border = HandlerExtractionUtils.extractBorder(call, context, defaultBorderForButton(calleeName, call, context))

        val background = if ((calleeName in TRANSPARENT_ICON_BUTTONS || calleeName == "TextButton") &&
            PsiExpressionUtils.findArgumentExpression(call, "colors") == null
        ) {
            // Standard IconButton, IconToggleButton, and TextButton render a transparent container by default.
            IrValue.Absent
        } else {
            HandlerExtractionUtils.extractContainerColor(
                call = call,
                context = context,
                defaultReason = "Button color comes from the component"
            )
        }

        return StyleProperties(
            background = background,
            cornerRadius = cornerRadius,
            border = border
        )
    }

    /**
     * Returns the default corner radius of a button (see `docs/material3-defaults.md`).
     * Text buttons and icon buttons are fully rounded (`CircleShape`). The FAB variants use a theme
     * shape: `FloatingActionButton` and `ExtendedFloatingActionButton` `shapes.large` (16dp unless the
     * theme sets it), `SmallFloatingActionButton` `shapes.medium` (12dp) and `LargeFloatingActionButton`
     * `shapes.extraLarge` (28dp).
     *
     * @param calleeName Name of the button composable.
     * @param context Context with the project's theme and the Material 3 default values of its version.
     * @return The default [CornerRadius] for [calleeName], or `null` when the theme shape could not be read.
     */
    private fun defaultCornerRadiusForButton(calleeName: String, context: TransformContext): CornerRadius? = when (calleeName) {
        "FloatingActionButton", "ExtendedFloatingActionButton" -> context.findThemeShape(context.material3.fab.shape)
        "SmallFloatingActionButton" -> context.findThemeShape(context.material3.fab.smallShape)
        "LargeFloatingActionButton" -> context.findThemeShape(context.material3.fab.largeShape)
        else -> CornerRadius.Circular
    }

    /**
     * Returns the border a button draws when the call has no `border` argument (see
     * `docs/material3-defaults.md`).
     * - `OutlinedButton`: 1dp in the outline colour of the project's Material 3 version,
     *   `outlineVariant` from 1.4 and `outline` in 1.3 (`ButtonDefaults.outlinedButtonBorder`).
     * - `OutlinedIconButton`: 1dp in the inherited `LocalContentColor`, so the colour is unknown
     *   (`IconButtonDefaults.outlinedIconButtonBorder`).
     * - `OutlinedIconToggleButton`: the same border while unchecked and no border while checked
     *   (`IconButtonDefaults.outlinedIconToggleButtonBorder`). When `checked` is a variable, the
     *   border is unknown.
     *
     * @param calleeName Name of the button composable.
     * @param call The button call, read for the `checked` argument.
     * @param context Active transformation context, read for the values visible at the call and the Material 3 defaults.
     * @return The default border, or [IrValue.Absent] for buttons without a border.
     */
    private fun defaultBorderForButton(calleeName: String, call: KtCallExpression, context: TransformContext): IrValue<BorderStroke> {
        val defaults = context.material3
        return when (calleeName) {
            "OutlinedButton" -> IrValue.Known(BorderStroke(defaults.outline.widthDp, ColorValue.TokenRef(defaults.outline.color)))
            "OutlinedIconButton" -> IrValue.Known(outlinedIconButtonBorder(defaults))
            "OutlinedIconToggleButton" -> when (ComposeValueParser.resolveBoolean(
                PsiExpressionUtils.findArgumentExpression(call, "checked"), context.effectiveDeclarations
            )) {
                true -> IrValue.Absent
                false -> IrValue.Known(outlinedIconButtonBorder(defaults))
                null -> IrValue.Unknown("Border depends on the checked state")
            }
            else -> IrValue.Absent
        }
    }

    /**
     * Returns the default width and height in dp of a button whose content is a single icon:
     * 48dp for `IconButton` and `IconToggleButton`, 40dp for icon buttons with a visible container,
     * and the minimum size of the three FABs. Other buttons have no default size.
     *
     * @param calleeName Name of the button composable.
     * @param defaults Material 3 default values of the project's version.
     * @return The default size in dp, or `null` when [calleeName] has none.
     */
    private fun singleIconButtonSizeDp(calleeName: String, defaults: Material3Defaults): Float? = when (calleeName) {
        "IconButton", "IconToggleButton" -> defaults.iconButton.standardSizeDp
        in SURFACE_ICON_BUTTONS -> defaults.iconButton.containerSizeDp
        "FloatingActionButton" -> defaults.fab.sizeDp
        "SmallFloatingActionButton" -> defaults.fab.smallSizeDp
        "LargeFloatingActionButton" -> defaults.fab.largeSizeDp
        else -> null
    }

    /**
     * Returns the 1dp border of `OutlinedIconButton`, whose colour is the inherited
     * `LocalContentColor` and therefore unknown (`IconButtonDefaults.outlinedIconButtonBorder`).
     */
    private fun outlinedIconButtonBorder(defaults: Material3Defaults): BorderStroke = BorderStroke(
        widthDp = IrValue.Known(defaults.outline.widthDp),
        color = IrValue.Unknown("Border color comes from the inherited LocalContentColor")
    )

    private companion object {
        /** Buttons that centre a label in a 40dp minimum height, such as `Button(onClick) { Text("Save") }`. */
        val TEXT_BUTTONS: Set<String> = setOf("Button", "ElevatedButton", "FilledTonalButton", "OutlinedButton", "TextButton")

        /** Icon buttons drawn as a visible 40dp container, such as `FilledIconButton(onClick) { Icon(...) }`. */
        val SURFACE_ICON_BUTTONS: Set<String> = setOf(
            "FilledIconButton",
            "FilledTonalIconButton",
            "OutlinedIconButton",
            "FilledIconToggleButton",
            "FilledTonalIconToggleButton",
            "OutlinedIconToggleButton"
        )

        const val CENTERED_CONTENT_REASON = "Material centres the content in the button's fixed or minimum size"
        /** Floating action buttons in every size. */
        private val FLOATING_ACTION_BUTTONS: Set<String> = setOf(
            "FloatingActionButton",
            "SmallFloatingActionButton",
            "LargeFloatingActionButton",
            "ExtendedFloatingActionButton"
        )

        val TRANSPARENT_ICON_BUTTONS: Set<String> = setOf(
            "IconButton",
            "IconToggleButton"
        )
        /** All Material 3 icon button variants whose visual surface caps direct icon children at 40dp. */
        val ICON_BUTTON_SURFACES: Set<String> = TRANSPARENT_ICON_BUTTONS + SURFACE_ICON_BUTTONS
    }
}
