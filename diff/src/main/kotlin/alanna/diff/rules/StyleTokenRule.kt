package alanna.diff.rules

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownHexes
import alanna.core.ir.knownValue
import alanna.core.ir.withAlpha
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.formatDecimal
import alanna.diff.engine.formatDp
import alanna.diff.rules.StyleTokenRule.Companion.BACKGROUND_GRADIENT_MISMATCH
import alanna.diff.rules.StyleTokenRule.Companion.HARDCODED_TEXT_DP_WARNING
import java.util.Locale
import kotlin.math.abs

/**
 * Rule 4: Styling, Color/Theme Tokens, Typography, CornerRadius, BorderStroke, and Static Text-Unit
 * Smell Evaluator (FR-09, FR-13, FR-15, NFR-07).
 *
 * Evaluates matched `(figma, compose)` [LayoutNode] pairs using purely canonical IR semantics:
 * 1. **Colors & theme tokens:** Compares solid background fills (with optional `alphaOverride`),
 *    text colors, icon tints, and border colors across [ColorValue.Literal] and
 *    [ColorValue.TokenRef] (`resolvedHex` / `resolvedDarkHex`), normalizing hex strings to uppercase
 *    8-digit `#AARRGGBB` under [Locale.ROOT].
 * 2. **Typography & static text code-smells:** Validates `fontSizeSp` (within 0.1sp epsilon) and
 *    `fontWeight`, `fontFamily`, and explicit `lineHeightSp`, and flags hardcoded `.dp` text sizes
 *    (`TextNode.hardcodedFontSizeDp`) as
 *    [HARDCODED_TEXT_DP_WARNING] (`WARNING`).
 * 3. **Corner radii & circular shapes:** Compares uniform and per-corner radii within
 *    `ValidationContext.toleranceDp`, and recognizes circle/pill equivalence when only one side
 *    uses [CornerRadius.isCircular] and the other specifies a pill-sized uniform dp radius.
 * 4. **Border strokes:** Compares `BorderStroke.widthDp` within `ValidationContext.toleranceDp` and
 *    `BorderStroke.color` when both sides provide `IrValue.Known` values.
 */
class StyleTokenRule : LayoutValidationRule {

    override val ruleId: String = RULE_ID

    /**
     * Evaluates styling, color tokens, typography, corner radii, borders, and static text-unit
     * smells for a matched node pair.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context providing dp tolerance and parent metadata.
     * @return Deterministic list of styling diagnostics for this node pair.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> = buildList {
        validateBackground(figma, compose, context, this)
        validateTypography(figma, compose, context, this)
        validateIconTint(figma, compose, context, this)
        validateCornerRadius(figma, compose, context, this)
        validateBorder(figma, compose, context, this)
        // TODO: Diff StyleProperties.elevationDp once Figma shadow effects are mapped to Compose elevation.
        // TODO: Diff StyleProperties.clipsContent once `Modifier.clip(shape)` sets it too. Figma sets it when a frame crops a child, but Compose only sets it from `Modifier.clipToBounds()`.
    }

    /**
     * Compares container or shape backgrounds when both nodes specify `IrValue.Known`: two solid fills, two
     * gradients, or a gradient against a solid fill.
     */
    private fun validateBackground(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val (figmaBg, composeBg) = context.compareOrNote(
            "background", figma, compose, figma.style.background, compose.style.background
        ) ?: return
        if (figmaBg is BackgroundStyle.Gradient && composeBg is BackgroundStyle.Gradient) {
            validateGradient(figma, compose, figmaBg, composeBg, context)?.let(diagnostics::add)
            return
        }
        if (figmaBg is BackgroundStyle.Gradient || composeBg is BackgroundStyle.Gradient) {
            findGradientAgainstSolid(figma, compose, figmaBg, composeBg, context)?.let(diagnostics::add)
            return
        }
        if (figmaBg is BackgroundStyle.Solid && composeBg is BackgroundStyle.Solid) {
            validateColor(
                figmaColor = figmaBg.color,
                composeColor = composeBg.color,
                figmaAlpha = figmaBg.alphaOverride,
                composeAlpha = composeBg.alphaOverride,
                diagnosticRuleId = BACKGROUND_COLOR_MISMATCH,
                propertyLabel = "background color",
                figma = figma,
                compose = compose,
                context = context,
                diagnostics = diagnostics
            )
        }
    }

