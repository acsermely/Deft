package app.barebone.bridge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Checks one method's arguments before it runs. Which arguments exist and which are required is the method's shape in
 * its module's catalog.json ([BridgeShapes]); the size limits of each argument come from the module
 * ([BridgeModuleProvider.argSchemas]); BridgeArgsTest keeps every limited key a real argument.
 */
object BridgeArgs {
    private const val DEFAULT_STRING = 8_192

    /** Every limit of the build: the merge of the groups' [BridgeModuleProvider.argSchemas]. */
    private val schemas: Map<String, ArgSchema> by lazy { BridgeModules.argSchemas }

    /** The limits of [method] ([schemas]), for BridgeArgsTest. */
    fun limitsFor(method: String): ArgSchema? = schemas[method]

    fun limitedMethods(): Set<String> = schemas.keys

    /**
     * Null when [args] fit [method], else the message of an `invalid_args` error. An argument the method's shape
     * does not list is refused, naming it and the accepted ones: an unknown key used to be ignored, so a misspelt
     * or invented name (`bleScanStart {serviceUuids}` before it existed, `bleWrite {response}`) failed silently.
     */
    fun validate(method: String, args: JsonObject): String? {
        val spec = schemas[method] ?: ArgSchema()
        val shape = BridgeShapes.methods[method]
        if (shape != null) {
            for (key in args.keys) {
                if (key in shape.args) continue
                return if (shape.args.isEmpty()) {
                    "$method takes no arguments, not \"$key\""
                } else {
                    "$method has no argument \"$key\"; it takes ${shape.args.joinToString(", ")}"
                }
            }
            for (key in shape.required) {
                if (args[key] == null) return "missing $key"
            }
        }
        // A group's own rule for its methods (see BridgeModuleProvider.validate).
        BridgeModules.validate(method, args)?.let { return it }
        for ((key, value) in args) {
            // Bytes ({"$bytes": base64}): the limit counts the base64 characters, as for a string.
            val b64 = BridgeBytes.base64(value)
            if (b64 != null) {
                val max = spec.stringMax[key] ?: DEFAULT_STRING
                if (b64.length > max) return "$key exceeds ${max / 4 * 3} bytes"
                continue
            }
            val max = spec.stringMax[key] ?: if (value is JsonPrimitive) DEFAULT_STRING else null
            if (max != null && value is JsonPrimitive) {
                val text = value.contentOrNull ?: return "$key must be a string"
                if (text.length > max) return "$key exceeds $max characters"
            }
            val arrMax = spec.arrayMax[key]
            if (arrMax != null) {
                val arr = value as? JsonArray ?: return "$key must be an array"
                if (arr.size > arrMax) return "$key has too many items"
            }
        }
        return null
    }

    /** Irreversible methods: confirmed every time, even right after a tap. */
    val ALWAYS_CONFIRM: Set<String> by lazy { BridgeModules.alwaysConfirm }

    /** The text of the confirm sheet for [method]: its group's, or the method name. */
    fun confirmSummary(method: String, args: JsonObject): String = BridgeModules.confirmSummary(method, args) ?: method
}
