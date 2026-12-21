package alanna.compose.parser

import alanna.core.ir.ColorValue
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtObjectDeclaration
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
 * @property possibleFontWeights Exhaustive weights when a runtime branch determines the value.
 * @property possibleFontSizesSp Exhaustive sizes when a runtime branch determines the style.
 * @property fontResources Android font resource names for the declared family.
 * @property availableFontWeights Declared weights in the resolved `FontFamily(Font(...))`, or `null` when unknown.
 * @property lineHeightSp The nominal line height in scalable units.
 */
data class ComposeTextStyle(
    val fontSizeSp: Float? = null,
    val fontWeight: Int? = null,
    val color: ColorValue? = null,
    val hardcodedFontSizeDp: Float? = null,
    val possibleFontWeights: Set<Int> = emptySet(),
    val possibleFontSizesSp: Set<Float> = emptySet(),
    val fontResources: Set<String>? = null,
    val availableFontWeights: Set<Int>? = null,
    val lineHeightSp: Float? = null
) {
    /**
     * Applies explicit typography values from a `Text` call or `TextStyle.copy` to this style.
     * An explicit value that cannot be read replaces the corresponding inherited value.
     */
    internal fun withArguments(
        call: KtCallExpression,
        themeTokens: ThemeTokensMap,
        directTextArguments: Boolean = false,
        localDeclarations: Map<String, KtExpression> = emptyMap(),
        themeFiles: Collection<KtFile> = emptyList()
    ): ComposeTextStyle {
        val size = PsiExpressionUtils.findArgumentExpression(call, "fontSize")
        val weight = PsiExpressionUtils.findArgumentExpression(call, "fontWeight")
        val color = PsiExpressionUtils.findArgumentExpression(call, "color")
        val inheritWeight = weight == null || directTextArguments && weight.text == "null"
        val weights = if (inheritWeight) possibleFontWeights else resolveFontWeights(weight, localDeclarations)

        val inheritSize = size == null || directTextArguments && size.text in unspecifiedSizes
        val parsedSize = if (size == null || inheritSize) {
            ParsedFontSize(sp = fontSizeSp, hardcodedDp = hardcodedFontSizeDp)
        } else {
            parseFontSize(size)
        }

        // Keep the style's value when an argument is missing. If we cannot read an argument, only its own value becomes unknown.
        // Text also keeps its style when a direct argument is set to a default like fontWeight = null.
        val resolvedFamily = resolveFontFamily(call, directTextArguments, themeFiles, localDeclarations)
        return copy(
            fontSizeSp = parsedSize.sp,
            possibleFontSizesSp = if (inheritSize) possibleFontSizesSp else emptySet(),
            hardcodedFontSizeDp = parsedSize.hardcodedDp,
            fontWeight = if (inheritWeight) fontWeight else weights.singleOrNull(),
            possibleFontWeights = if (weights.size > 1) weights else emptySet(),
            color = if (color == null || directTextArguments && color.text in unspecifiedColors) {
                this.color
            } else {
                extractSemanticColor(color, themeTokens, localDeclarations)
            },
            fontResources = resolvedFamily.resources,
            availableFontWeights = resolvedFamily.weights,
            lineHeightSp = resolveLineHeight(call, directTextArguments)
        )
    }

    /**
     * Resolves the effective rendered weight Compose selects from [availableFontWeights] for
     * [requestedWeight] using Compose's `FontMatcher` (CSS Fonts Level 4) order for weights below
     * the synthetic bold threshold (`600`):
     * - `400..500`: first upward in `requested..500`, then downward `< requested`, then upward `> 500`.
     * - `< 400`: first downward `<= requested`, then upward `> requested`.
     *
     * Weights `>= 600` are returned unchanged so explicit SemiBold/Bold declarations matching Figma
     * are not falsely shifted when synthetic bold or a neighbouring bold face is used.
     */
    internal fun effectiveFontWeight(requestedWeight: Int): Int {
        val available = availableFontWeights
        if (available.isNullOrEmpty() || requestedWeight in available) return requestedWeight
        if (requestedWeight >= FAKE_BOLD_MIN_WEIGHT) return requestedWeight
        return if (requestedWeight in NORMAL_FONT_WEIGHT..MEDIUM_FONT_WEIGHT) {
            available.filter { it in requestedWeight..MEDIUM_FONT_WEIGHT }.minOrNull()
                ?: available.filter { it < requestedWeight }.maxOrNull()
                ?: available.filter { it > MEDIUM_FONT_WEIGHT }.minOrNull()
                ?: requestedWeight
        } else {
            available.filter { it <= requestedWeight }.maxOrNull()
                ?: available.filter { it > requestedWeight }.minOrNull()
                ?: requestedWeight
        }
    }

    /** Applies a declared family or inherits the existing family when Text leaves it unspecified. */
    private fun resolveFontFamily(
        call: KtCallExpression,
        directTextArguments: Boolean,
        files: Collection<KtFile>,
        locals: Map<String, KtExpression>
    ): ParsedFontFamily {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "fontFamily")
            ?: return ParsedFontFamily(fontResources, availableFontWeights)
        if (directTextArguments && argument.text == "null") {
            return ParsedFontFamily(fontResources, availableFontWeights)
        }
        return parseFontFamily(argument, files, locals)
    }

    /** Reads an explicit scalable line height, preserving the style when Text has no override. */
    private fun resolveLineHeight(call: KtCallExpression, directTextArguments: Boolean): Float? {
        val argument = PsiExpressionUtils.findArgumentExpression(call, "lineHeight") ?: return lineHeightSp
        if (directTextArguments && argument.text in unspecifiedSizes) return lineHeightSp
        val qualified = KtPsiUtil.deparenthesize(argument) as? KtDotQualifiedExpression ?: return null
        if (qualified.selectorExpression?.text != "sp") return null
        return extractNonNegativeFloat(qualified.receiverExpression)?.takeIf { it > 0f }
    }
}

