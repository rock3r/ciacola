package dev.sebastiano.ciacola.document

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

// ── Custom Serializers ───────────────────────────────────────────────────────────────────────────

object PaddingSpecSerializer : KSerializer<PaddingSpec> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("PaddingSpec")

    override fun serialize(encoder: Encoder, value: PaddingSpec) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("PaddingSpec only supports JSON serialization.")
        val element: JsonElement = if (value.isUniform) {
            JsonPrimitive(value.left)
        } else {
            buildJsonObject {
                put("left", JsonPrimitive(value.left))
                put("top", JsonPrimitive(value.top))
                put("right", JsonPrimitive(value.right))
                put("bottom", JsonPrimitive(value.bottom))
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): PaddingSpec {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("PaddingSpec only supports JSON deserialization.")
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (el.isString) throw SerializationException("Padding must be a number or object, got string.")
                val v = el.doubleOrNull ?: throw SerializationException("Invalid padding number: $el")
                PaddingSpec(v)
            }
            is JsonObject -> {
                val allowed = setOf("left", "top", "right", "bottom", "horizontal", "vertical")
                val unknown = el.keys - allowed
                if (unknown.isNotEmpty()) {
                    throw SerializationException("Unknown keys in padding: ${unknown.joinToString(", ")}")
                }
                fun num(key: String): Double? {
                    val v = el[key] ?: return null
                    val prim = v as? JsonPrimitive ?: throw SerializationException("Padding '$key' must be numeric.")
                    if (prim.isString) throw SerializationException("Padding '$key' must be numeric.")
                    return prim.doubleOrNull ?: throw SerializationException("Padding '$key' must be numeric.")
                }
                val h = num("horizontal") ?: 0.0
                val v = num("vertical") ?: 0.0
                PaddingSpec(
                    left = num("left") ?: h,
                    top = num("top") ?: v,
                    right = num("right") ?: h,
                    bottom = num("bottom") ?: v,
                )
            }
            else -> throw SerializationException("Padding must be a number or object, got $el")
        }
    }
}

object FillSerializer : KSerializer<Fill> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Fill")

    override fun serialize(encoder: Encoder, value: Fill) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("Fill only supports JSON serialization.")
        val json = jsonEncoder.json
        val element: JsonElement = when (value) {
            is Fill.Solid -> JsonPrimitive(value.color)
            is Fill.Gradient -> buildJsonObject {
                put("gradient", json.encodeToJsonElement(GradientSpec.serializer(), value.gradient))
            }
            is Fill.Image -> buildJsonObject {
                put("image", json.encodeToJsonElement(ImageFillSpec.serializer(), value.image))
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): Fill {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("Fill only supports JSON deserialization.")
        val json = jsonDecoder.json
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (!el.isString) throw SerializationException("Solid fill must be a colour string, got $el")
                Fill.Solid(el.content)
            }
            is JsonObject -> {
                if (el.size != 1) {
                    throw SerializationException("Fill object must have exactly one key ('gradient' or 'image'), got ${el.keys}")
                }
                when {
                    "gradient" in el -> Fill.Gradient(
                        json.decodeFromJsonElement(GradientSpec.serializer(), el.getValue("gradient")),
                    )
                    "image" in el -> Fill.Image(
                        json.decodeFromJsonElement(ImageFillSpec.serializer(), el.getValue("image")),
                    )
                    else -> throw SerializationException("Unknown fill key: ${el.keys.first()}")
                }
            }
            else -> throw SerializationException("Fill must be a colour string or {gradient|image}, got $el")
        }
    }
}

object RichTextValueSerializer : KSerializer<RichTextValue> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RichTextValue")

    override fun serialize(encoder: Encoder, value: RichTextValue) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("RichTextValue only supports JSON serialization.")
        val json = jsonEncoder.json
        val element: JsonElement = when (value) {
            is RichTextValue.Plain -> JsonPrimitive(value.text)
            is RichTextValue.Runs -> JsonArray(
                value.runs.map { run -> json.encodeToJsonElement(TextRun.serializer(), run) },
            )
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): RichTextValue {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("RichTextValue only supports JSON deserialization.")
        val json = jsonDecoder.json
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (!el.isString) throw SerializationException("Text value must be a string or array of runs, got $el")
                RichTextValue.Plain(el.content)
            }
            is JsonArray -> RichTextValue.Runs(
                el.map { item -> json.decodeFromJsonElement(TextRun.serializer(), item) },
            )
            else -> throw SerializationException("Text value must be a string or array of runs, got $el")
        }
    }
}

