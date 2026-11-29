package alanna.core.ir

import kotlinx.serialization.Serializable

/**
 * Normalized mapping of semantic Material/Design tokens to their resolved hex values (FR-15, Rule 3).
 * Contains distinct color lookup tables for light and dark color schemes, plus an optional flat [palette]
 * fallback for top-level or `object`-scoped color constants referenced directly by UI code.
 */
@Serializable
data class ThemeTokensMap(
    val light: Map<String, String> = emptyMap(),
    val dark: Map<String, String> = emptyMap(),
    val shapes: Map<String, CornerRadius> = emptyMap(),
    val dimensions: Map<String, Float> = emptyMap(),
    val palette: Map<String, String> = emptyMap()
) {
    /**
     * Resolves a token name to its hex string, prioritizing active color schemes before falling back to [palette].
     */
    fun resolveColorHex(tokenName: String, isDark: Boolean = false): String? =
        if (isDark) dark[tokenName] ?: light[tokenName] ?: palette[tokenName]
        else light[tokenName] ?: palette[tokenName]

    /**
     * Resolves a shape token name (e.g. "large", "medium") to its resolved [CornerRadius].
     */
    fun resolveShape(tokenName: String): CornerRadius? = shapes[tokenName]

    /**
     * Resolves a dimension token name to its resolved dp value.
     */
    fun resolveDimension(tokenName: String): Float? = dimensions[tokenName]

    /**
     * Enriches an existing [DimensionValue.TokenRef] with the resolved dp value if present.
     */
    fun resolveDimensionToken(token: DimensionValue.TokenRef): DimensionValue.TokenRef {
        val dp = dimensions[token.name] ?: return token
        return token.copy(resolvedDp = IrValue.Known(dp))
    }

    /**
     * Enriches an existing [ColorValue.TokenRef] with the resolved light and dark hex values,
     * falling back to [palette] when neither `light` nor `dark` color scheme defines the token.
     */
    fun resolveToken(token: ColorValue.TokenRef): ColorValue.TokenRef {
        val schemeLight = light[token.name]
        val schemeDark = dark[token.name]
        if (schemeLight == null && schemeDark == null) {
            val paletteHex = palette[token.name]
            if (paletteHex != null) {
                return token.copy(
                    resolvedHex = IrValue.Known(paletteHex),
                    resolvedDarkHex = IrValue.Unknown()
                )
            }
        }
        return token.copy(
            resolvedHex = schemeLight.knownOrUnknown(),
            resolvedDarkHex = schemeDark.knownOrUnknown()
        )
    }

    /**
     * Resolves [ColorValue] if it is a [ColorValue.TokenRef], returning literal or unmodified color otherwise.
     */
    fun resolveColor(color: ColorValue): ColorValue {
        return if (color is ColorValue.TokenRef) resolveToken(color) else color
    }
}
