package alanna.compose.parser

import alanna.core.ir.ColorValue
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid

/**
 * Statically known properties of a Compose text style.
 *
 * @property fontSizeSp Resolved scalable font size in sp, if known.
 * @property fontWeight Resolved font weight (1..1000), if known.
 * @property color Resolved foreground text color, if known.
 * @property hardcodedFontSizeDp Non-null when an explicit font size used hardcoded `dp`
 *           (e.g. `16.dp`, `16.dp.toSp()`, `16.dp.value.sp`) instead of scalable `sp` (FR-13).
 */
data class ComposeTextStyle(
    val fontSizeSp: Float? = null,
    val fontWeight: Int? = null,
    val color: ColorValue? = null,
    val hardcodedFontSizeDp: Float? = null
) {
    /**
     * Applies explicit typography values from a `Text` call or `TextStyle.copy` to this style.
     * An explicit value that cannot be read replaces the corresponding inherited value.
     */
    internal fun withArguments(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap,
        directTextArguments: Boolean = false
    ): ComposeTextStyle {
        val size = PsiExpressionUtils.findArgumentExpression(call, "fontSize")
        val weight = PsiExpressionUtils.findArgumentExpression(call, "fontWeight")
        val color = PsiExpressionUtils.findArgumentExpression(call, "color")

        val parsedSize = if (size == null || directTextArguments && size.text in unspecifiedSizes) {
            ParsedFontSize(sp = fontSizeSp, hardcodedDp = hardcodedFontSizeDp)
        } else {
            parseFontSize(size)
        }

        // Keep the style's value when an argument is missing. If we cannot read an argument, only its own value becomes unknown.
        // Text also keeps its style when a direct argument is set to a default like fontWeight = null.
        return copy(
            fontSizeSp = parsedSize.sp,
            hardcodedFontSizeDp = parsedSize.hardcodedDp,
            fontWeight = if (weight == null || directTextArguments && weight.text == "null") {
                fontWeight
            } else {
                extractFontWeight(weight)
            },
            color = if (color == null || directTextArguments && color.text in unspecifiedColors) {
                this.color
            } else {
                extractSemanticColor(color, themeTokens)
            }
        )
    }
}

private data class ParsedFontSize(
    val sp: Float? = null,
    val hardcodedDp: Float? = null
)

private val unspecifiedSizes = setOf("TextUnit.Unspecified", "androidx.compose.ui.unit.TextUnit.Unspecified")
private val unspecifiedColors = setOf("Color.Unspecified", "androidx.compose.ui.graphics.Color.Unspecified")
private val materialColorReceivers = setOf("MaterialTheme.colorScheme", "androidx.compose.material3.MaterialTheme.colorScheme")

/**
 * Reads typography roles from the active theme definition when that definition can be identified.
 */
internal fun parseThemeTypography(
    files: Collection<KtFile>,
    themeTokens: ThemeTokensMap
): Map<String, ComposeTextStyle> {
    // Look for typography = ... inside MaterialTheme calls via single-pass visit without intermediate call lists.
    val themeArguments = buildList {
        val visitor = object : KtTreeVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (PsiExpressionUtils.extractIdentifierName(expression) == "MaterialTheme") {
                    PsiExpressionUtils.findArgumentExpression(expression, "typography")?.let(::add)
                }
                super.visitCallExpression(expression)
            }
        }
        for (file in files) {
            val contents = file.viewProvider.contents
            if (!contents.contains("MaterialTheme") || !contents.contains("typography")) continue
            file.accept(visitor)
        }
    }
    // Several calls may use the same styles. Leave the styles unknown if the calls disagree or we cannot read one.
    val definition = themeArguments.map { resolveTypography(it, files) ?: return emptyMap() }
        .distinct().singleOrNull() ?: return emptyMap()

    return buildMap {
        for (argument in definition.valueArguments) {
            // In displaySmall = TextStyle(...), displaySmall is the style name we save.
            val role = PsiExpressionUtils.extractArgumentName(argument) ?: continue
            val style = findCallNamed(argument.getArgumentExpression(), "TextStyle") ?: continue
            put(role, ComposeTextStyle().withArguments(style, themeTokens))
        }
    }
}

/**
 * Follows a typography expression to its `Typography(...)` definition across the supplied theme files.
 */
