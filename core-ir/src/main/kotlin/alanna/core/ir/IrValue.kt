package alanna.core.ir

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * What the source tells us about a value.
 */
@Serializable(with = IrValueSerializer::class)
sealed interface IrValue<out T : Any> {
    data class Known<T : Any>(val value: T) : IrValue<T>
    data class Unknown(val reason: String? = null) : IrValue<Nothing>
    data object Absent : IrValue<Nothing>
}

/**
 * Changes a known value and carries unknown and absent states forward.
 */
fun <T : Any, R : Any> IrValue<T>.map(transform: (T) -> R): IrValue<R> =
    when (this) {
        is IrValue.Known -> IrValue.Known(transform(value))
        is IrValue.Unknown -> this
        IrValue.Absent -> IrValue.Absent
    }

/**
 * Wraps a readable value as known or turns null into unknown with an optional reason.
 */
fun <T : Any> T?.knownOrUnknown(reason: String? = null): IrValue<T> =
    if (this == null) IrValue.Unknown(reason) else IrValue.Known(this)

/**
 * Returns the payload only when the value is known.
 */
fun <T : Any> IrValue<T>.knownValue(): T? = (this as? IrValue.Known)?.value

/**
 * Returns [fallback] when this value is absent. A value that could not be read stays unknown, because
 * the source does set it.
 */
fun <T : Any> IrValue<T>.orElse(fallback: IrValue<T>): IrValue<T> = if (this == IrValue.Absent) fallback else this

/**
 * Serializes [IrValue] states to JSON in the compact or the verbose profile.
 */
internal class IrValueSerializer<T : Any>(private val valueSerializer: KSerializer<T>) : KSerializer<IrValue<T>> {
    override val descriptor = buildClassSerialDescriptor("alanna.core.ir.IrValue", valueSerializer.descriptor)

    /**
     * Writes a value state to JSON using the compact or verbose profile.
     */
    override fun serialize(encoder: Encoder, value: IrValue<T>) {
        val output = encoder as? JsonEncoder ?: throw SerializationException("IR values require JSON")
        // Verbose dumps label every state. Compact dumps only label the values we could not read.
        val verbose = output.json.configuration.encodeDefaults
        val element = when (value) {
            is IrValue.Known -> {
                val encoded = output.json.encodeToJsonElement(valueSerializer, value.value)
                if (verbose) buildJsonObject {
                    put("type", "known")
                    put("value", encoded)
                } else encoded
            }
            IrValue.Absent -> if (verbose) buildJsonObject { put("type", "absent") } else JsonNull
            is IrValue.Unknown -> buildJsonObject {
                put("type", "unknown")
                value.reason?.let { put("reason", it) }
            }
        }
        output.encodeJsonElement(element)
    }

    /**
     * Reads compact and verbose JSON value states.
     * Explicit null means confirmed absence.
     */
    override fun deserialize(decoder: Decoder): IrValue<T> {
        val input = decoder as? JsonDecoder ?: throw SerializationException("IR values require JSON")
        val element = input.decodeJsonElement()

        // An omitted field is handled by its Kotlin default. An explicit null means confirmed absence.
        if (element == JsonNull) return IrValue.Absent
        val record = element as? JsonObject
        val type = (record?.get("type") as? JsonPrimitive)?.contentOrNull
        return when (type) {
            "absent" -> IrValue.Absent
            "unknown" -> IrValue.Unknown((record["reason"] as? JsonPrimitive)?.contentOrNull)
            "known" -> {
                val payload = record["value"]
                if (payload == null || payload is JsonNull) {
                    throw SerializationException("A known IR value must have a value")
                }
                IrValue.Known(input.json.decodeFromJsonElement(valueSerializer, payload))
            }
            else -> IrValue.Known(input.json.decodeFromJsonElement(valueSerializer, element))
        }
    }
}
