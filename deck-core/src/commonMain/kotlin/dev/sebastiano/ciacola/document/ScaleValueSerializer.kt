package dev.sebastiano.ciacola.document

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

object ScaleValueSerializer : KSerializer<ScaleValue> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ScaleValue")

    override fun serialize(encoder: Encoder, value: ScaleValue) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("ScaleValue only supports JSON serialization.")
        val element: JsonElement = when (value) {
            is ScaleValue.Uniform -> JsonPrimitive(value.value)
            is ScaleValue.NonUniform -> buildJsonObject {
                put("x", JsonPrimitive(value.x))
                put("y", JsonPrimitive(value.y))
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ScaleValue {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("ScaleValue only supports JSON deserialization.")
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (el.isString) throw SerializationException("Scale must be a number or {x, y}, got string '${el.content}'.")
                val v = el.doubleOrNull ?: throw SerializationException("Invalid numeric scale: $el")
                ScaleValue.Uniform(v)
            }
            is JsonObject -> {
                val allowed = setOf("x", "y")
                val unknown = el.keys - allowed
                if (unknown.isNotEmpty()) {
                    throw SerializationException("Unknown keys in scale object: ${unknown.joinToString(", ")}")
                }
                val x = el["x"]?.jsonPrimitive?.takeIf { !it.isString }?.doubleOrNull
                    ?: throw SerializationException("Non-uniform scale requires numeric 'x'.")
                val y = el["y"]?.jsonPrimitive?.takeIf { !it.isString }?.doubleOrNull
                    ?: throw SerializationException("Non-uniform scale requires numeric 'y'.")
                ScaleValue.NonUniform(x, y)
            }
            else -> throw SerializationException("Scale must be a number or {x, y}, got $el")
        }
    }
}