private fun resolveTypography(expression: KtExpression, files: Collection<KtFile>): KtCallExpression? {
    val reference = KtPsiUtil.deparenthesize(expression) ?: return null
    // First check for MaterialTheme(typography = Typography(...)).
    findCallNamed(reference, "Typography")?.let { return it }

    // For typography = AppType, look for AppType here before searching other theme files.
    val declaration = PsiExpressionUtils.resolveSameFileDeclaration(reference) ?: findThemeProperty(reference, files)
    val property = declaration as? KtProperty ?: return null
    // Skip properties whose value can change or is worked out when the app runs.
    if (property.isVar || property.getter != null || property.hasModifier(KtTokens.OPEN_KEYWORD)) return null
    return findCallNamed(property.initializer, "Typography")
}

/**
 * Finds the matching property declaration in the theme files by its name and owner.
 */
private fun findThemeProperty(reference: KtExpression, files: Collection<KtFile>): KtProperty? {
    if (!isSimpleReference(reference)) return null
    val candidates = files.flatMap { it.declarations.filterIsInstance<KtProperty>() }
    // Match the full name when it is written as something like app.theme.AppType.
    if (reference is KtDotQualifiedExpression) {
        return candidates.singleOrNull { it.fqName?.asString() == reference.text }
    }

    val file = reference.containingKtFile
    val name = reference.text
    val imports = file.importDirectives.mapNotNull { it.importPath }
    // An import like import app.theme.AppType as MyType lets the code refer to it as MyType.
    val explicitImports = imports.filter { !it.isAllUnder && (it.alias?.asString() ?: it.fqName.shortName().asString()) == name }
    if (explicitImports.isNotEmpty()) {
        val paths = explicitImports.map { it.fqName }.toSet()
        return candidates.singleOrNull { it.fqName in paths }
    }

    // For a name like AppType, check the current package before imports ending in .*.
    val named = candidates.filter { it.name == name }
    val samePackage = named.filter { it.containingKtFile.packageFqName == file.packageFqName }
    if (samePackage.isNotEmpty()) return samePackage.singleOrNull()

    val importedPackages = imports.filter { it.isAllUnder }.map { it.fqName }.toSet()
    return named.singleOrNull { it.containingKtFile.packageFqName in importedPackages }
}

private fun findCallNamed(expression: KtExpression?, name: String): KtCallExpression? {
    val unwrapped = expression?.let(KtPsiUtil::deparenthesize)
    return PsiExpressionUtils.extractCallExpression(unwrapped)?.takeIf { PsiExpressionUtils.extractIdentifierName(it) == name }
}

/**
 * Parses a Compose font-size expression, distinguishing valid scalable `.sp` values from
 * hardcoded `.dp` code-smells (FR-13) such as `16.dp`, `16.dp.toSp()`, `16.dp.value.sp`,
 * and `with(LocalDensity.current) { 16.dp.toSp() }`.
 */
private fun parseFontSize(expression: KtExpression): ParsedFontSize {
    val qualified = unwrapDensityScope(expression) as? KtDotQualifiedExpression ?: return ParsedFontSize()
    val receiver = KtPsiUtil.deparenthesize(qualified.receiverExpression) ?: return ParsedFontSize()
    val selector = qualified.selectorExpression

    return when (selector?.text) {
        // Direct hardcoded dp literal: 16.dp
        "dp" -> ParsedFontSize(hardcodedDp = extractNonNegativeFloat(receiver))

        // Scalable sp (16.sp) or anti-pattern (16.dp.value.sp)
        "sp" -> {
            val dpFromValue = extractDpFromValue(receiver)
            if (dpFromValue != null) {
                ParsedFontSize(hardcodedDp = dpFromValue)
            } else {
                ParsedFontSize(sp = extractNonNegativeFloat(receiver))
            }
        }

        // Density conversion call: 16.dp.toSp()
        else -> if (isZeroArgToSpCall(selector)) {
            ParsedFontSize(hardcodedDp = extractDpLiteral(receiver))
        } else {
            ParsedFontSize()
        }
    }
}

/**
 * Unwraps `with(LocalDensity.current) { ... }` blocks and parentheses around a font-size expression.
 */