/**
 * A font size read as sp, or the dp value of a hardcoded dp font size such as `16.dp.toSp()`.
 */
private data class ParsedFontSize(
    val sp: Float? = null,
    val hardcodedDp: Float? = null
)

/**
 * Resource names and declared font weights extracted from a `FontFamily(Font(...))` call.
 */
private data class ParsedFontFamily(
    val resources: Set<String>? = null,
    val weights: Set<Int>? = null
)

private const val NORMAL_FONT_WEIGHT = 400
private const val MEDIUM_FONT_WEIGHT = 500
private const val FAKE_BOLD_MIN_WEIGHT = 600

private val unspecifiedSizes = setOf("TextUnit.Unspecified", "androidx.compose.ui.unit.TextUnit.Unspecified")
private val unspecifiedColors = setOf("Color.Unspecified", "androidx.compose.ui.graphics.Color.Unspecified")

/**
 * Reads typography roles from the active theme definition when that definition can be identified.
 *
 * @param files Theme files to search for the `typography` argument of `MaterialTheme(...)`.
 * @param themeTokens Theme tokens used to read colours and dimensions in the text styles.
 * @param material3 Material 3 default values of the project's version, used for roles copied from
 * the default type scale, e.g. `bodyLarge = Typography().bodyLarge.copy(fontSize = 18.sp)`.
 * @return The text styles by role name, or an empty map when the definition cannot be identified.
 */
internal fun parseThemeTypography(
    files: Collection<KtFile>,
    themeTokens: ThemeTokensMap,
    material3: Material3Defaults
): Map<String, ComposeTextStyle> {
    // Look for typography = ... inside MaterialTheme calls via single-pass visit without intermediate call lists.
    val themeArguments = buildList {
        val visitor = object : KtTreeVisitorVoid() {
            /**
             * Collects the `typography` argument of every `MaterialTheme(...)` call.
             */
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
            val expression = argument.getArgumentExpression() ?: continue
            val style = parseTypographyRole(expression, files, themeTokens, material3) ?: continue
            put(role, style)
        }
    }
}

/** Reads explicit roles and copies of default Material 3 typography roles from [material3]. */
private fun parseTypographyRole(
    expression: KtExpression,
    files: Collection<KtFile>,
    themeTokens: ThemeTokensMap,
    material3: Material3Defaults
): ComposeTextStyle? {
    findCallNamed(expression, "TextStyle")?.let { return ComposeTextStyle().withArguments(it, themeTokens, themeFiles = files) }
    val copy = KtPsiUtil.deparenthesize(expression) as? KtDotQualifiedExpression ?: return null
    val overrides = findCallNamed(copy.selectorExpression, "copy") ?: return null
    val baseRole = copy.receiverExpression as? KtDotQualifiedExpression ?: return null
    val material = resolveTypography(baseRole.receiverExpression, files) ?: return null
    if (material.valueArguments.isNotEmpty() || !isMaterial3Typography(material)) return null
    val defaults = baseRole.selectorExpression?.text?.let(material3.typography.styles::get) ?: return null
    return defaults.withArguments(overrides, themeTokens, themeFiles = files)
}

/** Recognizes the Material 3 constructor through its package or an explicit import. */
private fun isMaterial3Typography(call: KtCallExpression): Boolean {
    val fqName = "androidx.compose.material3.Typography"
    val qualified = call.parent as? KtDotQualifiedExpression
    if (qualified != null && qualified.selectorExpression === call && qualified.receiverExpression.text == "androidx.compose.material3") return true
    return call.containingKtFile.importDirectives.any { it.importedFqName?.asString() == fqName && it.aliasName == null }
}


