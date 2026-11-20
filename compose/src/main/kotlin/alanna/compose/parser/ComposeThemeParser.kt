package alanna.compose.parser

import alanna.core.ir.CornerRadius
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Syntactically extracts semantic design tokens from Jetpack Compose theme, color, and shape
 * definition files (e.g. `Theme.kt`, `Color.kt`, `Shape.kt`, `DesignSystem.kt`) via Kotlin PSI AST (FR-15, Rule 3).
 *
 * Implements a constant-folding pipeline:
 * 1. Palette Extraction: Resolves top-level color constants (`val Purple40 = Color(0xFF6650a4)`).
 * 2. ColorScheme Parsing: Resolves semantic color token mappings from `lightColorScheme(...)` and `darkColorScheme(...)`.
 * 3. Shape Parsing: Resolves semantic shape tokens from `Shapes(...)` constructor calls and shape properties.
 */
class ComposeThemeParser {

    /**
     * Parses the provided Kotlin AST files and returns a normalized [ThemeTokensMap].
     *
     * @param files Theme, color, and shape definition files.
     * @return [ThemeTokensMap] containing light and dark token hex values and resolved shapes.
     */
    fun parse(files: Collection<KtFile>): ThemeTokensMap {
        if (files.isEmpty()) return ThemeTokensMap()

        val palette = extractPalette(files)
        val colorSchemes = parseColorSchemes(files, palette)
        val shapes = extractShapes(files)
        return colorSchemes.copy(shapes = shapes)
    }

    /**
     * Convenience overload for parsing a single theme file.
     */
    fun parse(file: KtFile): ThemeTokensMap = parse(listOf(file))

    /**
     * Extracts top-level and companion color definitions into an in-memory palette map.
     */
    private fun extractPalette(files: Collection<KtFile>): Map<String, String> {
        val palette = mutableMapOf<String, String>() // In-memory lookup map from color identifier to resolved hex
        val properties = files.flatMap { PsiTreeUtil.findChildrenOfType(it, KtProperty::class.java) } // Extract all property declarations across files

        // Pass 1: Extract direct Color(...) and Color.X literals
        for (prop in properties) {
            val name = prop.name ?: continue // Skip unnamed or malformed property declarations
            val initializer = prop.initializer ?: continue // Skip abstract or uninitialized properties
            val color = ComposeValueParser.extractColorLiteral(initializer)
            if (color != null) {
                palette[name] = color.hex // Register resolved hex value in palette
            }
        }

        // Pass 2: Resolve property-to-property references (e.g. val BrandPrimary = Purple40)
        for (prop in properties) {
            val name = prop.name ?: continue // Skip unnamed or malformed property declarations
            if (name in palette) continue // Skip properties already resolved in Pass 1
            val initializer = prop.initializer ?: continue // Skip uninitialized properties
            val refName = PsiExpressionUtils.unpackName(initializer) ?: initializer.text.substringAfterLast('.') // Extract target identifier
            val resolvedHex = palette[refName] // Look up referenced color in palette
            if (resolvedHex != null) {
                palette[name] = resolvedHex // Assign resolved hex to alias property
            }
        }

        return palette // Return completed color palette
    }

    /**
     * Finds calls to `lightColorScheme` and `darkColorScheme` across the AST and resolves their tokens.
     */
    private fun parseColorSchemes(
        files: Collection<KtFile>,
        palette: Map<String, String>
    ): ThemeTokensMap {
        val lightTokens = mutableMapOf<String, String>()
        val darkTokens = mutableMapOf<String, String>()

        for (file in files) {
            val calls = PsiTreeUtil.findChildrenOfType(file, KtCallExpression::class.java)
            for (call in calls) {
                val calleeName = PsiExpressionUtils.unpackName(call) ?: continue
                when {
                    isLightSchemeCall(calleeName) -> parseSchemeCall(call, palette, lightTokens)
                    isDarkSchemeCall(calleeName) -> parseSchemeCall(call, palette, darkTokens)
                }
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

    private fun parseSchemeCall(
        call: KtCallExpression,
        palette: Map<String, String>,
        targetMap: MutableMap<String, String>
    ) {
        val args = call.valueArguments
        for ((index, arg) in args.withIndex()) {
            val paramName = PsiExpressionUtils.getArgumentName(arg)
                ?: STANDARD_COLOR_SCHEME_PARAMS.getOrNull(index)
                ?: continue

            val argExpr = arg.getArgumentExpression() ?: continue

            // 1. Check if argument is a direct literal: Color(0xFF...) or Color.White
            val literalColor = ComposeValueParser.extractColorLiteral(argExpr)
            if (literalColor != null) {
                targetMap[paramName] = literalColor.hex
                continue
            }

            // 2. Check if argument references a palette constant: Purple40, Palette.Purple40, etc.
            val refName = PsiExpressionUtils.unpackName(argExpr) ?: argExpr.text.substringAfterLast('.')
            val paletteHex = palette[refName]
            if (paletteHex != null) {
                targetMap[paramName] = paletteHex
            }
        }
    }

    /**
     * Extracts shape token mappings from calls to `Shapes(...)` and shape property declarations.
     */
    private fun extractShapes(files: Collection<KtFile>): Map<String, CornerRadius> {
        val shapeDefinitions = mutableMapOf<String, CornerRadius>()
        val properties = files.flatMap { PsiTreeUtil.findChildrenOfType(it, KtProperty::class.java) }

        // Pass 1: Extract top-level properties initializing shapes (e.g. val LargeCorner = RoundedCornerShape(20.dp))
        for (prop in properties) {
            val name = prop.name ?: continue
            val initializer = prop.initializer ?: continue
            val radius = ComposeValueParser.extractCornerRadius(initializer)
            if (radius != null) {
                shapeDefinitions[name] = radius
            }
        }

        val resolvedShapes = mutableMapOf<String, CornerRadius>()

        // Pass 2: Find calls to Shapes(...) constructor
        val calls = files.flatMap { PsiTreeUtil.findChildrenOfType(it, KtCallExpression::class.java) }
        for (call in calls) {
            val calleeName = PsiExpressionUtils.unpackName(call) ?: continue
            if (calleeName != "Shapes") continue

            val args = call.valueArguments
            val positionalParams = if (args.size <= 3 && args.none { it.getArgumentName() != null }) {
                STANDARD_M2_SHAPES_PARAMS
            } else {
                STANDARD_SHAPES_PARAMS
            }

            for ((index, arg) in args.withIndex()) {
                val paramName = PsiExpressionUtils.getArgumentName(arg)
                    ?: positionalParams.getOrNull(index)
                    ?: continue

                val argExpr = arg.getArgumentExpression() ?: continue

                // Check if argument is a direct shape expression: RoundedCornerShape(...) or CircleShape
                val directRadius = ComposeValueParser.extractCornerRadius(argExpr)
                if (directRadius != null) {
                    resolvedShapes[paramName] = directRadius
                    continue
                }

                // Check if argument references a top-level shape property
                val refName = PsiExpressionUtils.unpackName(argExpr) ?: argExpr.text.substringAfterLast('.')
                val referencedRadius = shapeDefinitions[refName]
                if (referencedRadius != null) {
                    resolvedShapes[paramName] = referencedRadius
                }
            }
        }

        return resolvedShapes
    }

    companion object {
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
