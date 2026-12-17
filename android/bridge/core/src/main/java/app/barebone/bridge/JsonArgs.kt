package app.barebone.bridge

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The text of argument [key], or null when it is missing. */
fun jsonArg(obj: JsonObject, key: String): String? = obj[key]?.jsonPrimitive?.contentOrNull