/** Reads named text styles and preserves complete alternatives for conditional style arguments. */
internal fun resolveTextStyle(expression: KtExpression?, context: TransformContext): ComposeTextStyle? {
    val styles = ComposeValueParser.resolveConditionalValues(expression, context.effectiveDeclarations) {
        resolveNamedTextStyle(it, context)
    }.distinct()
    if (styles.isEmpty()) return null
    if (styles.size == 1) return styles.single()
    // Alternatives only count when every branch sets the value; one missing value makes the set empty.
    val sizes = if (styles.all { it.fontSizeSp != null }) styles.mapNotNull { it.fontSizeSp }.toSortedSet() else emptySet()
    val weights = if (styles.all { it.fontWeight != null }) styles.mapNotNull { it.fontWeight }.toSortedSet() else emptySet()
    return ComposeTextStyle(
        fontSizeSp = sizes.singleOrNull(),
        fontWeight = weights.singleOrNull(),
        color = styles.map { it.color }.distinct().singleOrNull(),
        hardcodedFontSizeDp = styles.map { it.hardcodedFontSizeDp }.distinct().singleOrNull(),
        possibleFontWeights = if (weights.size > 1) weights else emptySet(),
        possibleFontSizesSp = if (sizes.size > 1) sizes else emptySet(),
        fontResources = styles.map { it.fontResources }.distinct().singleOrNull(),
        availableFontWeights = styles.map { it.availableFontWeights }.distinct().singleOrNull(),
        lineHeightSp = styles.map { it.lineHeightSp }.distinct().singleOrNull()
    )
}

/** Reads a TextStyle constructor through a local or imported immutable declaration. */
private fun resolveNamedTextStyle(expression: KtExpression, context: TransformContext): ComposeTextStyle? {
    val reference = PsiExpressionUtils.resolveSameFileDeclaration(expression) ?: findThemeProperty(expression, context.themeFiles)
    val value = when (reference) {
        is KtProperty if !reference.isVar && reference.getter == null && !reference.hasModifier(KtTokens.OPEN_KEYWORD) ->
            reference.initializer
        null -> expression
        else -> null
    }
    val style = findCallNamed(value, "TextStyle") ?: return null
    return ComposeTextStyle().withArguments(
        style, context.themeTokens, localDeclarations = context.effectiveDeclarations, themeFiles = context.themeFiles
    )
}

