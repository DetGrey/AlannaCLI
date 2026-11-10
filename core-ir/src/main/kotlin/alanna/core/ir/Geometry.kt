package alanna.core.ir

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
    val vertical: SizingRule = SizingRule.HUG
)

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
}

/**
 * Inset padding on all four edges measured in density-independent pixels (dp).
 */
@Serializable
data class PaddingValues(
    val topDp: Float = 0f,
    val startDp: Float = 0f,
    val bottomDp: Float = 0f,
    val endDp: Float = 0f
) {
    companion object {
        fun all(valueDp: Float): PaddingValues = PaddingValues(
            topDp = valueDp,
            startDp = valueDp,
            bottomDp = valueDp,
            endDp = valueDp
        )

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
    val primary: PrimaryAlignment = PrimaryAlignment.START,
    val counter: CounterAlignment = CounterAlignment.START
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
