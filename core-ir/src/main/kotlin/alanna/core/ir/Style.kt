package alanna.core.ir

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Dual representation of colors (ADR-05 & FR-15).
 * Supports either a direct hex literal or a design token reference (e.g., MaterialTheme color scheme).
 */
@Serializable
sealed interface ColorValue {
    val hexValue: IrValue<String>

    @Serializable
    @SerialName("literal")
    data class Literal(val hex: String) : ColorValue {
        override val hexValue: IrValue<String> get() = IrValue.Known(hex)
    }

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
 * Typographic text alignment.
 */
@Serializable
enum class TextAlign {
    START,
    CENTER,
    END
}

/**
 * Per-corner radius specification measured in density-independent pixels (dp),
 * ordered clockwise starting from the top-start corner (matching Compose RoundedCornerShape
 * and Figma `rectangleCornerRadii`), or marked as [isCircular] for dynamically fully-rounded shapes (e.g. `CircleShape`).
 */
@Serializable
data class CornerRadius(
    val topStartDp: Float = 0f,
    val topEndDp: Float = 0f,
    val bottomEndDp: Float = 0f,
    val bottomStartDp: Float = 0f,
    val isCircular: Boolean = false
) {
    val isZero: Boolean get() = !isCircular && topStartDp == 0f && topEndDp == 0f && bottomEndDp == 0f && bottomStartDp == 0f
    val isUniform: Boolean get() = !isCircular && topStartDp == topEndDp && topStartDp == bottomEndDp && topStartDp == bottomStartDp

    companion object {
        val Circular = CornerRadius(isCircular = true)

        /**
         * Creates a corner radius with the same value at all four corners.
         */
        fun all(valueDp: Float): CornerRadius = CornerRadius(
            topStartDp = valueDp,
            topEndDp = valueDp,
            bottomEndDp = valueDp,
            bottomStartDp = valueDp
        )
    }
}

/**
 * Aggregated visual styling properties for a [LayoutNode].
 */
@Serializable
data class StyleProperties(
    val background: IrValue<BackgroundStyle> = IrValue.Absent,
    val cornerRadius: CornerRadius = CornerRadius(),
    val border: BorderStroke? = null,
    val elevationDp: Float = 0f
)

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
     * Linear gradient background representation (Could Have requirement; deferred for potential
     * implementation in Sprint 6 and not yet produced by Figma/Compose AST transformers).
     */
    @Serializable
    @SerialName("gradient")
    data class Gradient(
        val colors: List<ColorValue>,
        val orientation: GradientOrientation = GradientOrientation.VERTICAL
    ) : BackgroundStyle
}

/**
 * Orientation of a [BackgroundStyle.Gradient] (Could Have requirement; not yet active in transformers).
 */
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
