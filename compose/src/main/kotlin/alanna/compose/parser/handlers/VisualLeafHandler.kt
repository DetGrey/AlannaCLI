package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.modifiers.extractBackgroundPaint
import alanna.compose.parser.theme.extractSemanticColor
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.knownOrUnknown
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression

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
        "AsyncImage",
        "SubcomposeAsyncImage",
        "GlideImage",
        "LottieAnimation",
        "Canvas",
        "LinearProgressIndicator",
        "CircularProgressIndicator",
        "Slider",
        "RangeSlider",
        "Checkbox",
        "TriStateCheckbox",
        "RadioButton",
        "Switch",
        "VerticalDragHandle",
        "TimeInput",
        "TimePicker",
        "DatePicker",
        "DateRangePicker",
        "GoogleMap",
        "AndroidView",
        "AndroidViewBinding",
        "PlayerSurface",
        "CameraXViewfinder",
        "CartesianChartHost",
        EXPOSED_DROPDOWN_TRAILING_ICON
    )

    /**
     * Reads a visual leaf. Material `HorizontalDivider`, and its old name `Divider`, defaults to full-width horizontal sizing (`FILL`)
     * and its line thickness unless overridden by an explicit modifier. `Icon` calls default to
     * 24dp x 24dp and also extract their foreground `tint` color. Selection controls get their
     * Material 3 size, e.g. 52dp x 32dp for `Switch`, and a 48dp touch target when they are clickable.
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
        // Registered with its receiver, so a project's own `TrailingIcon()` never gets here.
        if (calleeName == EXPOSED_DROPDOWN_TRAILING_ICON.substringAfter('.')) {
            return listOf(exposedDropdownTrailingIcon(location, context))
        }
        // `GoogleMap { MarkerComposable { Icon(...) } }` can draw Compose UI pins inside its lambda;
        // preserve those nodes when present and emit a composite control leaf otherwise.
        if (calleeName == "GoogleMap") {
            val mapChildren = HandlerExtractionUtils.extractChildren(call, context)
            if (mapChildren.isNotEmpty()) return mapChildren
        }

        val kind = when (calleeName) {
            "Spacer" -> LeafKind.SPACER
            "Icon" -> LeafKind.ICON
            in SELECTION_CONTROLS, "VerticalDragHandle", in OPAQUE_CONTROLS -> LeafKind.CONTROL
            "Divider", "HorizontalDivider", "VerticalDivider" -> LeafKind.DIVIDER
            in IMAGE_LEAVES -> LeafKind.IMAGE
            else -> LeafKind.GENERIC
        }

        val tint = if (calleeName == "Icon") {
            extractIconTint(call, context)
        } else {
            IrValue.Absent
        }
        val style = when (kind) {
            LeafKind.CONTROL -> SELECTION_CONTROL_STYLE
            LeafKind.DIVIDER -> StyleProperties(background = extractDividerColor(call, context))
            else -> StyleProperties()
        }
        val constraints = when (calleeName) {
            // `Divider` is the old name of `HorizontalDivider`.
            "Divider", "HorizontalDivider" -> SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = extractDividerThickness(call, context)
            )
            "VerticalDivider" -> SizingConstraints(
                horizontal = extractDividerThickness(call, context),
                vertical = IrValue.Known(SizingRule.FILL())
            )
            // Material `Icon` defaults to 24dp for `Icons.*`, or the vector drawable's intrinsic size for `painterResource`.
            "Icon" -> extractIconConstraints(call, context)
            in SELECTION_CONTROLS -> selectionControlConstraints(call, calleeName, context)
            "VerticalDragHandle" -> SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(context.material3.dragHandle.verticalWidthDp)),
                vertical = IrValue.Known(SizingRule.FIXED(context.material3.dragHandle.verticalHeightDp)),
                minimumInteractiveSizeDp = IrValue.Known(context.material3.minInteractiveSizeDp)
            )
            in OPAQUE_CONTROLS -> SizingConstraints(
                horizontal = IrValue.Unknown(OPAQUE_CONTROL_SIZE_REASON),
                vertical = IrValue.Unknown(OPAQUE_CONTROL_SIZE_REASON)
            )
            else -> SizingConstraints()
        }

        return listOf(
            LeafNode(
                isFreeDrawing = calleeName == "Canvas",
                isCompositeControl = calleeName in COMPOSITE_CONTROLS,
                kind = kind,
                tint = tint,
                name = calleeName,
                sourceLocation = location,
                constraints = constraints,
                style = style
            )
        )
    }

    /**
     * Builds the arrow that `ExposedDropdownMenuDefaults.TrailingIcon(expanded)` draws: an `Icon` in
     * the default size with a tint that comes from the text field.
     */
    private fun exposedDropdownTrailingIcon(location: SourceLocation, context: TransformContext): LeafNode = LeafNode(
        kind = LeafKind.ICON,
        tint = IrValue.Unknown("Icon tint is inherited from LocalContentColor"),
        name = "TrailingIcon",
        sourceLocation = location,
        constraints = defaultIconConstraints(context.material3)
    )

    /**
     * Reads the line thickness of `Divider`, `HorizontalDivider` or `VerticalDivider` as a fixed size on the
     * thin axis. `HorizontalDivider()` uses `DividerDefaults.Thickness` (1dp), and
     * `HorizontalDivider(thickness = 2.dp)` gives 2dp.
     *
     * @param call Divider call expression.
     * @param context Active transformation context carrying local declarations.
     * @return Fixed thickness, or [IrValue.Unknown] when the `thickness` argument cannot be read.
     */
    private fun extractDividerThickness(call: KtCallExpression, context: TransformContext): IrValue<SizingRule> {
        val arg = PsiExpressionUtils.findArgumentExpression(call, "thickness", positionalIndex = 1)
        if (arg == null || arg.text == "DividerDefaults.Thickness") {
            return IrValue.Known(SizingRule.FIXED(context.material3.divider.thicknessDp))
        }
        val dimension = ComposeValueParser.extractDimension(arg, context.effectiveDeclarations)
            ?: return IrValue.Unknown("Divider thickness could not be read")
        return IrValue.Known(SizingRule.FIXED(IrValue.Known(dimension)))
    }

    /**
     * Reads the `color` argument of `Divider`, `HorizontalDivider`, or `VerticalDivider` as a solid
     * background fill, defaulting to Material 3's `DividerDefaults.color` (`outlineVariant`).
     */
    private fun extractDividerColor(call: KtCallExpression, context: TransformContext): IrValue<BackgroundStyle> {
        val arg = PsiExpressionUtils.findArgumentExpression(call, "color", positionalIndex = 2)
        if (arg == null || arg.text == "DividerDefaults.color") {
            return IrValue.Known(BackgroundStyle.Solid(ColorValue.TokenRef(context.material3.divider.color)))
        }
        return extractBackgroundPaint(arg, context.effectiveDeclarations)
    }

    /**
     * Gives a selection control its Material 3 size and, when it is clickable, its touch target.
     * `Checkbox(checked, onCheckedChange = { ... })` is 24dp x 24dp inside a 48dp touch target, while
     * `Checkbox(checked, onCheckedChange = null)` is only 24dp, because Material reserves the touch
     * target only for a control with a handler.
     *
     * @param call Selection control call expression.
     * @param calleeName `Checkbox`, `TriStateCheckbox`, `RadioButton` or `Switch`.
     * @param context Active transformation context carrying effective declarations.
     * @return Fixed width and height, with the touch target when the handler is not `null`.
     */
    private fun selectionControlConstraints(
        call: KtCallExpression,
        calleeName: String,
        context: TransformContext
    ): SizingConstraints {
        // Drawn width and height of the control without a size modifier.
        val defaults = context.material3
        val (widthDp, heightDp) = when (calleeName) {
            "RadioButton" -> defaults.radioButton.sizeDp to defaults.radioButton.sizeDp
            "Switch" -> defaults.switch.widthDp to defaults.switch.heightDp
            else -> defaults.checkbox.sizeDp to defaults.checkbox.sizeDp
        }
        return SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(widthDp)),
            vertical = IrValue.Known(SizingRule.FIXED(heightDp)),
            minimumInteractiveSizeDp = selectionControlTouchTarget(call, calleeName, context)
        )
    }

    /**
     * Reads whether the click handler of a selection control is `null`. The handler is the second
     * argument: `onCheckedChange` for `Checkbox` and `Switch`, `onClick` for `TriStateCheckbox` and
     * `RadioButton`. A lambda or function reference gives the touch target, `null` gives none, and a
     * value that cannot be followed to either gives [IrValue.Unknown].
     */
    private fun selectionControlTouchTarget(
        call: KtCallExpression,
        calleeName: String,
        context: TransformContext
    ): IrValue<Float> {
        val parameter = if (calleeName == "Checkbox" || calleeName == "Switch") "onCheckedChange" else "onClick"
        val arg = PsiExpressionUtils.findArgumentExpression(call, parameter, positionalIndex = 1)
            ?: return IrValue.Unknown("$calleeName click handler could not be read")
        val handler = PsiExpressionUtils.resolveValue(arg, context.effectiveDeclarations)
        return when {
            handler.text == "null" -> IrValue.Absent
            handler is KtLambdaExpression || handler is KtCallableReferenceExpression ->
                IrValue.Known(context.material3.minInteractiveSizeDp)
            else -> IrValue.Unknown("$calleeName click handler may be null")
        }
    }

    /**
     * Resolves the intrinsic size of a Compose `Icon(...)` call before call-site modifiers are applied.
     *
     * - `Icons.*` (or named `imageVector` that is not a `vectorResource`) uses Material 3's 24dp default.
     * - `painterResource(R.drawable.foo)` / `vectorResource(R.drawable.foo)` reads `android:width` and
     *   `android:height` from the vector XML when available, and otherwise stays unknown.
     * - Unresolvable painters or bitmaps stay unknown rather than assuming 24dp.
     */
    private fun extractIconConstraints(call: KtCallExpression, context: TransformContext): SizingConstraints {
        val bitmapArg = PsiExpressionUtils.findArgumentExpression(call, "bitmap")
        if (bitmapArg != null) return unknownIconConstraints("Icon size comes from bitmap resource")

        val painterArg = PsiExpressionUtils.findArgumentExpression(call, "painter")
        if (painterArg != null) return extractDrawableIconConstraints(painterArg, context)

        val imageVectorArg = PsiExpressionUtils.findArgumentExpression(call, "imageVector")
        if (imageVectorArg != null) {
            val resolved = PsiExpressionUtils.resolveValue(imageVectorArg, context.effectiveDeclarations)
            if (isDrawableResourceCall(resolved)) {
                return extractDrawableIconConstraints(resolved, context)
            }
            return defaultIconConstraints(context.material3)
        }

        val positionalArg = PsiExpressionUtils.findArgumentExpression(call, "imageVector", positionalIndex = 0)
            ?: return defaultIconConstraints(context.material3)
        val resolved = PsiExpressionUtils.resolveValue(positionalArg, context.effectiveDeclarations)
        if (isMaterialIconsReference(resolved)) return defaultIconConstraints(context.material3)
        if (isDrawableResourceCall(resolved)) return extractDrawableIconConstraints(resolved, context)
        return unknownIconConstraints("Icon intrinsic size could not be read")
    }

    /**
     * Resolves intrinsic dp dimensions for `painterResource(R.drawable.x)` or `vectorResource(R.drawable.x)`.
     */
    private fun extractDrawableIconConstraints(arg: KtExpression, context: TransformContext): SizingConstraints {
        val resolved = PsiExpressionUtils.resolveValue(arg, context.effectiveDeclarations)
        val resourceCall = PsiExpressionUtils.extractCallExpression(resolved)
            ?: return unknownIconConstraints("Icon intrinsic size comes from painter resource")
        val callee = PsiExpressionUtils.extractIdentifierName(resourceCall)
        if (callee != "painterResource" && callee != "vectorResource") {
            return unknownIconConstraints("Icon intrinsic size comes from painter resource")
        }
        val idArg = PsiExpressionUtils.findArgumentExpression(resourceCall, "id", positionalIndex = 0)
            ?: return unknownIconConstraints("Icon drawable resource id could not be read")
        val resolvedId = PsiExpressionUtils.resolveValue(idArg, context.effectiveDeclarations)
        val resourceName = extractDrawableResourceName(resolvedId)
            ?: return unknownIconConstraints("Icon drawable resource could not be resolved")
        val size = context.drawableResources?.resolveVectorSize(resourceName)
            ?: return unknownIconConstraints("Icon drawable '$resourceName' size could not be read")
        return SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(size.widthDp)),
            vertical = IrValue.Known(SizingRule.FIXED(size.heightDp))
        )
    }

    /** Extracts `<name>` from `R.drawable.<name>`, `CoreR.drawable.<name>`, or `pkg.R.drawable.<name>`. */
    private fun extractDrawableResourceName(expr: KtExpression): String? {
        val match = DRAWABLE_RESOURCE_REGEX.matchEntire(expr.text.trim()) ?: return null
        return match.groupValues[1]
    }

    private fun isMaterialIconsReference(expr: KtExpression): Boolean {
        val text = expr.text
        return text.startsWith("Icons.") || text.contains(".Icons.")
    }

    private fun isDrawableResourceCall(expr: KtExpression): Boolean {
        val name = PsiExpressionUtils.extractCallExpression(expr)?.let(PsiExpressionUtils::extractIdentifierName)
        return name == "painterResource" || name == "vectorResource"
    }

    private fun unknownIconConstraints(reason: String): SizingConstraints = SizingConstraints(
        horizontal = IrValue.Unknown(reason),
        vertical = IrValue.Unknown(reason)
    )

    /**
     * Extracts the foreground `tint` argument from a Compose `Icon(...)` call.
     *
     * - Omitted `tint` or `LocalContentColor.current` -> [IrValue.Unknown] (inherited at runtime).
     * - `Color.Unspecified` -> [IrValue.Absent] (tinting explicitly disabled).
     * - Literal colors (including `.copy(alpha = ...)`) and theme/color references -> [IrValue.Known].
     */
    private fun extractIconTint(call: KtCallExpression, context: TransformContext): IrValue<ColorValue> {
        val arg = PsiExpressionUtils.findArgumentExpression(call, "tint", positionalIndex = 3)
            ?: return IrValue.Unknown("Icon tint is inherited from LocalContentColor")
        val expr = PsiExpressionUtils.resolveValue(arg, context.effectiveDeclarations)

        return when (expr.text) {
            in UNSPECIFIED_COLORS -> IrValue.Absent
            in LOCAL_CONTENT_COLORS -> IrValue.Unknown("Icon tint is inherited from LocalContentColor")
            else -> extractSemanticColor(expr, context.themeTokens, context.effectiveDeclarations)
                .knownOrUnknown("Icon tint could not be read")
        }
    }

    /**
     * Returns the size of a Material 3 icon, 24dp, for example `Icon(Icons.Default.Info, null)` without
     * `Modifier.size(...)`. Vector drawables in the Material icon set use the same size.
     */
    private fun defaultIconConstraints(defaults: Material3Defaults): SizingConstraints = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.FIXED(defaults.icon.sizeDp)),
        vertical = IrValue.Known(SizingRule.FIXED(defaults.icon.sizeDp))
    )

    private companion object {
        // The arrow of an exposed dropdown field, `ExposedDropdownMenuDefaults.TrailingIcon(expanded)`.
        const val EXPOSED_DROPDOWN_TRAILING_ICON = "ExposedDropdownMenuDefaults.TrailingIcon"

        // Matches `R.drawable.ic_back`, `CoreR.drawable.ic_back`, or `com.example.R.drawable.ic_back`.
        val DRAWABLE_RESOURCE_REGEX = Regex("""(?:[A-Za-z_][A-Za-z0-9_.]*\.)?drawable\.([A-Za-z_][A-Za-z0-9_]*)""")

        // Image leaves from Compose and third-party image/animation libraries.
        val IMAGE_LEAVES: Set<String> = setOf(
            "Image",
            "AsyncImage",
            "SubcomposeAsyncImage",
            "GlideImage",
            "LottieAnimation"
        )

        // Selection controls with a fixed Material 3 size, e.g. `Checkbox(checked, onCheckedChange)`.
        val SELECTION_CONTROLS: Set<String> = setOf("Checkbox", "TriStateCheckbox", "RadioButton", "Switch")
        const val SELECTION_CONTROL_STYLE_REASON = "Selection control visual styling is managed by Material 3"
        const val OPAQUE_CONTROL_SIZE_REASON = "Opaque control dimensions are managed by the component"
        val COMPOSITE_CONTROLS: Set<String> = setOf(
            "TimeInput",
            "TimePicker",
            "DatePicker",
            "DateRangePicker",
            "GoogleMap",
            "AndroidView",
            "AndroidViewBinding",
            "PlayerSurface",
            "CameraXViewfinder",
            "CartesianChartHost"
        )
        val OPAQUE_CONTROLS: Set<String> = setOf(
            "LinearProgressIndicator",
            "CircularProgressIndicator",
            "Slider",
            "RangeSlider"
        ) + COMPOSITE_CONTROLS
        val SELECTION_CONTROL_STYLE = StyleProperties(
            background = IrValue.Unknown(SELECTION_CONTROL_STYLE_REASON),
            cornerRadius = IrValue.Unknown(SELECTION_CONTROL_STYLE_REASON),
            border = IrValue.Unknown(SELECTION_CONTROL_STYLE_REASON)
        )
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
