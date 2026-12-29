package alanna.compose.parser.theme

import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.values.ColorCopy
import alanna.compose.parser.values.ComposeColorParser
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.qualifiedReferenceNames
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.withAlpha
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid

/**
 * Syntactically extracts semantic design tokens from Jetpack Compose theme, color, shape,
 * and dimension definition files (e.g. `Theme.kt`, `Color.kt`, `Shape.kt`, `Dimens.kt`) via Kotlin PSI AST (FR-15, Rule 3).
 *
 * Implements a constant-folding pipeline:
 * 1. Palette Extraction: Resolves top-level color constants (`val Purple40 = Color(0xFF6650a4)`).
 * 2. ColorScheme Parsing: Resolves semantic color token mappings from `lightColorScheme(...)` and `darkColorScheme(...)`.
 * 3. Shape Parsing: Resolves semantic shape tokens from `Shapes(...)` constructor calls and shape properties.
 * 4. Dimension Parsing: Resolves semantic dp dimension tokens from top-level dp properties.
 */
class ComposeThemeParser {

    /**
     * Parses the provided Kotlin AST files and returns a normalized [ThemeTokensMap].
     *
     * @param files Theme, color, shape, and dimension definition files.
     * @param material3 Material 3 default values of the project's version, used when a theme shape
     * refers to a default shape, e.g. `val CardShape = MaterialTheme.shapes.large`.
     * @return [ThemeTokensMap] containing light and dark token hex values, resolved shapes, and dimensions.
     */
    fun parse(files: Collection<KtFile>, material3: Material3Defaults): ThemeTokensMap {
        if (files.isEmpty()) return ThemeTokensMap()

        val properties = ArrayList<KtProperty>()
        val themeCalls = ArrayList<KtCallExpression>()
        val dimensionParams = ArrayList<KtParameter>()
        val dimensionCalls = ArrayList<KtCallExpression>()
        // Single-pass AST walk avoids building large intermediate lists of unrelated UI calls.
        val visitor = object : KtTreeVisitorVoid() {
            /**
             * Collects every property declaration, e.g. `val Primary = Color(0xFF6200EE)`.
             */
            override fun visitProperty(property: KtProperty) {
                properties.add(property)
                super.visitProperty(property)
            }

            /**
             * Collects dp constructor parameters of token classes, e.g. `class Spacing(val small: Dp = 4.dp)`.
             */
            override fun visitClass(klass: KtClass) {
                if (klass.hasPrimaryConstructor()) {
                    for (param in klass.primaryConstructorParameters) {
                        if (isDpTokenParameter(param)) {
                            dimensionParams.add(param)
                        }
                    }
                }
                super.visitClass(klass)
            }

            /**
             * Collects colour scheme, `Shapes` and dimension holder calls, e.g. `lightColorScheme(primary = ...)`.
             */
            override fun visitCallExpression(expression: KtCallExpression) {
                val calleeName = PsiExpressionUtils.extractIdentifierName(expression)
                if (calleeName != null) {
                    if (isLightSchemeCall(calleeName) || isDarkSchemeCall(calleeName) || calleeName == "Shapes") {
                        themeCalls.add(expression)
                    } else if (isDimensionHolderCall(calleeName) && expression.valueArguments.isNotEmpty()) {
                        dimensionCalls.add(expression)
                    }
                }
                super.visitCallExpression(expression)
            }
        }
        for (file in files) {
            if (!shouldInspectThemeFile(file.viewProvider.contents)) continue
            file.accept(visitor)
        }

        val palette = extractPalette(properties)
        val colorSchemes = parseColorSchemes(themeCalls, palette)
        val shapes = extractShapes(properties, themeCalls, material3)
        val dimensions = extractDimensions(properties, dimensionParams, dimensionCalls)

        return colorSchemes.copy(
            palette = palette,
            shapes = shapes.mapNotNull { (name, radius) -> radius?.let { name to it } }.toMap(),
            dimensions = dimensions,
            unreadableShapes = shapes.filterValues { it == null }.keys
        )
    }

    /**
     * Convenience overload for parsing a single theme file with the Material 3 values of [material3].
     */
    fun parse(file: KtFile, material3: Material3Defaults): ThemeTokensMap = parse(listOf(file), material3)

