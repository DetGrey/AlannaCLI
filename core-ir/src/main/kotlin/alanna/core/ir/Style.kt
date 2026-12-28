package alanna.core.ir

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dual representation of colors (ADR-05 & FR-15).
 * Supports either a direct hex literal or a design token reference (e.g., MaterialTheme color scheme).
 */
@Serializable
sealed interface ColorValue {
    val hexValue: IrValue<String>

    /**
     * A colour written as a value, stored as `#AARRGGBB`.
     */
    @Serializable
    @SerialName("literal")
    data class Literal(val hex: String) : ColorValue {
        @Transient
        override val hexValue: IrValue<String> = IrValue.Known(hex)
    }

    /**
     * A colour that refers to a theme token, e.g. `MaterialTheme.colorScheme.primary`.
     *
     * @property name Token name as written in the source.
     * @property resolvedHex Light theme value when the token was found.
     * @property resolvedDarkHex Dark theme value when the token was found.
     */
    @Serializable
    @OptIn(ExperimentalSerializationApi::class)
    @SerialName("token")
    data class TokenRef(
        val name: String,
        @EncodeDefault val resolvedHex: IrValue<String> = IrValue.Unknown(),
        @EncodeDefault val resolvedDarkHex: IrValue<String> = IrValue.Unknown()
    ) : ColorValue {
        override val hexValue: IrValue<String> get() = resolvedHex
    }
}

/**
 * Returns the hex values this colour can have: a literal's own value, or the light and dark theme values of a
 * token such as `MaterialTheme.colorScheme.primary`. Empty when a token could not be resolved.
 */
fun ColorValue.knownHexes(): List<String> = when (this) {
    is ColorValue.Literal -> listOf(hex)
    is ColorValue.TokenRef -> listOfNotNull(resolvedHex.knownValue(), resolvedDarkHex.knownValue()).distinct()
}

/**
 * Returns `true` when this Compose colour equals the [design] colour in the light or the dark theme. A design
 * shows one of the themes, and it does not say which.
 */
fun ColorValue.matchesInAnyTheme(design: ColorValue): Boolean {
    val designHex = design.hexValue.knownValue() ?: return false
    return knownHexes().any { it.equals(designHex, ignoreCase = true) }
}

/**
 * Replaces the alpha channel of a colour hex string with [alpha].
 *
 * Example: `withAlpha("#FF112233", 0.5f)` returns `"#80112233"`.
 *
 * @param argbHex Base `#AARRGGBB` (or `#RRGGBB`) hex string whose RGB part is kept.
 * @param alpha Opacity factor; values outside `0f..1f` are clamped.
 * @return Uppercase `#AARRGGBB` hex string with the new alpha byte.
 */
fun withAlpha(argbHex: String, alpha: Float): String {
    val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    val alphaHex = alphaByte.toString(16).uppercase(Locale.ROOT).padStart(2, '0')
    val rgbHex = argbHex.removePrefix("#").takeLast(6)
    return "#$alphaHex$rgbHex"
}

/**
 * Typographic text alignment.
 */
@Serializable
enum class TextAlign {
    START,
    CENTER,
    END,
    LEFT,
    RIGHT,
    JUSTIFY
}

/**
 * Per-corner radius specification measured in density-independent pixels (dp),
 * ordered clockwise starting from the top-start corner (matching Compose RoundedCornerShape
 * and Figma `rectangleCornerRadii`), or marked as [isCircular] for dynamically fully-rounded shapes (e.g. `CircleShape`).
 */
@Serializable
data class CornerRadius(
    val topStartDp: IrValue<Float> = IrValue.Known(0f),
    val topEndDp: IrValue<Float> = IrValue.Known(0f),
    val bottomEndDp: IrValue<Float> = IrValue.Known(0f),
    val bottomStartDp: IrValue<Float> = IrValue.Known(0f),
    val isCircular: Boolean = false
) {
    val isZero: Boolean get() = !isCircular && topStartDp == ZERO_DP && topEndDp == ZERO_DP && bottomEndDp == ZERO_DP && bottomStartDp == ZERO_DP
    val isUniform: Boolean get() = !isCircular && topStartDp is IrValue.Known && topStartDp == topEndDp && topStartDp == bottomEndDp && topStartDp == bottomStartDp

    companion object {
        val ZERO_DP = IrValue.Known(0f)
        val Circular = CornerRadius(isCircular = true)

        /**
         * Creates a corner radius with the same value at all four corners.
         */
        fun all(valueDp: Float): CornerRadius = CornerRadius(
            topStartDp = IrValue.Known(valueDp),
            topEndDp = IrValue.Known(valueDp),
            bottomEndDp = IrValue.Known(valueDp),
            bottomStartDp = IrValue.Known(valueDp)
        )
    }
}

/**
 * Aggregated visual styling properties for a [LayoutNode].
 */
@Serializable
data class StyleProperties(
    val background: IrValue<BackgroundStyle> = IrValue.Absent,
    val cornerRadius: IrValue<CornerRadius> = IrValue.Absent,
    val border: IrValue<BorderStroke> = IrValue.Absent,
    val elevationDp: IrValue<Float> = IrValue.Absent,
    val clipsContent: Boolean = false
) {
    /**
     * `true` when no style is set at all. A known radius of 0 and clipping both count as set.
     */
    val isUnset: Boolean
        get() = this == UNSET

    companion object {
        private val UNSET = StyleProperties()
    }
}

/**
 * Background styling extracted from a design or UI declaration.
 */
@Serializable
sealed interface BackgroundStyle {
    @Serializable
    @SerialName("solid")
    data class Solid(
        val color: ColorValue,
        val alphaOverride: IrValue<Float> = IrValue.Absent
    ) : BackgroundStyle

    /**
     * A supported full-span linear gradient with optional explicit stop offsets.
     */
    @Serializable
    @SerialName("gradient")
    data class Gradient(
        val colors: List<ColorValue>,
        val orientation: GradientOrientation = GradientOrientation.VERTICAL,
        val stopOffsets: List<Float> = emptyList()
    ) : BackgroundStyle
}

/**
 * Orientation of a [BackgroundStyle.Gradient]. Gradients in other directions are not mapped
 * into IR; both parsers report them as [IrValue.Unknown].
 */
@Serializable
enum class GradientOrientation {
    VERTICAL,
    HORIZONTAL
}

/**
 * Border stroke specification for a layout node.
 *
 * @property widthDp Stroke width in dp.
 * @property color Stroke colour.
 * @property edges The edges the stroke is drawn on, e.g. only `BOTTOM` for a design cell with a line
 *   under it. `null` means all four edges, as for Compose `Modifier.border(...)`.
 */
@Serializable
data class BorderStroke(
    val widthDp: IrValue<Float>,
    val color: IrValue<ColorValue>,
    val edges: Set<PaddingEdge>? = null
) {
    /**
     * Creates a border with a known width and color.
     */
    constructor(widthDp: Float, color: ColorValue) : this(IrValue.Known(widthDp), IrValue.Known(color))
}