    /**
     * Compares two linear gradients by direction, colours and stop positions. A Compose gradient
     * without stops, e.g. `Brush.verticalGradient(listOf(Black, White))`, spreads its colours evenly.
     * Theme colours match when all of them fit in the light theme, or all of them in the dark theme.
     *
     * @param figma Design node.
     * @param compose Compose node.
     * @param expected Gradient read from the design.
     * @param actual Gradient read from the Compose code.
     * @param context Context that records a gradient colour that could not be read.
     * @return A [BACKGROUND_GRADIENT_MISMATCH] diagnostic, or `null` when the gradients are equal or a
     *   colour is not known as a hex value.
     */
    private fun validateGradient(
        figma: LayoutNode,
        compose: LayoutNode,
        expected: BackgroundStyle.Gradient,
        actual: BackgroundStyle.Gradient,
        context: ValidationContext
    ): LayoutDiagnostic? {
        val expectedColors = expected.colors.mapNotNull { it.hexValue.knownValue() }
        val actualThemes = readableThemesOf(actual)
        if (expectedColors.size < expected.colors.size || actualThemes.isEmpty()) {
            val unreadable = (expected.colors + actual.colors).first { it.hexValue.knownValue() == null }
            context.noteNotCompared("background gradient", unreadableColorReason(unreadable), figma, compose)
            return null
        }
        val sameOffsets = gradientOffsets(expected).zip(gradientOffsets(actual))
            .all { (first, second) -> abs(first - second) <= 0.001f }
        if (expected.orientation == actual.orientation && expectedColors in actualThemes && sameOffsets) return null
        return LayoutDiagnostic(
            ruleId = BACKGROUND_GRADIENT_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Linear gradient differs in color, stop position or axis.",
            expected = "${expected.orientation} ${expectedColors.zip(gradientOffsets(expected))}",
            actual = "${actual.orientation} ${actualThemes.first().zip(gradientOffsets(actual))}"
        ).withNodes(figma, compose)
    }

    /**
     * Reports a gradient on one side and a solid fill on the other, e.g. `background(Color.White)` for a design
     * that fades from black to white. A gradient with one colour at every stop looks like a solid fill, so it is
     * recorded as not compared, like a colour that could not be read.
     *
     * @param figma Design node.
     * @param compose Compose node.
     * @param expected Background read from the design.
     * @param actual Background read from the Compose code.
     * @param context Context that records a background that is not compared.
     * @return A [BACKGROUND_GRADIENT_MISMATCH] diagnostic, or `null` when the backgrounds are not compared.
     */
    private fun findGradientAgainstSolid(
        figma: LayoutNode,
        compose: LayoutNode,
        expected: BackgroundStyle,
        actual: BackgroundStyle,
        context: ValidationContext
    ): LayoutDiagnostic? {
        val unreadable = (colorsOf(expected) + colorsOf(actual)).firstOrNull { it.hexValue.knownValue() == null }
        if (unreadable != null) {
            context.noteNotCompared("background", unreadableColorReason(unreadable), figma, compose)
            return null
        }
        val gradient = listOf(expected, actual).filterIsInstance<BackgroundStyle.Gradient>().first()
        if (readableThemesOf(gradient).any { theme -> theme.distinct().size == 1 }) {
            context.noteNotCompared("background", "A gradient with one color is not compared with a solid fill", figma, compose)
            return null
        }
        return LayoutDiagnostic(
            ruleId = BACKGROUND_GRADIENT_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected a ${fillLabel(expected)}, found a ${fillLabel(actual)}.",
            expected = formatFill(expected),
            actual = formatFill(actual)
        ).withNodes(figma, compose)
    }

