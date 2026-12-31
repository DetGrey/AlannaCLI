package alanna.core.ir

import alanna.core.ir.PaddingValues.Companion.CENTERED_IN_MIN_HEIGHT
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Dual representation of dimensions and spacing (ADR-05, FR-07, FR-15).
 * Supports either an explicit dp literal or a semantic design token reference
 * (e.g., `AppTokens.spacing.small`).
 */
@Serializable
sealed interface DimensionValue {
    val valueDp: IrValue<Float>

    /**
     * A dimension written as a number, e.g. `16.dp`.
     */
    @Serializable
    @SerialName("literal")
    data class Literal(val dp: Float) : DimensionValue {
        @Transient
        override val valueDp: IrValue<Float> = IrValue.Known(dp)
    }

    /**
     * A dimension that refers to a named design token, e.g. `Spacing.medium`.
     *
     * @property name Token name as written in the source.
     * @property resolvedDp Token value in dp when it was found in the theme.
     * @property suggestedDp Standard value used as a hint when the token could not be resolved.
     */
    @Serializable
    @SerialName("token")
    @OptIn(ExperimentalSerializationApi::class)
    data class TokenRef(
        val name: String,
        @EncodeDefault val resolvedDp: IrValue<Float> = IrValue.Unknown(),
        val suggestedDp: Float? = null
    ) : DimensionValue {
        override val valueDp: IrValue<Float> get() = resolvedDp
        val isSuggested: Boolean get() = resolvedDp is IrValue.Unknown && suggestedDp != null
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
 *
 * @property horizontal Horizontal sizing rule (FILL, HUG, or FIXED).
 * @property vertical Vertical sizing rule (FILL, HUG, or FIXED).
 * @property weight Proportional weight applied within a linear or flow parent container.
 * @property aspectRatio Explicit width-to-height ratio constraint.
 * @property offset Hardcoded coordinate offset applied via `Modifier.offset` or `Modifier.absoluteOffset` (FR-07).
 * @property hasSelfAlignment True when an explicit child self-placement modifier (e.g. `Modifier.align(...)`) is present.
 * @property selfAlignment Place on the parent's counter axis from a one-axis `Modifier.align(...)`, e.g. `END` for
 *   `Modifier.align(Alignment.End)` in a `Column`. Absent for a two-axis alignment in a `Box`, or when it cannot be read.
 * @property minimumInteractiveSizeDp Minimum touch size set by `Modifier.minimumInteractiveComponentSize()`, e.g. 48 dp.
 * @property minHeight Lower bound of a height that follows the content, e.g. `48.dp` from `Modifier.heightIn(min = 48.dp)`
 *   or the 40dp minimum height of a Material `Button`. Only the drawn height counts, not the touch target.
 * @property maxHeight Upper bound of a height that follows the content, e.g. `56.dp` from `Modifier.heightIn(max = 56.dp)`.
 * @property minWidth Lower bound of a width that follows the content, e.g. `112.dp` from `Modifier.widthIn(min = 112.dp)`.
 * @property maxWidth Upper bound of a width that follows the content, e.g. `280.dp` from `Modifier.widthIn(max = 280.dp)`.
 * @property widthLocation Source location of the modifier that sets the width, e.g. `.width(120.dp)` on its own
 *   line, or `null` when no modifier sets it.
 * @property heightLocation Source location of the modifier that sets the height, or `null` when no modifier sets it.
 */
@Serializable
data class SizingConstraints(
    val horizontal: IrValue<SizingRule> = IrValue.Absent,
    val vertical: IrValue<SizingRule> = IrValue.Absent,
    val weight: IrValue<LayoutWeight> = IrValue.Absent,
    val aspectRatio: IrValue<Float> = IrValue.Absent,
    val offset: IrValue<LayoutOffset> = IrValue.Absent,
    val hasSelfAlignment: Boolean = false,
    val selfAlignment: IrValue<CounterAlignment> = IrValue.Absent,
    val minimumInteractiveSizeDp: IrValue<Float> = IrValue.Absent,
    val minHeight: IrValue<DimensionValue> = IrValue.Absent,
    val maxHeight: IrValue<DimensionValue> = IrValue.Absent,
    val minWidth: IrValue<DimensionValue> = IrValue.Absent,
    val maxWidth: IrValue<DimensionValue> = IrValue.Absent,
    val widthLocation: SourceLocation? = null,
    val heightLocation: SourceLocation? = null
) {
    /**
     * Fills every absent field from [fallback], e.g. when two layers are folded into one. For
     * `Card { Row(Modifier.heightIn(min = 84.dp)) }`, the card's constraints with the row's as fallback
     * stay at least 84dp tall. Self-alignment on either layer is kept.
     *
     * A finding points at the modifier that sets the size, so each location comes from the same layer as
     * the size on that axis.
     *
     * @param fallback Constraints used where this layer sets nothing.
     * @return The combined constraints of both layers.
     */
    fun orElse(fallback: SizingConstraints): SizingConstraints = SizingConstraints(
        horizontal = horizontal.orElse(fallback.horizontal),
        vertical = vertical.orElse(fallback.vertical),
        weight = weight.orElse(fallback.weight),
        aspectRatio = aspectRatio.orElse(fallback.aspectRatio),
        offset = offset.orElse(fallback.offset),
        hasSelfAlignment = hasSelfAlignment || fallback.hasSelfAlignment,
        selfAlignment = selfAlignment.orElse(fallback.selfAlignment),
        minimumInteractiveSizeDp = minimumInteractiveSizeDp.orElse(fallback.minimumInteractiveSizeDp),
        minHeight = minHeight.orElse(fallback.minHeight),
        maxHeight = maxHeight.orElse(fallback.maxHeight),
        minWidth = minWidth.orElse(fallback.minWidth),
        maxWidth = maxWidth.orElse(fallback.maxWidth),
        widthLocation = if (horizontal != IrValue.Absent) widthLocation else fallback.widthLocation,
        heightLocation = if (vertical != IrValue.Absent) heightLocation else fallback.heightLocation
    )
}

/**
 * Coordinate offset applied to a node along the horizontal and vertical axes (FR-07).
 *
 * @property x Horizontal offset distance, or [IrValue.Absent] if not applicable.
 * @property y Vertical offset distance, or [IrValue.Absent] if not applicable.
 */
@Serializable
data class LayoutOffset(
    val x: IrValue<DimensionValue> = IrValue.Absent,
    val y: IrValue<DimensionValue> = IrValue.Absent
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
    data class FILL(
        val fraction: IrValue<Float> = IrValue.Absent
    ) : SizingRule

    /**
     * The node takes the size of its content.
     */
    @Serializable
    @SerialName("hug")
    data object HUG : SizingRule

    @Serializable
    @SerialName("fixed")
    /** A fixed measurement, optionally with exhaustive runtime alternatives in dp. */
    data class FIXED(
        val measure: IrValue<DimensionValue>,
        val possibleDp: Set<Float> = emptySet()
    ) : SizingRule {
        /**
         * Creates a fixed rule from a known dp value.
         */
        constructor(valueDp: Float) : this(IrValue.Known(DimensionValue.Literal(valueDp)))
    }
}

/**
 * `true` when the rule takes all the space on its axis: `FILL` without a fraction or with a fraction of at
 * least 1. A fraction that could not be read gives `false`, so a caller that accepts it must check for it.
 */
val SizingRule.isFullFill: Boolean
    get() = this is SizingRule.FILL && (fraction == IrValue.Absent || fraction.knownValue()?.let { it >= 1f } == true)

/**
 * Returns the dp value of a fixed size, e.g. 48 for `Modifier.height(48.dp)`. A token counts when its value
 * was found in the theme. Any other rule, and a size that could not be read, gives `null`.
 *
 * [SizingRule.FIXED.possibleDp] is not looked at, so a caller that needs the only possible size must check it.
 */
fun SizingRule.fixedDpOrNull(): Float? = (this as? SizingRule.FIXED)?.measure?.knownValue()?.valueDp?.knownValue()

/**
 * Returns the dp value of a known fixed size, or `null` when the rule is absent, unknown or not fixed.
 */
fun IrValue<SizingRule>.fixedDpOrNull(): Float? = knownValue()?.fixedDpOrNull()

/**
 * Spacing between child elements within a layout container.
 */
@Serializable
sealed interface Spacing {
    /**
     * Reads the distance at a given gap when its value is known.
     */
    fun gapDp(index: Int): IrValue<Float>

    /**
     * The same distance between all children, e.g. `Arrangement.spacedBy(8.dp)`.
     */
    @Serializable
    @SerialName("uniform")
    data class Uniform(val valueDp: Float = 0f) : Spacing {
        /**
         * Returns the same distance for every gap.
         */
        override fun gapDp(index: Int): IrValue<Float> = IrValue.Known(valueDp)
    }

    /** Holds one distance per gap. A null value means that gap has no fixed distance. */
    @Serializable
    @SerialName("variable")
    data class Variable(val valuesDp: List<Float?>) : Spacing {
        /**
         * Returns the distance at this gap when present.
         */
        override fun gapDp(index: Int): IrValue<Float> = valuesDp.getOrNull(index).knownOrUnknown()
    }

    /**
     * The same distance between all children, given by a design token.
     */
    @Serializable
    @SerialName("token")
    data class Token(val token: DimensionValue.TokenRef) : Spacing {
        /**
         * Returns the token's resolved value.
         */
        override fun gapDp(index: Int): IrValue<Float> = token.valueDp
    }

    /**
     * Base spacing plus the `Spacer` sizes that spacer desugaring moved into each gap.
     *
     * @property base Spacing of the container before spacers were added.
     * @property gaps Spacer contributions per gap, in child order.
     */
    @Serializable
    @SerialName("withSpacers")
    data class WithSpacers(val base: IrValue<Spacing>, val gaps: List<List<SpacerContribution>>) : Spacing {
        @Transient
        private val spacerOffsets = gaps.runningFold(0) { count, gap -> count + gap.size }

        /**
         * Adds each spacer and the original gaps on both sides when the base distance is known.
         */
        override fun gapDp(index: Int): IrValue<Float> {
            val spacers = gaps.getOrNull(index) ?: return IrValue.Unknown("Gap index is unavailable")
            val baseIndex = index + spacerOffsets[index]
            val spacing = base.knownValue()
                ?: return (base as? IrValue.Unknown) ?: IrValue.Unknown("No fixed gap is available")
            var total = spacers.sumOf { it.dp.toDouble() }
            for (offset in 0..spacers.size) {
                val gap = spacing.gapDp(baseIndex + offset)
                total += gap.knownValue()
                    ?: return (gap as? IrValue.Unknown) ?: IrValue.Unknown("No fixed gap is available")
            }
            val floatTotal = total.toFloat()
            return if (floatTotal.isFinite()) {
                IrValue.Known(floatTotal)
            } else {
                IrValue.Unknown("Calculated gap distance is non-finite: $floatTotal")
            }
        }
    }
}

/**
 * Fixed spacer measure and the original location of its declaration.
 */
@Serializable
data class SpacerContribution(val dp: Float, val sourceLocation: SourceLocation? = null)

/**
 * Logical padding edge in the normalized layout.
 */
@Serializable
enum class PaddingEdge {
    @SerialName("top") TOP,
    @SerialName("start") START,
    @SerialName("bottom") BOTTOM,
    @SerialName("end") END
}

/**
 * Inset padding on all four edges measured in density-independent pixels (dp).
 * Numeric fields are literal subtotals. Use [effectiveDp] to read a complete edge.
 */
@Serializable
data class PaddingValues(
    val topDp: Float = 0f,
    val startDp: Float = 0f,
    val bottomDp: Float = 0f,
    val endDp: Float = 0f,
    val contributions: Map<PaddingEdge, List<IrValue<DimensionValue>>> = emptyMap()
) {
    val isZero: Boolean
        get() = startDp == 0f && topDp == 0f && endDp == 0f && bottomDp == 0f && contributions.isEmpty()

    val isUniform: Boolean
        get() = contributions.isEmpty() && startDp == endDp && topDp == bottomDp && startDp == topDp

    val isSymmetric: Boolean
        get() = contributions.isEmpty() && startDp == endDp && topDp == bottomDp

    /**
     * Reads the literal base value on the requested edge before contributions.
     */
    fun baseLiteralDp(edge: PaddingEdge): Float = when (edge) {
        PaddingEdge.TOP -> topDp
        PaddingEdge.START -> startDp
        PaddingEdge.BOTTOM -> bottomDp
        PaddingEdge.END -> endDp
    }

    /**
     * Returns the plain dp value on [edge], or `null` when the edge also has named or unreadable terms.
     */
    fun plainDp(edge: PaddingEdge): Float? = if (contributions[edge].isNullOrEmpty()) baseLiteralDp(edge) else null

    /**
     * Returns these padding values with the literal on [edge] set to [dp]. Contributions are kept.
     */
    fun withEdge(edge: PaddingEdge, dp: Float): PaddingValues = when (edge) {
        PaddingEdge.TOP -> copy(topDp = dp)
        PaddingEdge.START -> copy(startDp = dp)
        PaddingEdge.BOTTOM -> copy(bottomDp = dp)
        PaddingEdge.END -> copy(endDp = dp)
    }

    /**
     * Adds resolved contributions to the base literal. An unreadable term leaves the total unknown.
     */
    fun effectiveDp(edge: PaddingEdge): IrValue<Float> {
        var total = baseLiteralDp(edge)
        for (contribution in contributions[edge].orEmpty()) {
            when (contribution) {
                IrValue.Absent -> Unit
                is IrValue.Unknown -> return contribution
                is IrValue.Known -> {
                    val dp = contribution.value.valueDp
                    total += dp.knownValue()
                        ?: return (dp as? IrValue.Unknown) ?: IrValue.Unknown("Padding contribution has no measure")
                }
            }
        }
        return if (total.isFinite()) {
            IrValue.Known(total)
        } else {
            IrValue.Unknown("Calculated padding on edge $edge is non-finite: $total")
        }
    }

    /**
     * Returns `true` when both edges of [axis] are known to add up to 0dp, e.g. the vertical axis of
     * `padding(horizontal = 16.dp)`. An edge that could not be read gives `false`.
     */
    fun isZeroOn(axis: LayoutAxis): Boolean = axis.edges.all { effectiveDp(it).knownValue() == 0f }

    /**
     * Reads the inset that counts towards the layout size on [edge]. Works like [effectiveDp], but
     * skips [CENTERED_IN_MIN_HEIGHT]: a Material button keeps its 8dp padding in the layout, although a
     * short label is drawn further in. Any other unreadable term still leaves the inset unknown.
     *
     * @param edge Edge to read.
     * @return The layout inset in dp, or [IrValue.Unknown] when a term cannot be read.
     */
    fun layoutDp(edge: PaddingEdge): IrValue<Float> {
        val terms = contributions[edge] ?: return effectiveDp(edge)
        return copy(contributions = contributions + (edge to terms.filterNot { it == CENTERED_IN_MIN_HEIGHT }))
            .effectiveDp(edge)
    }

    /**
     * Adds another modifier's padding without discarding tokens or unreadable terms.
     */
    operator fun plus(other: PaddingValues): PaddingValues = PaddingValues(
        topDp + other.topDp, startDp + other.startDp, bottomDp + other.bottomDp, endDp + other.endDp,
        (contributions.keys + other.contributions.keys).associateWith { edge ->
            contributions[edge].orEmpty() + other.contributions[edge].orEmpty()
        }
    )

    /**
     * Adds a literal to the subtotal or records a token or unknown term on this edge.
     */
    fun withContribution(edge: PaddingEdge, value: IrValue<DimensionValue>): PaddingValues {
        if (value == IrValue.Absent) return this
        val literal = value.knownValue() as? DimensionValue.Literal
            ?: return copy(contributions = contributions + (edge to (contributions[edge].orEmpty() + value)))
        return withEdge(edge, baseLiteralDp(edge) + literal.dp)
    }

    companion object {
        /**
         * Unknown top or bottom inset of a Material button whose label is centred in its 40dp minimum
         * height. The drawn inset depends on the label, but the base padding still sets the layout size.
         */
        val CENTERED_IN_MIN_HEIGHT: IrValue<DimensionValue> =
            IrValue.Unknown("Material Button centres its label in a 40dp minimum height")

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
) {
    companion object {
        val ABSENT = Alignment(primary = IrValue.Absent, counter = IrValue.Absent)
    }
}

/**
 * Placement of children along the container's main axis.
 */
@Serializable
enum class PrimaryAlignment {
    START,
    CENTER,
    END,
    SPACE_BETWEEN,
    SPACE_AROUND,
    SPACE_EVENLY;

    /**
     * `true` when children are distributed across the main axis without a fixed gap
     * ([SPACE_BETWEEN], [SPACE_AROUND], or [SPACE_EVENLY]).
     */
    val isDistributed: Boolean
        get() = this == SPACE_BETWEEN || this == SPACE_AROUND || this == SPACE_EVENLY
}

/**
 * Placement of children across the container's main axis.
 */
@Serializable
enum class CounterAlignment {
    START,
    CENTER,
    END
}

/**
 * Returns the main-axis placement with the same position, used when two containers keep the same physical
 * axis in different alignment fields, e.g. a `Row` and a `Box`.
 */
fun CounterAlignment.toPrimary(): PrimaryAlignment = when (this) {
    CounterAlignment.START -> PrimaryAlignment.START
    CounterAlignment.CENTER -> PrimaryAlignment.CENTER
    CounterAlignment.END -> PrimaryAlignment.END
}

/**
 * Returns the text alignment that draws a one-line text at the same horizontal position, e.g. `CENTER` for a
 * text in `Box(contentAlignment = Alignment.Center)`.
 */
fun CounterAlignment.toTextAlign(): TextAlign = when (this) {
    CounterAlignment.START -> TextAlign.START
    CounterAlignment.CENTER -> TextAlign.CENTER
    CounterAlignment.END -> TextAlign.END
}

/**
 * Returns `true` when this padding value is either [IrValue.Absent] or a known all-zero [PaddingValues].
 */
fun IrValue<PaddingValues>.isAbsentOrZero(): Boolean =
    this == IrValue.Absent || this == IrValue.Known(PaddingValues())

/**
 * Returns the padding with [IrValue.Absent] read as no padding, or `null` when it could not be read.
 */
fun IrValue<PaddingValues>.knownOrZero(): PaddingValues? = when (this) {
    IrValue.Absent -> PaddingValues()
    is IrValue.Known -> value
    is IrValue.Unknown -> null
}

/**
 * Combines two [PaddingValues] additively when folded across a wrapper pair, preserving
 * [IrValue.Unknown] when either non-zero side cannot be resolved statically.
 *
 * @param other Inner or companion padding to combine with this padding.
 * @param unknownReason Fallback reason used when combining produces an unknown value without a prior reason.
 * @return Combined [IrValue] padding.
 */
fun IrValue<PaddingValues>.mergeWith(
    other: IrValue<PaddingValues>,
    unknownReason: String = "Combined padding is unknown"
): IrValue<PaddingValues> = when {
    isAbsentOrZero() -> other
    other.isAbsentOrZero() -> this
    this is IrValue.Known && other is IrValue.Known -> IrValue.Known(value + other.value)
    else -> (this as? IrValue.Unknown) ?: (other as? IrValue.Unknown) ?: IrValue.Unknown(unknownReason)
}