object ShapeGeometrySerializer : KSerializer<ShapeGeometry> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ShapeGeometry")

    override fun serialize(encoder: Encoder, value: ShapeGeometry) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("ShapeGeometry only supports JSON serialization.")
        val element: JsonElement = when (value) {
            ShapeGeometry.Rect -> JsonPrimitive("rect")
            ShapeGeometry.Ellipse -> JsonPrimitive("ellipse")
            ShapeGeometry.Line -> JsonPrimitive("line")
            is ShapeGeometry.Path -> buildJsonObject { put("path", JsonPrimitive(value.path)) }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ShapeGeometry {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("ShapeGeometry only supports JSON deserialization.")
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (!el.isString) throw SerializationException("Shape geometry must be string or {path}, got $el")
                when (el.content) {
                    "rect" -> ShapeGeometry.Rect
                    "ellipse" -> ShapeGeometry.Ellipse
                    "line" -> ShapeGeometry.Line
                    else -> throw SerializationException("Unknown shape geometry '${el.content}'.")
                }
            }
            is JsonObject -> {
                if (el.keys != setOf("path")) {
                    throw SerializationException("Path geometry must contain only 'path', got ${el.keys}")
                }
                val prim = el.getValue("path") as? JsonPrimitive
                    ?: throw SerializationException("Shape geometry 'path' must be a string.")
                if (!prim.isString) throw SerializationException("Shape geometry 'path' must be a string.")
                ShapeGeometry.Path(prim.content)
            }
            else -> throw SerializationException("Invalid shape geometry: $el")
        }
    }
}

object CurveSerializer : KSerializer<Curve> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Curve")

    override fun serialize(encoder: Encoder, value: Curve) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("Curve only supports JSON serialization.")
        val element: JsonElement = when (value) {
            is Curve.Preset -> JsonPrimitive(value.name)
            is Curve.Bezier -> buildJsonObject {
                put(
                    "bezier",
                    buildJsonArray {
                        add(JsonPrimitive(value.x1))
                        add(JsonPrimitive(value.y1))
                        add(JsonPrimitive(value.x2))
                        add(JsonPrimitive(value.y2))
                    },
                )
            }
            is Curve.Spring -> buildJsonObject {
                put(
                    "spring",
                    buildJsonObject {
                        put("damping", JsonPrimitive(value.damping))
                        put("stiffness", JsonPrimitive(value.stiffness))
                    },
                )
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): Curve {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("Curve only supports JSON deserialization.")
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (!el.isString) throw SerializationException("Curve preset must be a string, got $el")
                Curve.Preset(el.content)
            }
            is JsonObject -> {
                if (el.size != 1) {
                    throw SerializationException("Curve object must have exactly one key ('bezier' or 'spring'), got ${el.keys}")
                }
                when {
                    "bezier" in el -> {
                        val arr = el.getValue("bezier").jsonArray
                        if (arr.size != 4) {
                            throw SerializationException("Bezier curve requires 4 control numbers, got ${arr.size}")
                        }
                        val nums = arr.map { item ->
                            val prim = item as? JsonPrimitive
                                ?: throw SerializationException("Bezier entry must be numeric.")
                            if (prim.isString) throw SerializationException("Bezier entry must be numeric.")
                            prim.doubleOrNull ?: throw SerializationException("Invalid bezier number: $item")
                        }
                        Curve.Bezier(nums[0], nums[1], nums[2], nums[3])
                    }
                    "spring" in el -> {
                        val obj = el.getValue("spring").jsonObject
                        val unknown = obj.keys - setOf("damping", "stiffness")
                        if (unknown.isNotEmpty()) {
                            throw SerializationException("Unknown keys in spring curve: ${unknown.joinToString(", ")}")
                        }
                        val damping = obj["damping"]?.let { it as? JsonPrimitive }
                            ?.takeIf { !it.isString }?.doubleOrNull
                            ?: throw SerializationException("Spring curve requires numeric 'damping'.")
                        val stiffness = obj["stiffness"]?.let { it as? JsonPrimitive }
                            ?.takeIf { !it.isString }?.doubleOrNull
                            ?: throw SerializationException("Spring curve requires numeric 'stiffness'.")
                        Curve.Spring(damping = damping, stiffness = stiffness)
                    }
                    else -> throw SerializationException("Unknown curve key: ${el.keys.first()}")
                }
            }
            else -> throw SerializationException("Invalid curve JSON: $el")
        }
    }
}

internal fun JsonElement.isExplicitNull(): Boolean = this is JsonNull
internal fun JsonPrimitive.stringOrNullStrict(): String? = if (isString) contentOrNull else null