/** Resolves a FontFamily declaration and collects the resource IDs and weights supplied to its Font entries. */
private fun parseFontFamily(
    expression: KtExpression,
    files: Collection<KtFile>,
    locals: Map<String, KtExpression>
): ParsedFontFamily {
    val reference = KtPsiUtil.deparenthesize(expression) ?: return ParsedFontFamily()
    val property = PsiExpressionUtils.resolveSameFileDeclaration(reference) ?: findThemeProperty(reference, files)
    val initializer = when (property) {
        is KtProperty if !property.isVar && property.getter == null && !property.hasModifier(KtTokens.OPEN_KEYWORD) ->
            property.initializer
        null -> locals[(reference as? KtNameReferenceExpression)?.getReferencedName()] ?: reference
        else -> null
    }
    val family = findCallNamed(initializer, "FontFamily") ?: return ParsedFontFamily()
    if (family.valueArguments.isEmpty()) return ParsedFontFamily()
    val resources = mutableSetOf<String>()
    val weights = mutableSetOf<Int>()
    var allWeightsKnown = true
    for (argument in family.valueArguments) {
        val font = findCallNamed(argument.getArgumentExpression(), "Font") ?: return ParsedFontFamily()
        val resource = PsiExpressionUtils.findArgumentExpression(font, "resId", positionalIndex = 0)
            as? KtDotQualifiedExpression ?: return ParsedFontFamily()
        if (resource.receiverExpression.text != "R.font") return ParsedFontFamily()
        val name = (resource.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            ?: return ParsedFontFamily()
        if (!androidFontResourceName.matches(name)) return ParsedFontFamily()
        resources.add(name)

        val weightExpr = PsiExpressionUtils.findArgumentExpression(font, "weight", positionalIndex = 1)
        val entryWeight = if (weightExpr == null) NORMAL_FONT_WEIGHT else extractFontWeight(weightExpr)
        if (entryWeight != null) {
            weights.add(entryWeight)
        } else {
            allWeightsKnown = false
        }
    }
    return ParsedFontFamily(
        resources = resources,
        weights = if (allWeightsKnown && weights.isNotEmpty()) weights else null
    )
}

private val androidFontResourceName = Regex("[a-z][a-z0-9_]*")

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
    val candidates = (files + reference.containingKtFile).distinct()
        .flatMap { collectNamedProperties(it.declarations) }
    if (reference is KtDotQualifiedExpression) {
        val names = qualifiedReferenceNames(reference)
        return names.firstNotNullOfOrNull { name ->
            candidates.singleOrNull { it.fqName?.asString() == name }
        }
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
    val named = candidates.filter { it.name == name && it.parent is KtFile }
    val samePackage = named.filter { it.containingKtFile.packageFqName == file.packageFqName }
    if (samePackage.isNotEmpty()) return samePackage.singleOrNull()

    val importedPackages = imports.filter { it.isAllUnder }.map { it.fqName }.toSet()
    return named.singleOrNull { it.containingKtFile.packageFqName in importedPackages }
}

/**
 * Lists the top-level properties and the properties inside objects, e.g. `AppType.Title` in
 * `object AppType { val Title = TextStyle(...) }`. Function bodies are not visited.
 *
 * @param declarations Declarations of a file or an object.
 * @return The properties found.
 */
private fun collectNamedProperties(declarations: List<KtDeclaration>): List<KtProperty> =
    declarations.flatMap { declaration ->
        when (declaration) {
            is KtProperty -> listOf(declaration)
            is KtObjectDeclaration -> collectNamedProperties(declaration.declarations)
            else -> emptyList()
        }
    }

/**
 * Lists the full names a written reference such as `Palette.Blue` can stand for: the name as written,
 * the name through an explicit import of `Palette` (also with an alias), the name in the file's own
 * package, and the name in each package imported with `.*`.
 *
 * @param reference Written reference, e.g. `Palette.Blue`.
 * @return Candidate full names in that order, without duplicates.
 */
internal fun qualifiedReferenceNames(reference: KtDotQualifiedExpression): List<String> {
    val name = reference.text
    val owner = name.substringBefore('.')
    val suffix = name.substringAfter('.')
    val file = reference.containingKtFile
    val imports = file.importDirectives.mapNotNull { it.importPath }
    return buildList {
        add(name)
        for (path in imports) {
            if (path.isAllUnder) continue
            val visibleName = path.alias?.asString() ?: path.fqName.shortName().asString()
            if (visibleName == owner) add("${path.fqName.asString()}.$suffix")
        }
        if (!file.packageFqName.isRoot) add("${file.packageFqName.asString()}.$name")
        imports.filter { it.isAllUnder }.forEach { add("${it.fqName.asString()}.$name") }
    }.distinct()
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

private const val MAX_WEIGHT_EXPRESSION_DEPTH = 8

/** Reads every reachable weight of an `if` expression, or returns no candidates when a branch is unclear. */
private fun resolveFontWeights(
    expression: KtExpression?,
    locals: Map<String, KtExpression>,
    depth: Int = 0
): Set<Int> {
    if (expression == null || depth >= MAX_WEIGHT_EXPRESSION_DEPTH) return emptySet()
    val unwrapped = KtPsiUtil.deparenthesize(expression) ?: return emptySet()
    if (unwrapped is KtIfExpression) {
        val nextDepth = depth + 1
        return when (ComposeValueParser.resolveBoolean(unwrapped.condition, locals, nextDepth)) {
            true -> resolveFontWeights(unwrapped.then, locals, nextDepth)
            false -> resolveFontWeights(unwrapped.`else`, locals, nextDepth)
            null -> {
                val thenWeights = resolveFontWeights(unwrapped.then, locals, nextDepth)
                val elseWeights = resolveFontWeights(unwrapped.`else`, locals, nextDepth)
                if (thenWeights.isEmpty() || elseWeights.isEmpty()) emptySet() else (thenWeights + elseWeights).toSortedSet()
            }
        }
    }
    if (unwrapped is KtNameReferenceExpression) {
        val initializer = locals[unwrapped.getReferencedName()] ?: PsiExpressionUtils.resolveLocalValInitializer(unwrapped)
        return resolveFontWeights(initializer, locals, depth + 1)
    }
    return extractFontWeight(unwrapped)?.let(::setOf).orEmpty()
}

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
 * Reads a foreground color literal, `.copy(alpha = ...)`, 1-hop local alias, or reference
 * (e.g. `Color.Red`, `MaterialTheme.colorScheme.error`, `colors.onPrimaryContainer`, or
 * `Palette.accent`) via [ComposeColorParser.resolveColorExpression].
 */
internal fun extractSemanticColor(
    expression: KtExpression,
    themeTokens: ThemeTokensMap,
    localDeclarations: Map<String, KtExpression> = emptyMap()
): ColorValue? = ComposeColorParser.resolveColorExpression(expression, themeTokens, localDeclarations)

private fun isSimpleReference(expression: KtExpression): Boolean = when (expression) {
    is KtNameReferenceExpression -> true
    is KtDotQualifiedExpression -> expression.selectorExpression is KtNameReferenceExpression &&
        isSimpleReference(expression.receiverExpression)
    else -> false
}