    private fun colorsOf(background: BackgroundStyle): List<ColorValue> = when (background) {
        is BackgroundStyle.Solid -> listOf(background.color)
        is BackgroundStyle.Gradient -> background.colors
    }

    private fun fillLabel(background: BackgroundStyle): String = when (background) {
        is BackgroundStyle.Solid -> "solid background color"
        is BackgroundStyle.Gradient -> "linear gradient"
    }

    /** Formats a readable background, e.g. `#FFFFFFFF` or `VERTICAL [#FF000000, #FFFFFFFF]`. */
    private fun formatFill(background: BackgroundStyle): String {
        val hexes = colorsOf(background).mapNotNull { it.hexValue.knownValue() }
        return if (background is BackgroundStyle.Gradient) "${background.orientation} $hexes" else hexes.first()
    }

    /** Returns the colours of [gradient] in the light and the dark theme, leaving out a theme with an unreadable colour. */
    private fun readableThemesOf(gradient: BackgroundStyle.Gradient): List<List<String>> =
        listOf(gradient.colors.map { it.hexValue }, gradient.colors.map(::darkHexOf))
            .map { theme -> theme.mapNotNull { it.knownValue() } }
            .filter { it.size == gradient.colors.size }

    /** Returns the dark theme value of a token, or the value of a literal, which is the same in both themes. */
    private fun darkHexOf(color: ColorValue): IrValue<String> =
        if (color is ColorValue.TokenRef) color.resolvedDarkHex else color.hexValue

    /** Resolves the uniformly distributed stops of an implicit Compose color list. */
    private fun gradientOffsets(gradient: BackgroundStyle.Gradient): List<Float> =
        gradient.stopOffsets.ifEmpty { gradient.colors.indices.map { it.toFloat() / (gradient.colors.size - 1).coerceAtLeast(1) } }

