package alanna.core.ir

import kotlinx.serialization.Serializable

/**
 * Normalized mapping of semantic Material/Design tokens to their resolved hex values (FR-15, Rule 3).
 * Contains distinct color lookup tables for light and dark color schemes.
 */
@Serializable
data class ThemeTokensMap(
    val light: Map<String, String> = emptyMap(),
    val dark: Map<String, String> = emptyMap(),
    val shapes: Map<String, CornerRadius> = emptyMap(),
    val dimensions: Map<String, Float> = emptyMap()
) {
    /**
     * Resolves a token name to its hex string, optionally prioritizing dark theme values.
     */
    fun resolveColorHex(tokenName: String, isDark: Boolean = false): String? =
        if (isDark) dark[tokenName] ?: light[tokenName] else light[tokenName]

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
     * Enriches an existing [ColorValue.TokenRef] with the resolved light and dark hex values.
     */
    fun resolveToken(token: ColorValue.TokenRef): ColorValue.TokenRef {
        val lightHex = light[token.name].knownOrUnknown()
        val darkHex = dark[token.name].knownOrUnknown()
        return token.copy(resolvedHex = lightHex, resolvedDarkHex = darkHex)
    }

    /**
     * Resolves [ColorValue] if it is a [ColorValue.TokenRef], returning literal or unmodified color otherwise.
     */
    fun resolveColor(color: ColorValue): ColorValue {
        return if (color is ColorValue.TokenRef) resolveToken(color) else color
    }
}
