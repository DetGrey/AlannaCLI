package alanna.figma.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Reusable [KSerializer] for closed Figma REST API string enumerations that falls back to [fallback]
 * when an unrecognized value is encountered in JSON.
 *
 * Preserves the distinction between omitted/null JSON properties (decoded as Kotlin `null`) and
 * unrecognized non-null API values (decoded as [fallback], e.g. `UNKNOWN`).
 *
 * @param serialName Unique descriptor name passed to [PrimitiveSerialDescriptor].
 * @param entries All declared constants of enum [E].
 * @param fallback Enum constant returned when an incoming JSON string matches no declared entry.
 */
open class FallbackEnumSerializer<E : Enum<E>>(
    serialName: String,
    private val entries: List<E>,
    private val fallback: E
) : KSerializer<E> {

    /**
     * Primitive string descriptor identifying this Figma enumeration to `kotlinx.serialization`.
     */
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    /**
     * Serializes [value] using its exact uppercase Figma enum constant [Enum.name].
     *
     * @param encoder Target encoder receiving the string value.
     * @param value Enum constant to encode.
     */
    override fun serialize(encoder: Encoder, value: E) {
        encoder.encodeString(value.name)
    }

    /**
     * Decodes a Figma JSON string into the matching constant in [entries], returning [fallback]
     * for unrecognized or future API values.
     *
     * @param decoder Source decoder providing the raw string value.
     * @return Matching enum constant, or [fallback] if no entry matches.
     */
    override fun deserialize(decoder: Decoder): E {
        val raw = decoder.decodeString()
        return entries.firstOrNull { it.name == raw } ?: fallback
    }
}

/**
 * Fallback serializer for [FigmaLayoutMode].
 */
object FigmaLayoutModeSerializer : FallbackEnumSerializer<FigmaLayoutMode>(
    serialName = "FigmaLayoutMode",
    entries = FigmaLayoutMode.entries,
    fallback = FigmaLayoutMode.UNKNOWN
)

/**
 * Auto Layout direction declared on a Figma container node (`layoutMode`).
 */
@Serializable(with = FigmaLayoutModeSerializer::class)
enum class FigmaLayoutMode {
    NONE,
    HORIZONTAL,
    VERTICAL,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaLayoutSizing].
 */
object FigmaLayoutSizingSerializer : FallbackEnumSerializer<FigmaLayoutSizing>(
    serialName = "FigmaLayoutSizing",
    entries = FigmaLayoutSizing.entries,
    fallback = FigmaLayoutSizing.UNKNOWN
)

/**
 * Modern Figma axis sizing policy (`layoutSizingHorizontal` / `layoutSizingVertical`).
 */
@Serializable(with = FigmaLayoutSizingSerializer::class)
enum class FigmaLayoutSizing {
    FIXED,
    HUG,
    FILL,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaLayoutAlign].
 */
object FigmaLayoutAlignSerializer : FallbackEnumSerializer<FigmaLayoutAlign>(
    serialName = "FigmaLayoutAlign",
    entries = FigmaLayoutAlign.entries,
    fallback = FigmaLayoutAlign.UNKNOWN
)

/**
 * Legacy Figma counter-axis alignment rule inside an Auto Layout parent (`layoutAlign`).
 */
@Serializable(with = FigmaLayoutAlignSerializer::class)
enum class FigmaLayoutAlign {
    INHERIT,
    STRETCH,
    MIN,
    CENTER,
    MAX,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaLayoutPositioning].
 */
object FigmaLayoutPositioningSerializer : FallbackEnumSerializer<FigmaLayoutPositioning>(
    serialName = "FigmaLayoutPositioning",
    entries = FigmaLayoutPositioning.entries,
    fallback = FigmaLayoutPositioning.UNKNOWN
)

/**
 * Child positioning mode inside a Figma Auto Layout parent (`layoutPositioning`).
 */