    /**
     * Extracts top-level and companion color definitions into an in-memory palette map,
     * including `.copy(alpha = ...)` color variants and two alias-resolution passes.
     */
    private fun extractPalette(properties: List<KtProperty>): Map<String, String> {
        val palette = mutableMapOf<String, String>() // In-memory lookup map from color identifier to resolved hex

        // Pass 1: Extract direct Color(...), Color.X, and literal.copy(alpha = ...) literals
        for (prop in properties) {
            val name = paletteKey(prop) ?: continue // Skip unnamed or malformed property declarations
            val initializer = prop.initializer ?: continue // Skip abstract or uninitialized properties
            val color = ComposeColorParser.extractColorLiteralWithAlpha(initializer)
            if (color != null) {
                palette[name] = color.hex // Register resolved hex value in palette
            }
        }

        // Pass 2: Resolve property-to-property references and Alias.copy(alpha = ...) declarations
        repeat(2) {
            for (prop in properties) {
                val name = paletteKey(prop) ?: continue // Skip unnamed or malformed property declarations
                if (name in palette) continue // Skip properties already resolved
                val initializer = prop.initializer ?: continue // Skip uninitialized properties
                val resolvedHex = resolvePaletteExpression(initializer, palette)
                if (resolvedHex != null) {
                    palette[name] = resolvedHex
                }
            }
        }

        // Keep legacy bare token aliases when exactly one object defines that name.
        val bareNames = properties.mapNotNull(::paletteKey).filter { '.' in it }.distinct()
            .groupBy { it.substringAfterLast('.') }
        for ((name, keys) in bareNames) {
            val value = keys.singleOrNull()?.let(palette::get) ?: continue
            palette.putIfAbsent(name, value)
        }
        return palette
    }

    /**
     * Returns the palette key of a colour property: its full name when it is declared in an object,
     * e.g. `app.theme.Palette.Blue`, so two objects can use the same short name, or its plain name
     * otherwise.
     *
     * @param property Colour property.
     * @return The key, or `null` when the property has no name.
     */
    private fun paletteKey(property: KtProperty): String? {
        val objectOwner = property.parent?.parent as? KtObjectDeclaration
        if (objectOwner?.isCompanion() == false) return property.fqName?.asString()
        return property.name
    }

    /**
     * Resolves a color scheme or palette expression supporting direct literals, `.copy(alpha = ...)`,
     * and palette constant aliases (e.g. `Palette.Purple40`, `BrandPrimary.copy(alpha = 0.5f)`).
     */
    private fun resolvePaletteExpression(
        expr: KtExpression,
        palette: Map<String, String>
    ): String? {
        ComposeColorParser.extractColorLiteralWithAlpha(expr)?.let { return it.hex }

        val unwrapped = KtPsiUtil.deparenthesize(expr) ?: expr
        ColorCopy.parse(unwrapped)?.let { copy ->
            val baseHex = resolvePaletteExpression(copy.base, palette) ?: return null
            return copy.applyAlpha(baseHex, ::withAlpha)
        }

        if (unwrapped is KtDotQualifiedExpression) {
            qualifiedReferenceNames(unwrapped).firstNotNullOfOrNull(palette::get)?.let { return it }
        }
        val refName = PsiExpressionUtils.extractIdentifierName(unwrapped)
            ?: unwrapped.text.substringAfterLast('.')
        return palette[refName]
    }

    /**
     * Finds calls to `lightColorScheme` and `darkColorScheme` across pre-indexed calls and resolves their tokens.
     */
    private fun parseColorSchemes(
        calls: List<KtCallExpression>,
        palette: Map<String, String>
    ): ThemeTokensMap {
        val lightTokens = mutableMapOf<String, String>()
        val darkTokens = mutableMapOf<String, String>()

        for (call in calls) {
            val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: continue
            when {
                isLightSchemeCall(calleeName) -> parseSchemeCall(call, palette, lightTokens)
                isDarkSchemeCall(calleeName) -> parseSchemeCall(call, palette, darkTokens)
            }
        }

        return ThemeTokensMap(
            light = lightTokens,
            dark = darkTokens
        )
    }

    private fun isLightSchemeCall(calleeName: String): Boolean {
        return calleeName == "lightColorScheme" ||
            calleeName == "lightColors" ||
            calleeName.equals("lightTheme", ignoreCase = true)
    }

    private fun isDarkSchemeCall(calleeName: String): Boolean {
        return calleeName == "darkColorScheme" ||
            calleeName == "darkColors" ||
            calleeName.equals("darkTheme", ignoreCase = true)
    }