private fun unwrapDensityScope(expression: KtExpression): KtExpression? {
    val unwrapped = KtPsiUtil.deparenthesize(expression) ?: return null
    val call = PsiExpressionUtils.extractCallExpression(unwrapped)
    if (call != null && PsiExpressionUtils.extractIdentifierName(call) == "with") {
        val lastStatement = PsiExpressionUtils.findLambda(call)?.bodyExpression?.statements?.lastOrNull()
        return if (lastStatement != null) unwrapDensityScope(lastStatement) else null
    }
    return unwrapped
}

private fun isZeroArgToSpCall(selector: KtExpression?): Boolean {
    val call = PsiExpressionUtils.extractCallExpression(selector) ?: return false
    return PsiExpressionUtils.extractIdentifierName(call) == "toSp" && call.valueArguments.isEmpty()
}

private fun extractDpFromValue(expression: KtExpression): Float? {
    val qualified = expression as? KtDotQualifiedExpression ?: return null
    if (qualified.selectorExpression?.text != "value") return null
    return extractDpLiteral(qualified.receiverExpression)
}

private fun extractDpLiteral(expression: KtExpression): Float? {
    val qualified = KtPsiUtil.deparenthesize(expression) as? KtDotQualifiedExpression ?: return null
    if (qualified.selectorExpression?.text != "dp") return null
    return extractNonNegativeFloat(qualified.receiverExpression)
}

private fun extractNonNegativeFloat(expression: KtExpression): Float? {
    val value = ComposeValueParser.extractFloat(expression) ?: return null
    return if (value.isFinite() && value >= 0f) value else null
}

// The weights in this list go up by 100, from Thin at 100 to Black at 900.
private val namedWeights = listOf("Thin", "ExtraLight", "Light", "Normal", "Medium", "SemiBold", "Bold", "ExtraBold", "Black")

/**
 * Reads a Compose font weight from a recognized constant or supported number.
 */
private fun extractFontWeight(expression: KtExpression): Int? {
    val call = PsiExpressionUtils.extractCallExpression(expression)
    // Handle weights written as a number, such as FontWeight(550).
    if (call != null) {
        if (PsiExpressionUtils.extractIdentifierName(call) != "FontWeight") return null
        val argument = PsiExpressionUtils.findArgumentExpression(call, "weight", positionalIndex = 0)
        val weightVal = ComposeValueParser.extractIntegerLiteral(argument)
        return if (weightVal != null && weightVal in 1..1000) weightVal else null
    }

    val reference = expression as? KtDotQualifiedExpression ?: return null
    if (reference.receiverExpression.text !in setOf("FontWeight", "androidx.compose.ui.text.font.FontWeight")) return null
    val name = reference.selectorExpression?.text ?: return null
    val weight = (namedWeights.indexOf(name) + 1) * 100
    if (weight > 0) return weight
    // FontWeight.W600 is another way to write weight 600.
    if (!name.startsWith("W")) return null
    val numericWeight = name.drop(1).toIntOrNull()
    return if (numericWeight != null && numericWeight in 100..900 && numericWeight % 100 == 0) numericWeight else null
}

/**
 * Reads a foreground color literal or simple reference (e.g. `Color.Red`, `MaterialTheme.colorScheme.error`,
 * or `Palette.accent`) and resolves known MaterialTheme tokens against [themeTokens].
 */
internal fun extractSemanticColor(expression: KtExpression, themeTokens: ThemeTokensMap): ColorValue? {
    val unwrapped = KtPsiUtil.deparenthesize(expression) ?: return null
    if (unwrapped.text in unspecifiedColors) return null
    ComposeValueParser.extractColorLiteralWithAlpha(unwrapped)?.let { return it }
    // Keep a name like Palette.accent. A call like resolveColor() leaves the color unknown.
    if (!isSimpleReference(unwrapped)) return null
    val color = ComposeValueParser.extractColor(unwrapped) ?: return null
    // Palette.primary can differ from MaterialTheme.colorScheme.primary, so only look up the second one in the theme.
    return if ((unwrapped as? KtDotQualifiedExpression)?.receiverExpression?.text in materialColorReceivers) {
        themeTokens.resolveColor(color)
    } else {
        color
    }
}

private fun isSimpleReference(expression: KtExpression): Boolean = when (expression) {
    is KtNameReferenceExpression -> true
    is KtDotQualifiedExpression -> expression.selectorExpression is KtNameReferenceExpression &&
        isSimpleReference(expression.receiverExpression)
    else -> false
}