    /**
     * Emits [HARDCODED_TEXT_DP_WARNING] when Compose text uses hardcoded `.dp`, and compares
     * typography and color when both nodes are [TextNode]s.
     */
    private fun validateTypography(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (figma !is TextNode || compose !is TextNode) {
            return
        }

        compose.hardcodedFontSizeDp?.let { hardcodedDp ->
            val actualDp = formatDp(hardcodedDp)
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = HARDCODED_TEXT_DP_WARNING,
                    severity = DiagnosticSeverity.WARNING,
                    message = "Text uses hardcoded dp size ($actualDp) instead of scalable sp units; this breaks user font-scaling accessibility.",
                    expected = figma.fontSizeSp.knownValue()?.let(::formatSp),
                    actual = actualDp
                ).withNodes(figma, compose)
            )
        }

        validateFontSize(figma, compose, context)?.let(diagnostics::add)

        validateFontWeight(figma, compose, context)?.let(diagnostics::add)

        validateFontFamily(figma, compose, context)?.let(diagnostics::add)
        validateLineHeight(figma, compose, context)?.let(diagnostics::add)
        validateTextAlignment(figma, compose, context)?.let(diagnostics::add)

        context.compareOrNote("text color", figma, compose, figma.color, compose.color)?.let { (expectedColor, actualColor) ->
            validateColor(
                figmaColor = expectedColor,
                composeColor = actualColor,
                figmaAlpha = IrValue.Absent,
                composeAlpha = IrValue.Absent,
                diagnosticRuleId = TEXT_COLOR_MISMATCH,
                propertyLabel = "text color",
                figma = figma,
                compose = compose,
                context = context,
                diagnostics = diagnostics
            )
        }

        // TODO: Diff TextNode.maxLines, TextNode.overflow, and TextNode.typographyRole once aligned across Figma and Compose transformers.
    }

    /**
     * Resolves a logical edge to a physical one. Alanna compares left-to-right layouts only, so
     * `TextAlign.Start` is the left edge and `TextAlign.End` the right edge.
     *
     * @param alignment Text alignment from the design or the Compose code.
     * @return The physical alignment, e.g. LEFT for START.
     */
    private fun resolveAlignment(alignment: TextAlign): TextAlign = when (alignment) {
        TextAlign.START -> TextAlign.LEFT
        TextAlign.END -> TextAlign.RIGHT
        else -> alignment
    }

    /**
     * Compares explicit text alignment after resolving logical edges, e.g. a design text aligned left
     * matches `TextAlign.Start`, while `TextAlign.Center` does not.
     *
     * @param figma Design text.
     * @param compose Compose text.
     * @param context Context that records an alignment that could not be read.
     * @return A `TEXT_ALIGNMENT_MISMATCH` diagnostic, or `null` when both are known and equal or one is unknown.
     */
    private fun validateTextAlignment(figma: TextNode, compose: TextNode, context: ValidationContext): LayoutDiagnostic? {
        val (expected, actual) = context.compareOrNote("text alignment", figma, compose, figma.textAlign, compose.textAlign)
            ?: return null
        if (expected == actual) return null
        val expectedEdge = resolveAlignment(expected)
        val actualEdge = resolveAlignment(actual)
        if (expectedEdge == actualEdge) return null
        return LayoutDiagnostic(
            ruleId = TEXT_ALIGNMENT_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Text alignment differs from the design.",
            expected = expectedEdge.name,
            actual = actualEdge.name
        ).withNodes(figma, compose)
    }

    /**
     * Reports a font-size mismatch only when every reachable size is beyond the tolerance. A size
     * that cannot be read on either side, e.g. `style = styleFor(level)`, is recorded as not compared.
     */
    private fun validateFontSize(figma: TextNode, compose: TextNode, context: ValidationContext): LayoutDiagnostic? {
        val expected = knownOrNote("font size", figma, compose, figma.fontSizeSp, context) ?: return null
        val size = compose.fontSizeSp.knownValue()
        val values = size?.let(::listOf) ?: compose.possibleFontSizesSp.sorted()
        if (values.isEmpty()) {
            noteUnknown("font size", figma, compose, compose.fontSizeSp, context)
            return null
        }
        if (values.any { abs(expected - it) <= FONT_SIZE_SP_TOLERANCE }) return null
        val actual = values.joinToString(" or ", transform = ::formatSp)
        return valueMismatch(FONT_SIZE_MISMATCH, "font size", formatSp(expected), actual, figma, compose)
    }

    /** Reports a font-weight mismatch only when every known Compose alternative differs. */
    private fun validateFontWeight(figma: TextNode, compose: TextNode, context: ValidationContext): LayoutDiagnostic? {
        val expected = knownOrNote("font weight", figma, compose, figma.fontWeight, context) ?: return null
        val known = compose.fontWeight.knownValue()
        val actual = if (known != null) {
            if (expected == known) return null
            known.toString()
        } else {
            val candidates = compose.possibleFontWeights
            if (candidates.isEmpty()) {
                noteUnknown("font weight", figma, compose, compose.fontWeight, context)
                return null
            }
            if (expected in candidates) return null
            candidates.sorted().joinToString(" or ")
        }
        return valueMismatch(FONT_WEIGHT_MISMATCH, "font weight", expected.toString(), actual, figma, compose)
    }

    /** Reports different known family names while ignoring differences in capitalization. */
    private fun validateFontFamily(figma: TextNode, compose: TextNode, context: ValidationContext): LayoutDiagnostic? {
        val (expected, actual) = context.compareOrNote("font family", figma, compose, figma.fontFamily, compose.fontFamily)
            ?: return null
        if (expected.equals(actual, ignoreCase = true)) return null
        return valueMismatch(FONT_FAMILY_MISMATCH, "font family", expected, actual, figma, compose)
    }

    /** Reports an explicit nominal line-height difference beyond the text measurement tolerance. */
    private fun validateLineHeight(figma: TextNode, compose: TextNode, context: ValidationContext): LayoutDiagnostic? {
        val (expected, actual) = context.compareOrNote("line height", figma, compose, figma.lineHeightSp, compose.lineHeightSp)
            ?: return null
        if (abs(expected - actual) <= FONT_SIZE_SP_TOLERANCE) return null
        return valueMismatch(LINE_HEIGHT_MISMATCH, "line height", formatSp(expected), formatSp(actual), figma, compose)
    }

    /**
     * Compares `LeafNode.tint` colors when both nodes represent [LeafKind.ICON] elements.
     */
    private fun validateIconTint(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (figma !is LeafNode || compose !is LeafNode) {
            return
        }
        if (figma.kind != LeafKind.ICON || compose.kind != LeafKind.ICON) {
            return
        }
        val (expectedTint, actualTint) = context.compareOrNote("icon tint", figma, compose, figma.tint, compose.tint) ?: return
        validateColor(
            figmaColor = expectedTint,
            composeColor = actualTint,
            figmaAlpha = IrValue.Absent,
            composeAlpha = IrValue.Absent,
            diagnosticRuleId = ICON_TINT_MISMATCH,
            propertyLabel = "icon tint",
            figma = figma,
            compose = compose,
            context = context,
            diagnostics = diagnostics
        )
    }

    /**
     * Compares [CornerRadius] specifications, supporting uniform radii, per-corner radii, and
     * pill/circle equivalence when only one side uses [CornerRadius.isCircular].
     */
    private fun validateCornerRadius(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val (figmaRadius, composeRadius) = context.compareOrNote(
            "corner radius", figma, compose, figma.style.cornerRadius, compose.style.cornerRadius
        ) ?: return

        if (figmaRadius.isCircular && composeRadius.isCircular) {
            return
        }

        if (figmaRadius.isCircular != composeRadius.isCircular) {
            validateCircularVsNumericCornerRadius(figmaRadius, composeRadius, figma, compose, context, diagnostics)
            return
        }

        if (figmaRadius.isUniform && composeRadius.isUniform) {
            val mismatch = findDpMismatch(
                figmaRadius.topStartDp, composeRadius.topStartDp, context, "corner radius", figma, compose
            ) ?: return
            diagnostics.add(valueMismatch(CORNER_RADIUS_MISMATCH, "corner radius", formatDp(mismatch.expectedDp), formatDp(mismatch.actualDp), figma, compose))
            return
        }

        for (corner in CornerSlot.entries) {
            val mismatch = findDpMismatch(
                corner.select(figmaRadius), corner.select(composeRadius), context, "${corner.label} corner radius", figma, compose
            ) ?: continue
            diagnostics.add(valueMismatch(corner.ruleId, "${corner.label} corner radius", formatDp(mismatch.expectedDp), formatDp(mismatch.actualDp), figma, compose))
        }
    }

    /**
     * Evaluates pill/circle equivalence when one side is circular (`isCircular = true`) and the other
     * specifies explicit numeric corner radii (for example Figma's numeric 24dp or 999dp pill corners).
     * A radius within [ValidationContext.DESIGN_ROUNDING_DP] of half the shortest side counts as a pill.
     */
    private fun validateCircularVsNumericCornerRadius(
        figmaRadius: CornerRadius,
        composeRadius: CornerRadius,
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val numeric = if (figmaRadius.isCircular) composeRadius else figmaRadius
        val corners = listOf(numeric.topStartDp, numeric.topEndDp, numeric.bottomEndDp, numeric.bottomStartDp)
        val unknown = corners.firstNotNullOfOrNull { it as? IrValue.Unknown }
        if (unknown != null) {
            context.noteNotCompared("corner radius", unknown.reason ?: "A corner radius is unknown", figma, compose)
            return
        }

        if (numeric.isUniform) {
            val radiusDp = (numeric.topStartDp as IrValue.Known).value
            val minSideDp = resolveMinFixedDimensionDp(figma, compose)
            val requiredRadiusDp = if (minSideDp != null) minSideDp / 2f else FALLBACK_PILL_RADIUS_DP
            if (radiusDp + ValidationContext.DESIGN_ROUNDING_DP >= requiredRadiusDp) {
                return
            }
        }

        val expectedLabel = formatCornerRadius(figmaRadius)
        val actualLabel = formatCornerRadius(composeRadius)
        diagnostics.add(valueMismatch(CORNER_RADIUS_MISMATCH, "corner radius", expectedLabel, actualLabel, figma, compose))
    }

    /**
     * Compares `BorderStroke.widthDp` and `BorderStroke.color` when both nodes define a known border.
     */
    private fun validateBorder(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val (figmaBorder, composeBorder) = context.compareOrNote(
            "border", figma, compose, figma.style.border, compose.style.border
        ) ?: return

        findDpMismatch(figmaBorder.widthDp, composeBorder.widthDp, context, "border width", figma, compose)?.let { mismatch ->
            diagnostics.add(valueMismatch(BORDER_WIDTH_MISMATCH, "border width", formatDp(mismatch.expectedDp), formatDp(mismatch.actualDp), figma, compose))
        }

        context.compareOrNote("border color", figma, compose, figmaBorder.color, composeBorder.color)?.let { (expectedColor, actualColor) ->
            validateColor(
                figmaColor = expectedColor,
                composeColor = actualColor,
                figmaAlpha = IrValue.Absent,
                composeAlpha = IrValue.Absent,
                diagnosticRuleId = BORDER_COLOR_MISMATCH,
                propertyLabel = "border color",
                figma = figma,
                compose = compose,
                context = context,
                diagnostics = diagnostics
            )
        }
    }

    /**
     * Resolves normalized `#AARRGGBB` candidate hexes for both sides (folding `alphaOverride` when
     * present) and emits [diagnosticRuleId] if no candidate hex matches across sides.
     *
     * Skips the comparison when either `alphaOverride` is [IrValue.Unknown] or either color yields
     * zero statically resolved hex values (NFR-07), and records it in the context as not compared,
     * e.g. `MaterialTheme.colorScheme.primary` when the theme file could not be read.
     */
    private fun validateColor(
        figmaColor: ColorValue,
        composeColor: ColorValue,
        figmaAlpha: IrValue<Float>,
        composeAlpha: IrValue<Float>,
        diagnosticRuleId: String,
        propertyLabel: String,
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val unknownAlpha = (figmaAlpha as? IrValue.Unknown) ?: (composeAlpha as? IrValue.Unknown)
        if (unknownAlpha != null) {
            context.noteNotCompared(propertyLabel, unknownAlpha.reason ?: "The color alpha is unknown", figma, compose)
            return
        }

        val figmaHexes = resolveCandidateHexes(figmaColor, figmaAlpha)
        val composeHexes = resolveCandidateHexes(composeColor, composeAlpha)
        if (figmaHexes.isEmpty() || composeHexes.isEmpty()) {
            val unreadable = if (figmaHexes.isEmpty()) figmaColor else composeColor
            context.noteNotCompared(propertyLabel, unreadableColorReason(unreadable), figma, compose)
            return
        }

        if (composeHexes.any { it in figmaHexes }) {
            return
        }

        val expectedLabel = formatColorForDiagnostic(figmaColor, figmaHexes)
        val actualLabel = formatColorForDiagnostic(composeColor, composeHexes)
        diagnostics.add(valueMismatch(diagnosticRuleId, propertyLabel, expectedLabel, actualLabel, figma, compose))
    }

    /**
     * Collects distinct normalized `#AARRGGBB` hex candidates for [color], applying [alphaOverride]
     * when statically known.
     */
    private fun resolveCandidateHexes(
        color: ColorValue,
        alphaOverride: IrValue<Float>
    ): List<String> {
        val baseHexes = color.knownHexes().mapNotNull(::normalizeArgbHex).distinct()
        if (baseHexes.isEmpty()) {
            return emptyList()
        }

        val alpha = alphaOverride.knownValue() ?: return baseHexes
        return baseHexes.map { withAlpha(it, alpha) }.distinct()
    }

    /**
     * Normalizes a 6-digit (`#RRGGBB`) or 8-digit (`#AARRGGBB`) hex string to uppercase 8-digit
     * `#AARRGGBB` using [Locale.ROOT], returning `null` if malformed.
     */
    private fun normalizeArgbHex(raw: String): String? {
        val cleaned = raw.trim().removePrefix("#").uppercase(Locale.ROOT)
        if (!cleaned.all { it in '0'..'9' || it in 'A'..'F' }) {
            return null
        }
        return when (cleaned.length) {
            8 -> "#$cleaned"
            6 -> "#FF$cleaned"
            else -> null
        }
    }

    /**
     * Explains why [color] has no hex value, e.g. a theme token that could not be resolved.
     */
    private fun unreadableColorReason(color: ColorValue): String = when (color) {
        is ColorValue.Literal -> "Color '${color.hex}' could not be read"
        is ColorValue.TokenRef -> (color.resolvedHex as? IrValue.Unknown)?.reason
            ?: "Theme color '${color.name}' could not be resolved"
    }

    /**
     * Returns the known value of [value], or records [property] as not compared when [value] is
     * unknown. An absent value returns `null` without a record.
     */
    private fun <T : Any> knownOrNote(
        property: String,
        figma: LayoutNode,
        compose: LayoutNode,
        value: IrValue<T>,
        context: ValidationContext
    ): T? {
        noteUnknown(property, figma, compose, value, context)
        return value.knownValue()
    }

    /** Records [property] as not compared when [value] is unknown. */
    private fun noteUnknown(
        property: String,
        figma: LayoutNode,
        compose: LayoutNode,
        value: IrValue<*>,
        context: ValidationContext
    ) {
        if (value is IrValue.Unknown) context.noteNotCompared(property, value.reason ?: "Value is unknown", figma, compose)
    }

    private fun formatColorForDiagnostic(color: ColorValue, resolvedHexes: List<String>): String =
        when (color) {
            is ColorValue.Literal -> resolvedHexes.first()
            is ColorValue.TokenRef -> "${color.name} (${resolvedHexes.joinToString(" / ")})"
        }

    /**
     * Resolves the smallest positive `FIXED` width or height in dp from [figma] first, falling back
     * to [compose] if Figma uses non-fixed constraints on both axes.
     */
    private fun resolveMinFixedDimensionDp(figma: LayoutNode, compose: LayoutNode): Float? {
        val figmaFixed = extractPositiveFixedDps(figma)
        if (figmaFixed.isNotEmpty()) {
            return figmaFixed.min()
        }
        return extractPositiveFixedDps(compose).minOrNull()
    }

    private fun extractPositiveFixedDps(node: LayoutNode): List<Float> =
        listOf(node.constraints.horizontal, node.constraints.vertical).mapNotNull { axis ->
            val dp = axis.fixedDpOrNull() ?: return@mapNotNull null
            dp.takeIf { it.isFinite() && it > 0f }
        }

    /**
     * Formats a corner radius for a message: `circular`, one dp value, or all four corners.
     */
    private fun formatCornerRadius(radius: CornerRadius): String {
        if (radius.isCircular) {
            return "circular"
        }
        if (radius.isUniform) {
            return formatDp((radius.topStartDp as IrValue.Known).value)
        }
        val formattedCorners = CornerSlot.entries.map { slot ->
            when (val corner = slot.select(radius)) {
                is IrValue.Known -> formatDp(corner.value)
                is IrValue.Unknown -> "unknown"
                IrValue.Absent -> "0dp"
            }
        }
        return "(${formattedCorners.joinToString(", ")})"
    }

    private fun formatSp(value: Float): String = "${formatDecimal(value)}sp"

    /**
     * One corner of a shape with its message label and rule ID.
     */
    private enum class CornerSlot(
        val label: String,
        val ruleId: String
    ) {
        TOP_START("top-start", CORNER_RADIUS_TOP_START_MISMATCH),
        TOP_END("top-end", CORNER_RADIUS_TOP_END_MISMATCH),
        BOTTOM_END("bottom-end", CORNER_RADIUS_BOTTOM_END_MISMATCH),
        BOTTOM_START("bottom-start", CORNER_RADIUS_BOTTOM_START_MISMATCH);

        /**
         * Returns the radius of this corner.
         */
        fun select(radius: CornerRadius): IrValue<Float> = when (this) {
            TOP_START -> radius.topStartDp
            TOP_END -> radius.topEndDp
            BOTTOM_END -> radius.bottomEndDp
            BOTTOM_START -> radius.bottomStartDp
        }
    }

    companion object {
        /** Unique identifier registering this rule in [CompositeRuleEngine]. */
        const val RULE_ID: String = "STYLE_TOKEN"

        /** Diagnostic ID emitted when solid background colors disagree. */
        const val BACKGROUND_COLOR_MISMATCH: String = "BACKGROUND_COLOR_MISMATCH"

        /** Diagnostic ID emitted when linear gradients differ, or when only one side has a gradient. */
        const val BACKGROUND_GRADIENT_MISMATCH: String = "BACKGROUND_GRADIENT_MISMATCH"

        /** Diagnostic ID emitted when text alignments differ after resolving start and end to left and right. */
        const val TEXT_ALIGNMENT_MISMATCH: String = "TEXT_ALIGNMENT_MISMATCH"

        /** Diagnostic ID emitted when text colors disagree. */
        const val TEXT_COLOR_MISMATCH: String = "TEXT_COLOR_MISMATCH"

        /** Diagnostic ID emitted when icon tint colors disagree. */
        const val ICON_TINT_MISMATCH: String = "ICON_TINT_MISMATCH"

        /** Diagnostic ID emitted when border stroke colors disagree. */
        const val BORDER_COLOR_MISMATCH: String = "BORDER_COLOR_MISMATCH"

        /** Diagnostic ID emitted when border stroke widths disagree beyond tolerance. */
        const val BORDER_WIDTH_MISMATCH: String = "BORDER_WIDTH_MISMATCH"

        /** Diagnostic ID emitted when text font sizes disagree beyond 0.1sp. */
        const val FONT_SIZE_MISMATCH: String = "FONT_SIZE_MISMATCH"

        /** Diagnostic ID emitted when text font weights disagree. */
        const val FONT_WEIGHT_MISMATCH: String = "FONT_WEIGHT_MISMATCH"

        /** Diagnostic ID emitted when known typeface families disagree. */
        const val FONT_FAMILY_MISMATCH: String = "FONT_FAMILY_MISMATCH"

        /** Diagnostic ID emitted when nominal line heights disagree beyond 0.1sp. */
        const val LINE_HEIGHT_MISMATCH: String = "LINE_HEIGHT_MISMATCH"

        /** Diagnostic ID emitted when uniform corner radii or circularity expectations disagree. */
        const val CORNER_RADIUS_MISMATCH: String = "CORNER_RADIUS_MISMATCH"

        /** Diagnostic ID emitted when asymmetric top-start corner radii disagree beyond tolerance. */
        const val CORNER_RADIUS_TOP_START_MISMATCH: String = "CORNER_RADIUS_TOP_START_MISMATCH"

        /** Diagnostic ID emitted when asymmetric top-end corner radii disagree beyond tolerance. */
        const val CORNER_RADIUS_TOP_END_MISMATCH: String = "CORNER_RADIUS_TOP_END_MISMATCH"

        /** Diagnostic ID emitted when asymmetric bottom-end corner radii disagree beyond tolerance. */
        const val CORNER_RADIUS_BOTTOM_END_MISMATCH: String = "CORNER_RADIUS_BOTTOM_END_MISMATCH"

        /** Diagnostic ID emitted when asymmetric bottom-start corner radii disagree beyond tolerance. */
        const val CORNER_RADIUS_BOTTOM_START_MISMATCH: String = "CORNER_RADIUS_BOTTOM_START_MISMATCH"

        /** Diagnostic warning ID emitted when Compose text specifies a hardcoded `.dp` font size. */
        const val HARDCODED_TEXT_DP_WARNING: String = "HARDCODED_TEXT_DP_WARNING"

        private const val FONT_SIZE_SP_TOLERANCE: Float = 0.1f
        private const val FALLBACK_PILL_RADIUS_DP: Float = 24f
    }
}