    /**
     * Reads the colour arguments of a colour scheme call, e.g. `lightColorScheme(primary = Purple40)`,
     * into [targetMap]. Unnamed arguments take the name of their position in the standard parameter list.
     */
    private fun parseSchemeCall(
        call: KtCallExpression,
        palette: Map<String, String>,
        targetMap: MutableMap<String, String>
    ) {
        val args = call.valueArguments
        for ((index, arg) in args.withIndex()) {
            val paramName = PsiExpressionUtils.extractArgumentName(arg)
                ?: STANDARD_COLOR_SCHEME_PARAMS.getOrNull(index)
                ?: continue

            val argExpr = arg.getArgumentExpression() ?: continue

            val resolvedHex = resolvePaletteExpression(argExpr, palette)
            if (resolvedHex != null) {
                targetMap[paramName] = resolvedHex
            }
        }
    }

    /**
     * Extracts shape token mappings from calls to `Shapes(...)` and shape property declarations.
     *
     * @return The corner radius of each shape the theme sets, or `null` for a value that could not be read,
     *   e.g. `CutCornerShape(4.dp)`.
     */
    private fun extractShapes(
        properties: List<KtProperty>,
        calls: List<KtCallExpression>,
        material3: Material3Defaults
    ): Map<String, CornerRadius?> {
        // Pass 1: Extract top-level properties initializing shapes
        val shapeDefinitions = extractShapeProperties(properties, material3)

        val resolvedShapes = mutableMapOf<String, CornerRadius?>()

        // Pass 2: Find calls to Shapes(...) constructor
        for (call in calls.filter { PsiExpressionUtils.extractIdentifierName(it) == "Shapes" }) {
            val args = call.valueArguments
            val positionalParams = if (args.size <= 3 && args.none { it.getArgumentName() != null }) {
                STANDARD_M2_SHAPES_PARAMS
            } else {
                STANDARD_SHAPES_PARAMS
            }

            for ((index, arg) in args.withIndex()) {
                val paramName = PsiExpressionUtils.extractArgumentName(arg)
                    ?: positionalParams.getOrNull(index)
                    ?: continue

                val argExpr = arg.getArgumentExpression() ?: continue

                resolvedShapes[paramName] = resolveThemeShape(argExpr, shapeDefinitions, material3) ?: resolvedShapes[paramName]
            }
        }

        return resolvedShapes
    }

    /**
     * Reads the top-level properties that hold a shape, e.g. `val LargeCorner = RoundedCornerShape(20.dp)`.
     *
     * @return The corner radius of each property by name. Other properties are left out.
     */
    private fun extractShapeProperties(
        properties: List<KtProperty>,
        material3: Material3Defaults
    ): Map<String, CornerRadius> {
        val shapeDefinitions = mutableMapOf<String, CornerRadius>()
        for (prop in properties) {
            val name = prop.name ?: continue
            val initializer = prop.initializer ?: continue
            val radius = ComposeValueParser.extractCornerRadius(initializer, material3 = material3)
            if (radius != null) {
                shapeDefinitions[name] = radius
            }
        }
        return shapeDefinitions
    }

    /**
     * Reads one argument of `Shapes(...)`, written as a shape or as the name of a top-level shape property.
     *
     * @param shapeDefinitions Corner radii of the top-level shape properties by name, e.g. `CardShape`.
     * @return The corner radius, or `null` when it could not be read.
     */
    private fun resolveThemeShape(
        argExpr: KtExpression,
        shapeDefinitions: Map<String, CornerRadius>,
        material3: Material3Defaults
    ): CornerRadius? {
        // Check if argument is a direct shape expression: RoundedCornerShape(...) or CircleShape
        ComposeValueParser.extractCornerRadius(argExpr, material3 = material3)?.let { return it }

        // Check if argument references a top-level shape property
        val refName = PsiExpressionUtils.extractIdentifierName(argExpr) ?: argExpr.text.substringAfterLast('.')
        return shapeDefinitions[refName]
    }

    /** Returns the dp value of a dimension written as a number, e.g. `16.dp`, or `null` for any other value. */
    private fun literalDp(expression: KtExpression): Float? =
        (ComposeValueParser.extractDimension(expression) as? DimensionValue.Literal)?.dp

