package alanna.core.ir

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Dual representation of colors (ADR-05 & FR-15).
 * Supports either a direct hex literal or a design token reference (e.g., MaterialTheme color scheme).
 */
@Serializable
sealed interface ColorValue {
    val hexValue: String?

    @Serializable
    @SerialName("literal")
    data class Literal(val hex: String) : ColorValue {
        override val hexValue: String get() = hex
    }

    @Serializable
    @SerialName("token")
    data class TokenRef(
        val name: String,
        val resolvedHex: String? = null
    ) : ColorValue {
        override val hexValue: String? get() = resolvedHex
    }
}

/**
 * Typographic text alignment.
 */
@Serializable
enum class TextAlign {
    START,
    CENTER,
    END
}

/**
 * Aggregated visual styling properties for a [LayoutNode].
 */
@Serializable
data class StyleProperties(
    val background: BackgroundStyle = BackgroundStyle.Solid(null),
    val cornerRadiusDp: Float = 0f,
    val border: BorderStroke? = null,
    val elevationDp: Float = 0f
)

/**
 * Background styling (solid color or linear gradient).
 */
@Serializable
sealed interface BackgroundStyle {
    @Serializable
    @SerialName("solid")
    data class Solid(val color: ColorValue? = null) : BackgroundStyle

    @Serializable
    @SerialName("gradient")
    data class Gradient(
        val colors: List<ColorValue>,
        val orientation: GradientOrientation = GradientOrientation.VERTICAL
    ) : BackgroundStyle
}

@Serializable
enum class GradientOrientation {
    VERTICAL,
    HORIZONTAL,
    DIAGONAL
}

/**
 * Border stroke specification for a layout node.
 */
@Serializable
data class BorderStroke(
    val widthDp: Float,
    val color: ColorValue
)