@Serializable(with = FigmaLayoutPositioningSerializer::class)
enum class FigmaLayoutPositioning {
    AUTO,
    ABSOLUTE,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaPrimaryAxisAlign].
 */
object FigmaPrimaryAxisAlignSerializer : FallbackEnumSerializer<FigmaPrimaryAxisAlign>(
    serialName = "FigmaPrimaryAxisAlign",
    entries = FigmaPrimaryAxisAlign.entries,
    fallback = FigmaPrimaryAxisAlign.UNKNOWN
)

/**
 * Main-axis child distribution mode in a Figma Auto Layout container (`primaryAxisAlignItems`).
 */
@Serializable(with = FigmaPrimaryAxisAlignSerializer::class)
enum class FigmaPrimaryAxisAlign {
    MIN,
    CENTER,
    MAX,
    SPACE_BETWEEN,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaCounterAxisAlign].
 */
object FigmaCounterAxisAlignSerializer : FallbackEnumSerializer<FigmaCounterAxisAlign>(
    serialName = "FigmaCounterAxisAlign",
    entries = FigmaCounterAxisAlign.entries,
    fallback = FigmaCounterAxisAlign.UNKNOWN
)

/**
 * Cross-axis child alignment mode in a Figma Auto Layout container (`counterAxisAlignItems`).
 */
@Serializable(with = FigmaCounterAxisAlignSerializer::class)
enum class FigmaCounterAxisAlign {
    MIN,
    CENTER,
    MAX,
    BASELINE,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaLayoutWrap].
 */
object FigmaLayoutWrapSerializer : FallbackEnumSerializer<FigmaLayoutWrap>(
    serialName = "FigmaLayoutWrap",
    entries = FigmaLayoutWrap.entries,
    fallback = FigmaLayoutWrap.UNKNOWN
)

/**
 * Line-wrapping behavior on a Figma Auto Layout container (`layoutWrap`).
 */
@Serializable(with = FigmaLayoutWrapSerializer::class)
enum class FigmaLayoutWrap {
    NO_WRAP,
    WRAP,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaPaintType].
 */
object FigmaPaintTypeSerializer : FallbackEnumSerializer<FigmaPaintType>(
    serialName = "FigmaPaintType",
    entries = FigmaPaintType.entries,
    fallback = FigmaPaintType.UNKNOWN
)

/**
 * Visual paint discriminator on a [FigmaPaint] fill or stroke entry.
 */
@Serializable(with = FigmaPaintTypeSerializer::class)
enum class FigmaPaintType {
    SOLID,
    GRADIENT_LINEAR,
    GRADIENT_RADIAL,
    GRADIENT_ANGULAR,
    GRADIENT_DIAMOND,
    IMAGE,
    EMOJI,
    VIDEO,
    PATTERN,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaTextAlignHorizontal].
 */
object FigmaTextAlignHorizontalSerializer : FallbackEnumSerializer<FigmaTextAlignHorizontal>(
    serialName = "FigmaTextAlignHorizontal",
    entries = FigmaTextAlignHorizontal.entries,
    fallback = FigmaTextAlignHorizontal.UNKNOWN
)

/**
 * Horizontal paragraph alignment declared inside [FigmaTextStyle].
 */
@Serializable(with = FigmaTextAlignHorizontalSerializer::class)
enum class FigmaTextAlignHorizontal {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFIED,
    UNKNOWN
}

/**
 * Fallback serializer for [FigmaTextAlignVertical].
 */
object FigmaTextAlignVerticalSerializer : FallbackEnumSerializer<FigmaTextAlignVertical>(
    serialName = "FigmaTextAlignVertical",
    entries = FigmaTextAlignVertical.entries,
    fallback = FigmaTextAlignVertical.UNKNOWN
)

/**
 * Vertical text box alignment declared inside [FigmaTextStyle].
 */
@Serializable(with = FigmaTextAlignVerticalSerializer::class)
enum class FigmaTextAlignVertical {
    TOP,
    CENTER,
    BOTTOM,
    UNKNOWN
}