    /**
     * Extracts dp dimension tokens from:
     * 1. Primary constructor defaults on spacing/dimension classes (e.g. `data class AppSpacing(val small: Dp = 8.dp)`).
     * 2. Explicit named dp arguments in `*Spacing(...)` / `*Dimens(...)` constructor calls.
     * 3. Top-level and object dp property constants and property aliases.
     */
    private fun extractDimensions(
        properties: List<KtProperty>,
        dimensionParams: List<KtParameter>,
        dimensionCalls: List<KtCallExpression>
    ): Map<String, Float> {
        val dimensions = mutableMapOf<String, Float>()

        // Pass 1a: Primary constructor parameter dp defaults (e.g. data class AppSpacing(val medium: Dp = 16.dp))
        for (param in dimensionParams) {
            val name = param.name ?: continue
            val defaultValue = param.defaultValue ?: continue
            literalDp(defaultValue)?.let { dimensions[name] = it }
        }

        // Pass 1b: Explicit named dp arguments on *Spacing(...) / *Dimens(...) calls override class defaults
        for (call in dimensionCalls) {
            for (arg in call.valueArguments) {
                val argName = PsiExpressionUtils.extractArgumentName(arg) ?: continue
                val argExpr = arg.getArgumentExpression() ?: continue
                if (!argExpr.text.contains(".dp")) continue
                literalDp(argExpr)?.let { dimensions[argName] = it }
            }
        }

        // Pass 1c: Top-level / object dp literal properties (e.g. val SpacingMedium = 16.dp)
        for (prop in properties) {
            val name = prop.name ?: continue
            val initializer = prop.initializer ?: continue
            literalDp(initializer)?.let { dimensions[name] = it }
        }

        // Pass 2: Resolve property-to-property references (e.g. val SpacingDefault = SpacingMedium)
        for (prop in properties) {
            val name = prop.name ?: continue
            if (name in dimensions) continue
            val initializer = prop.initializer ?: continue
            val refName = PsiExpressionUtils.extractIdentifierName(initializer) ?: initializer.text.substringAfterLast('.')
            val resolvedDp = dimensions[refName]
            if (resolvedDp != null) {
                dimensions[name] = resolvedDp
            }
        }

        return dimensions
    }

    private fun isDpTokenParameter(param: KtParameter): Boolean {
        if (!param.hasValOrVar() || param.defaultValue == null) return false
        val typeText = param.typeReference?.text?.trim()?.removeSuffix("?") ?: return false
        return typeText == "Dp" || typeText == "androidx.compose.ui.unit.Dp"
    }

    private fun isDimensionHolderCall(calleeName: String): Boolean =
        DIMENSION_CALL_SUFFIXES.any { calleeName.endsWith(it, ignoreCase = true) }

    companion object {
        private val DIMENSION_CALL_SUFFIXES = listOf("Spacing", "Dimens", "Dimensions", "Tokens")

        /**
         * Fast content predicate filtering out UI-only files containing neither declarations nor
         * Material color/shape/dp scheme definitions before full PSI traversal.
         */
        internal fun shouldInspectThemeFile(contents: CharSequence): Boolean =
            contents.contains("val ") ||
                contents.contains("var ") ||
                contents.contains("ColorScheme") ||
                contents.contains("Colors") ||
                contents.contains("Shapes") ||
                contents.contains(".dp") ||
                contents.contains("lighttheme", ignoreCase = true) ||
                contents.contains("darktheme", ignoreCase = true)

        /**
         * Standard Material 3 Shapes constructor parameter order used for positional fallback.
         */
        private val STANDARD_SHAPES_PARAMS = listOf(
            "extraSmall",
            "small",
            "medium",
            "large",
            "extraLarge"
        )

        /**
         * Standard Material 2 Shapes constructor parameter order used for positional fallback.
         */
        private val STANDARD_M2_SHAPES_PARAMS = listOf(
            "small",
            "medium",
            "large"
        )

        /**
         * Standard Material 3 ColorScheme constructor parameter order used for positional fallback.
         */
        private val STANDARD_COLOR_SCHEME_PARAMS = listOf(
            "primary",
            "onPrimary",
            "primaryContainer",
            "onPrimaryContainer",
            "inversePrimary",
            "secondary",
            "onSecondary",
            "secondaryContainer",
            "onSecondaryContainer",
            "tertiary",
            "onTertiary",
            "tertiaryContainer",
            "onTertiaryContainer",
            "background",
            "onBackground",
            "surface",
            "onSurface",
            "surfaceVariant",
            "onSurfaceVariant",
            "surfaceTint",
            "inverseSurface",
            "inverseOnSurface",
            "error",
            "onError",
            "errorContainer",
            "onErrorContainer",
            "outline",
            "outlineVariant",
            "scrim",
            "surfaceBright",
            "surfaceDim",
            "surfaceContainer",
            "surfaceContainerHigh",
            "surfaceContainerHighest",
            "surfaceContainerLow",
            "surfaceContainerLowest"
        )
    }
}
