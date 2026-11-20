package alanna.core.ir

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Dual representation of dimensions and spacing (ADR-05, FR-07, FR-15).
 * Supports either an explicit dp literal or a semantic design token reference
 * (e.g., `AppTokens.spacing.small`).
 */
@Serializable
sealed interface DimensionValue {
    val valueDp: Float?

    @Serializable
    @SerialName("literal")
    data class Literal(val dp: Float) : DimensionValue {
        override val valueDp: Float get() = dp
    }

    @Serializable
    @SerialName("token")
    data class TokenRef(
        val name: String,
        val resolvedDp: Float? = null,
        val suggestedDp: Float? = null
    ) : DimensionValue {
        override val valueDp: Float? get() = resolvedDp
        val isSuggested: Boolean get() = resolvedDp == null && suggestedDp != null
    }
}

/**
 * Direction of layout containers.
 * Corresponds to Column (VERTICAL), Row (HORIZONTAL), and Box (STACK) in Compose.
 */
@Serializable
enum class LayoutDirection {
    VERTICAL,
    HORIZONTAL,
    STACK
}

/**
 * Dimensional sizing constraints along the horizontal and vertical axes (FR-07).
 */
@Serializable
data class SizingConstraints(
    val horizontal: SizingRule = SizingRule.HUG,
    val vertical: SizingRule = SizingRule.HUG,
    val weight: IrValue<LayoutWeight> = IrValue.Absent
)

/**
 * A Row or Column uses this value to share space among its children.
 */
@Serializable
data class LayoutWeight(val value: IrValue<Float>, val fill: IrValue<Boolean>)

/**
 * Sizing rule for layout node dimensions (FILL, HUG, FIXED).
 */
@Serializable
sealed interface SizingRule {
    @Serializable
    @SerialName("fill")
    data class FILL(val weight: Float = 1f) : SizingRule

    @Serializable
    @SerialName("hug")
    data object HUG : SizingRule

    @Serializable
    @SerialName("fixed")
    data class FIXED(val valueDp: Float) : SizingRule

    @Serializable
    @SerialName("tokenFixed")
    data class TokenFixed(val token: DimensionValue.TokenRef) : SizingRule {
        val valueDp: Float get() = token.valueDp ?: 0f
    }
}

/**
 * Spacing between child elements within a layout container.
 */
@Serializable
sealed interface Spacing {
    val defaultDp: Float

    @Serializable
    @SerialName("uniform")
    data class Uniform(val valueDp: Float = 0f) : Spacing {
        override val defaultDp: Float get() = valueDp
    }

    @Serializable
    @SerialName("variable")
    data class Variable(val valuesDp: List<Float>) : Spacing {
        override val defaultDp: Float get() = valuesDp.firstOrNull() ?: 0f
    }

    @Serializable
    @SerialName("token")
    data class Token(val token: DimensionValue.TokenRef) : Spacing {
        override val defaultDp: Float get() = token.valueDp ?: 0f
    }
}

/**
 * Inset padding on all four edges measured in density-independent pixels (dp).
 */
@Serializable
data class PaddingValues(
    val topDp: Float = 0f,
    val startDp: Float = 0f,
    val bottomDp: Float = 0f,
    val endDp: Float = 0f,
    val token: DimensionValue.TokenRef? = null
) {
    val isZero: Boolean
        get() = startDp == 0f && topDp == 0f && endDp == 0f && bottomDp == 0f && token == null

    val isUniform: Boolean
        get() = startDp == endDp && topDp == bottomDp && startDp == topDp

    val isSymmetric: Boolean
        get() = startDp == endDp && topDp == bottomDp

    companion object {
        /**
         * Creates padding with the same inset on all four edges.
         */
        fun all(valueDp: Float): PaddingValues = PaddingValues(
            topDp = valueDp,
            startDp = valueDp,
            bottomDp = valueDp,
            endDp = valueDp
        )

        /**
         * Creates padding with matching start and end insets and matching top and bottom insets.
         */
        fun symmetric(horizontalDp: Float = 0f, verticalDp: Float = 0f): PaddingValues = PaddingValues(
            topDp = verticalDp,
            startDp = horizontalDp,
            bottomDp = verticalDp,
            endDp = horizontalDp
        )
    }
}

/**
 * Alignment of elements within a container along the primary and counter axes.
 */
@Serializable
data class Alignment(
    val primary: IrValue<PrimaryAlignment> = IrValue.Known(PrimaryAlignment.START),
    val counter: IrValue<CounterAlignment> = IrValue.Known(CounterAlignment.START)
)

@Serializable
enum class PrimaryAlignment {
    START,
    CENTER,
    END,
    SPACE_BETWEEN
}

@Serializable
enum class CounterAlignment {
    START,
    CENTER,
    END
}
